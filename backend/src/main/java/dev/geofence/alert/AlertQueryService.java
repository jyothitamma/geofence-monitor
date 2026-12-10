package dev.geofence.alert;

import dev.geofence.common.ApiException;
import dev.geofence.common.Cursor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Service
@Transactional(readOnly = true)
public class AlertQueryService {

    public record Page(List<AlertView> items, String nextCursor) {}
    public record AuditEntry(Instant at, String actor, String action, String fromStatus, String toStatus) {}

    private static final Set<String> STATUSES = Set.of("OPEN", "CLAIMED", "RESOLVED");
    private final JdbcTemplate jdbc;

    public AlertQueryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Keyset paging on alert_id (oldest first). Bounded by limit. */
    public Page list(String status, String assetId, String zoneId, int limit, String cursor) {
        if (status != null && !STATUSES.contains(status)) {
            throw ApiException.validation("status must be OPEN, CLAIMED or RESOLVED");
        }
        StringBuilder sql = new StringBuilder("SELECT " + AlertRows.COLUMNS + " FROM alert WHERE alert_id > ?");
        List<Object> args = new ArrayList<>();
        args.add(cursor == null ? 0L : Cursor.decode(cursor));
        if (status != null) { sql.append(" AND status = ?"); args.add(status); }
        if (assetId != null) { sql.append(" AND asset_id = ?"); args.add(assetId); }
        if (zoneId != null) { sql.append(" AND zone_id = ?"); args.add(zoneId); }
        sql.append(" ORDER BY alert_id LIMIT ?");
        args.add(limit + 1);
        List<AlertView> rows = jdbc.query(sql.toString(), AlertRows.MAPPER, args.toArray());
        if (rows.size() <= limit) return new Page(rows, null);
        List<AlertView> page = rows.subList(0, limit);
        return new Page(List.copyOf(page), Cursor.encode(Long.parseLong(page.get(limit - 1).alertId())));
    }

    public AlertView get(long alertId) {
        List<AlertView> rows = jdbc.query("SELECT " + AlertRows.COLUMNS + " FROM alert WHERE alert_id = ?",
                AlertRows.MAPPER, alertId);
        if (rows.isEmpty()) throw ApiException.notFound("no alert " + alertId);
        return rows.get(0);
    }

    /** The audit trail of one alert. Bounded by construction: at most a handful of rows per state change. */
    public List<AuditEntry> audit(long alertId) {
        get(alertId);
        return jdbc.query("""
                SELECT at, actor, action, from_status, to_status FROM alert_audit
                WHERE alert_id = ? ORDER BY audit_id LIMIT 10000""",
                (rs, i) -> new AuditEntry(rs.getObject("at", OffsetDateTime.class).toInstant(),
                        rs.getString("actor"), rs.getString("action"), rs.getString("from_status"),
                        rs.getString("to_status")), alertId);
    }
}
