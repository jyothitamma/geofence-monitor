package dev.geofence.stream;

import dev.geofence.alert.AlertRows;
import dev.geofence.alert.AlertView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * Finds committed changes to assets and alerts and hands them to the connected consoles.
 *
 * Why polling the database: a change made through backend-1 must reach a console connected to
 * backend-2. Every instance reads the shared database every 500 ms, so no message broker is
 * needed and an instance restart loses nothing.
 *
 * How it never misses a change: every changed row carries the id of the transaction that changed
 * it (change_xid). pg_snapshot_xmin() is the oldest transaction still running; every transaction
 * below it has finished. Each poll reads the rows whose change_xid is in [previous xmin, current
 * xmin) - all of them are committed and visible - then moves the window forward. A row changed
 * by a transaction that is still running is picked up by a later poll, once it has committed.
 * A slow transaction only delays the stream; it cannot make it skip a change.
 */
@Component
public class ChangeFeed {

    private static final Logger log = LoggerFactory.getLogger(ChangeFeed.class);
    static final int MAX_ROWS_PER_POLL = 20_000;

    private final JdbcTemplate jdbc;
    private final StreamHub hub;
    private final TransactionTemplate snapshotTx;
    private Long low;   // only touched by the scheduler thread

    public ChangeFeed(JdbcTemplate jdbc, StreamHub hub, PlatformTransactionManager tm) {
        this.jdbc = jdbc;
        this.hub = hub;
        this.snapshotTx = new TransactionTemplate(tm);
        snapshotTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);  // one snapshot for all reads
        snapshotTx.setReadOnly(true);
    }

    @Scheduled(fixedDelayString = "${geofence.stream.poll-ms:500}")
    public void poll() {
        try {
            snapshotTx.executeWithoutResult(s -> pollInSnapshot());
        } catch (RuntimeException e) {
            log.warn("Change feed poll failed; will retry", e);
        }
    }

    private void pollInSnapshot() {
        long high = jdbc.queryForObject("SELECT pg_snapshot_xmin(pg_current_snapshot())::text::bigint", Long.class);
        if (low == null) {          // first poll after start: consoles load a snapshot over REST
            low = high;
            return;
        }
        if (high <= low) return;

        List<StreamHub.Position> positions = jdbc.query("""
                SELECT asset_id, kind, report_id, observed_at, lat, lon, speed_kn, heading_deg, source,
                       source_type_of(source) AS source_type
                FROM asset WHERE change_xid >= ?::text::xid8 AND change_xid < ?::text::xid8
                ORDER BY change_xid LIMIT ?""",
                (rs, i) -> new StreamHub.Position(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getObject(4, OffsetDateTime.class).toInstant(), rs.getDouble(5), rs.getDouble(6),
                        (Double) rs.getObject(7), (Double) rs.getObject(8), rs.getString(9), rs.getString(10)),
                low, high, MAX_ROWS_PER_POLL);

        List<AlertView> alerts = jdbc.query("""
                SELECT alert_id, asset_id, zone_id, status, opened_at, trigger_report_id, trigger_observed_at,
                       claimed_by, claimed_at, resolved_by, resolved_at, resolution_note, version
                FROM alert WHERE change_xid >= ?::text::xid8 AND change_xid < ?::text::xid8
                ORDER BY change_xid LIMIT ?""",
                AlertRows.MAPPER, low, high, MAX_ROWS_PER_POLL);

        if (positions.size() == MAX_ROWS_PER_POLL || alerts.size() == MAX_ROWS_PER_POLL) {
            // Too many changes at once: tell consoles to reload instead of streaming them all.
            hub.broadcast("resync", Map.of("reason", "too many changes"));
        } else {
            if (!positions.isEmpty()) hub.broadcast("positions", positions);
            if (!alerts.isEmpty()) hub.broadcast("alerts", alerts);
        }
        low = high;
    }
}
