package dev.geofence.ingest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;

/**
 * Stores one batch in ONE database transaction. The phases always run in the same order and
 * every phase takes its locks in a sorted order (report ids, then asset ids), so two concurrent
 * batches on any instance cannot deadlock each other:
 *
 *  1. insert reports, ON CONFLICT (report_id) DO NOTHING          -> R1 exactly-once
 *  2. lock the row of every asset touched (insert new ones)        -> serialises work per asset
 *  3. replay the accepted reports in line order against the locked current positions;
 *     only a report newer (observedAt, reportId) than the current one moves it  -> R2
 *  4. find which RESTRICTED zones each new and old position is in (PostGIS)
 *  5. an asset ENTERS a zone when the zone holds the new position and not the old one
 *  6. write the new current positions
 *  7. insert alerts, ON CONFLICT on the partial unique index DO NOTHING  -> R3
 *     (the OPENED audit entry is written by a trigger in this same transaction -> R5)
 *  8. store rejected lines and add to the running totals            -> R6
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);
    private static final int STATS_SHARDS = 16;
    private static final int MAX_RAW = 4096;

    private final JdbcTemplate jdbc;
    private final IngestMetrics metrics;

    public IngestService(JdbcTemplate jdbc, IngestMetrics metrics) {
        this.jdbc = jdbc;
        this.metrics = metrics;
    }

    @Transactional
    public BatchResult ingest(int received, List<ValidReport> valid, List<Rejection> rejections, String requestId) {
        return jdbc.execute((ConnectionCallback<BatchResult>) con ->
                ingest(con, received, valid, rejections, requestId));
    }

    private BatchResult ingest(Connection con, int received, List<ValidReport> valid,
                               List<Rejection> rejections, String requestId) throws SQLException {
        // The same reportId twice in one request: the first line wins, later lines are duplicates.
        Map<String, ValidReport> firstById = new LinkedHashMap<>();
        List<ValidReport> inBatchCopies = new ArrayList<>();
        for (ValidReport r : valid) {
            if (firstById.putIfAbsent(r.reportId(), r) != null) inBatchCopies.add(r);
        }

        // Phase 1 - R1
        Set<String> acceptedIds = insertReports(con, firstById.values());
        List<ValidReport> accepted = new ArrayList<>();
        List<ValidReport> duplicates = new ArrayList<>(inBatchCopies);
        for (ValidReport r : firstById.values()) {
            if (acceptedIds.contains(r.reportId())) accepted.add(r); else duplicates.add(r);
        }
        accepted.sort(Comparator.comparingInt(ValidReport::line));
        int conflicting = countConflictingDuplicates(con, duplicates, firstById);

        int alertsOpened = 0;
        if (!accepted.isEmpty()) {
            alertsOpened = applyPositions(con, accepted);
        }

        insertRejections(con, rejections, requestId);
        addToTotals(con, received, accepted.size(), duplicates.size(), rejections.size(), conflicting);

        metrics.batch(received, accepted.size(), duplicates.size(), rejections, alertsOpened, conflicting);
        List<BatchResult.LineRejection> out = rejections.stream()
                .map(r -> new BatchResult.LineRejection(r.line(), r.code(), r.detail()))
                .toList();
        return new BatchResult(received, accepted.size(), duplicates.size(), rejections.size(), out);
    }

    // ------------------------------------------------------------------------------------------
    // Phase 1: insert the reports. Sorted by report_id so concurrent batches take key locks in the
    // same order. RETURNING gives exactly the rows this transaction inserted.
    // ------------------------------------------------------------------------------------------
    private Set<String> insertReports(Connection con, Collection<ValidReport> reports) throws SQLException {
        if (reports.isEmpty()) return Set.of();
        String sql = """
                INSERT INTO report (report_id, asset_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source)
                SELECT * FROM unnest(?::text[], ?::text[], ?::timestamptz[], ?::float8[], ?::float8[],
                                     ?::text[], ?::float8[], ?::float8[], ?::text[])
                       AS u(report_id, asset_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source)
                ORDER BY report_id
                ON CONFLICT (report_id) DO NOTHING
                RETURNING report_id
                """;
        List<ValidReport> list = new ArrayList<>(reports);
        Set<String> inserted = new HashSet<>();
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            bindReportArrays(con, ps, list);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) inserted.add(rs.getString(1));
            }
        }
        return inserted;
    }

    /**
     * A duplicate whose content differs from the stored report (the supplied feed has 5 such
     * reportIds, shifted by 0.5 degrees) is still a duplicate - reportId is the identity - but it
     * is counted and logged so that an operator can see the upstream problem.
     */
    private int countConflictingDuplicates(Connection con, List<ValidReport> duplicates,
                                           Map<String, ValidReport> firstInBatch) throws SQLException {
        if (duplicates.isEmpty()) return 0;
        Map<String, ValidReport> byId = new HashMap<>();
        for (ValidReport d : duplicates) byId.putIfAbsent(d.reportId(), d);
        Map<String, Object[]> stored = new HashMap<>();
        try (PreparedStatement ps = con.prepareStatement(
                "SELECT report_id, asset_id, observed_at, lat, lon FROM report WHERE report_id = ANY (?)")) {
            ps.setArray(1, con.createArrayOf("text", byId.keySet().toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    stored.put(rs.getString(1), new Object[]{rs.getString(2),
                            rs.getObject(3, OffsetDateTime.class).toInstant(), rs.getDouble(4), rs.getDouble(5)});
                }
            }
        }
        int conflicting = 0;
        for (ValidReport d : duplicates) {
            Object[] s = stored.get(d.reportId());
            if (s == null) continue;   // cannot happen: a duplicate's id is stored
            boolean same = s[0].equals(d.assetId()) && s[1].equals(d.observedAt())
                    && (double) s[2] == d.lat() && (double) s[3] == d.lon();
            if (!same) {
                conflicting++;
                log.warn("Duplicate reportId with different content; the stored report is kept. reportId={} line={}",
                        d.reportId(), d.line());
            }
        }
        return conflicting;
    }

    // ------------------------------------------------------------------------------------------
    // Phases 2-7: current positions and alerts.
    // ------------------------------------------------------------------------------------------
    private int applyPositions(Connection con, List<ValidReport> acceptedInLineOrder) throws SQLException {
        // First accepted report of each asset, in line order: used if the asset is new.
        Map<String, ValidReport> firstOfAsset = new TreeMap<>();
        for (ValidReport r : acceptedInLineOrder) firstOfAsset.putIfAbsent(r.assetId(), r);

        Locked lockedAssets = lockAssets(con, firstOfAsset);
        Map<String, Position> current = lockedAssets.current();

        // Phase 3 - R2: replay in line order, as if the lines had arrived one by one.
        List<Transition> transitions = new ArrayList<>();
        Map<String, ValidReport> finalPosition = new HashMap<>();
        for (ValidReport r : acceptedInLineOrder) {
            Position cur = current.get(r.assetId());
            if (cur == null || r.isNewerThan(cur.observedAt(), cur.reportId())) {
                transitions.add(new Transition(r.assetId(), cur, r));
                current.put(r.assetId(), Position.of(r));
                finalPosition.put(r.assetId(), r);
            }
            // else: a late report. It is stored in the track only (R2).
        }

        // Phase 4: zones of every position involved in a transition.
        List<double[]> points = new ArrayList<>();
        for (Transition t : transitions) {
            if (t.from() != null) points.add(new double[]{t.from().lon(), t.from().lat()});
            points.add(new double[]{t.to().lon(), t.to().lat()});
        }
        List<Set<String>> zonesOfPoint = restrictedZones(con, points);

        // Phase 5: entries.
        List<AlertCandidate> candidates = new ArrayList<>();
        int i = 0;
        for (Transition t : transitions) {
            Set<String> before = t.from() == null ? Set.of() : zonesOfPoint.get(i++);
            Set<String> after = zonesOfPoint.get(i++);
            for (String zone : new TreeSet<>(after)) {
                if (!before.contains(zone)) {
                    candidates.add(new AlertCandidate(t.assetId(), zone, t.to().reportId(), t.to().observedAt()));
                }
            }
        }

        // Phase 6: write the final current position of each asset that moved.
        List<ValidReport> moved = new ArrayList<>();
        for (Map.Entry<String, ValidReport> e : new TreeMap<>(finalPosition).entrySet()) {
            Position locked = lockedAssets.createdWith().get(e.getKey());
            ValidReport f = e.getValue();
            // A new asset was inserted with its first report; no update needed if that is still current.
            if (locked == null || !locked.reportId().equals(f.reportId())) moved.add(f);
        }
        updateAssets(con, moved);

        // Phase 7 - R3.
        return insertAlerts(con, candidates);
    }

    /**
     * Phase 2. One statement, sorted by asset_id: new assets are inserted (with their first report
     * as position) and existing rows are locked through a no-op ON CONFLICT DO UPDATE. The lock
     * is held until commit, so no other transaction on any instance can change the current
     * position of these assets meanwhile.
     * (xmax = 0) is true for a row this statement inserted (PostgreSQL specific, see README).
     * Returns the current position before this batch (absent for new assets) and, for assets this
     * statement created, the report the row was created with.
     */
    private Locked lockAssets(Connection con, Map<String, ValidReport> firstOfAsset) throws SQLException {
        String sql = """
                INSERT INTO asset (report_id, asset_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source)
                SELECT * FROM unnest(?::text[], ?::text[], ?::timestamptz[], ?::float8[], ?::float8[],
                                     ?::text[], ?::float8[], ?::float8[], ?::text[])
                       AS u(report_id, asset_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source)
                ORDER BY asset_id
                ON CONFLICT (asset_id) DO UPDATE SET first_seen_at = asset.first_seen_at
                RETURNING asset_id, report_id, observed_at, lat, lon, (xmax = 0) AS inserted
                """;
        List<ValidReport> firsts = new ArrayList<>(firstOfAsset.values());
        Map<String, Position> current = new HashMap<>();
        Map<String, Position> createdWith = new HashMap<>();
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            bindReportArrays(con, ps, firsts);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String assetId = rs.getString("asset_id");
                    if (rs.getBoolean("inserted")) {
                        // no position before this batch; the row holds the asset's first report
                        createdWith.put(assetId, Position.of(firstOfAsset.get(assetId)));
                        continue;
                    }
                    current.put(assetId, new Position(rs.getString("report_id"),
                            rs.getObject("observed_at", OffsetDateTime.class).toInstant(),
                            rs.getDouble("lat"), rs.getDouble("lon")));
                }
            }
        }
        return new Locked(current, createdWith);
    }

    private List<Set<String>> restrictedZones(Connection con, List<double[]> points) throws SQLException {
        List<Set<String>> result = new ArrayList<>(points.size());
        for (int k = 0; k < points.size(); k++) result.add(new HashSet<>());
        if (points.isEmpty()) return result;
        // ST_Covers: a point ON a zone boundary counts as inside (safer for a restricted zone).
        // A point inside a hole is not covered. Each part of a MultiPolygon counts.
        String sql = """
                SELECT p.idx, z.zone_id
                FROM unnest(?::float8[], ?::float8[]) WITH ORDINALITY AS p(lon, lat, idx)
                JOIN zone z ON z.zone_class = 'RESTRICTED'
                           AND ST_Covers(z.geom, ST_SetSRID(ST_MakePoint(p.lon, p.lat), 4326))
                """;
        Double[] lons = new Double[points.size()];
        Double[] lats = new Double[points.size()];
        for (int k = 0; k < points.size(); k++) {
            lons[k] = points.get(k)[0];
            lats[k] = points.get(k)[1];
        }
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setArray(1, con.createArrayOf("float8", lons));
            ps.setArray(2, con.createArrayOf("float8", lats));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.get((int) rs.getLong(1) - 1).add(rs.getString(2));
            }
        }
        return result;
    }

    private void updateAssets(Connection con, List<ValidReport> moved) throws SQLException {
        if (moved.isEmpty()) return;
        String sql = """
                UPDATE asset a
                SET report_id = u.report_id, observed_at = u.observed_at, lat = u.lat, lon = u.lon,
                    kind = u.kind, speed_kn = u.speed_kn, heading_deg = u.heading_deg, source = u.source,
                    updated_at = now(), change_xid = pg_current_xact_id()
                FROM unnest(?::text[], ?::text[], ?::timestamptz[], ?::float8[], ?::float8[],
                            ?::text[], ?::float8[], ?::float8[], ?::text[])
                     AS u(report_id, asset_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source)
                WHERE a.asset_id = u.asset_id
                """;
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            bindReportArrays(con, ps, moved);
            ps.executeUpdate();
        }
    }

    private int insertAlerts(Connection con, List<AlertCandidate> candidates) throws SQLException {
        if (candidates.isEmpty()) return 0;
        // ON CONFLICT on the partial unique index: while an alert for this asset and zone is OPEN
        // or CLAIMED, entering again raises nothing (R3). The trigger writes the OPENED audit entry.
        String sql = """
                INSERT INTO alert (asset_id, zone_id, status, trigger_report_id, trigger_observed_at)
                SELECT u.asset_id, u.zone_id, 'OPEN', u.report_id, u.observed_at
                FROM unnest(?::text[], ?::text[], ?::text[], ?::timestamptz[])
                     WITH ORDINALITY AS u(asset_id, zone_id, report_id, observed_at, ord)
                ORDER BY u.ord
                ON CONFLICT (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED') DO NOTHING
                RETURNING alert_id
                """;
        int opened = 0;
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setArray(1, textArray(con, candidates, AlertCandidate::assetId));
            ps.setArray(2, textArray(con, candidates, AlertCandidate::zoneId));
            ps.setArray(3, textArray(con, candidates, AlertCandidate::reportId));
            ps.setArray(4, textArray(con, candidates, c -> c.observedAt().toString()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) opened++;
            }
        }
        return opened;
    }

    private void insertRejections(Connection con, List<Rejection> rejections, String requestId) throws SQLException {
        if (rejections.isEmpty()) return;
        String sql = """
                INSERT INTO rejected_line (request_id, line_no, code, detail, raw_line, raw_truncated)
                SELECT ?, * FROM unnest(?::int[], ?::text[], ?::text[], ?::text[], ?::bool[])
                """;
        int n = rejections.size();
        Integer[] lines = new Integer[n];
        String[] codes = new String[n], details = new String[n], raws = new String[n];
        Boolean[] truncated = new Boolean[n];
        for (int k = 0; k < n; k++) {
            Rejection r = rejections.get(k);
            lines[k] = r.line();
            codes[k] = r.code();
            details[k] = r.detail();
            String raw = r.rawLine().replace('\u0000', '�'); // PostgreSQL text cannot hold NUL
            truncated[k] = raw.length() > MAX_RAW;
            raws[k] = truncated[k] ? raw.substring(0, MAX_RAW) : raw;
        }
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, requestId);
            ps.setArray(2, con.createArrayOf("int4", lines));
            ps.setArray(3, con.createArrayOf("text", codes));
            ps.setArray(4, con.createArrayOf("text", details));
            ps.setArray(5, con.createArrayOf("text", raws));
            ps.setArray(6, con.createArrayOf("bool", truncated));
            ps.executeUpdate();
        }
    }

    private void addToTotals(Connection con, int received, int accepted, int duplicates, int rejected,
                             int conflicting) throws SQLException {
        try (PreparedStatement ps = con.prepareStatement("""
                UPDATE ingest_stats SET received = received + ?, accepted = accepted + ?,
                       duplicates = duplicates + ?, rejected = rejected + ?,
                       conflicting_duplicates = conflicting_duplicates + ?
                WHERE shard = ?
                """)) {
            ps.setLong(1, received);
            ps.setLong(2, accepted);
            ps.setLong(3, duplicates);
            ps.setLong(4, rejected);
            ps.setLong(5, conflicting);
            ps.setInt(6, ThreadLocalRandom.current().nextInt(STATS_SHARDS));
            ps.executeUpdate();
        }
    }

    // ------------------------------------------------------------------------------------------
    private static void bindReportArrays(Connection con, PreparedStatement ps, List<ValidReport> rs) throws SQLException {
        ps.setArray(1, textArray(con, rs, ValidReport::reportId));
        ps.setArray(2, textArray(con, rs, ValidReport::assetId));
        ps.setArray(3, textArray(con, rs, r -> r.observedAt().toString()));
        ps.setArray(4, con.createArrayOf("float8", rs.stream().map(ValidReport::lat).toArray()));
        ps.setArray(5, con.createArrayOf("float8", rs.stream().map(ValidReport::lon).toArray()));
        ps.setArray(6, textArray(con, rs, ValidReport::kind));
        ps.setArray(7, con.createArrayOf("float8", rs.stream().map(ValidReport::speedKn).toArray()));
        ps.setArray(8, con.createArrayOf("float8", rs.stream().map(ValidReport::headingDeg).toArray()));
        ps.setArray(9, textArray(con, rs, ValidReport::source));
    }

    private static <T> Array textArray(Connection con, List<T> items, Function<T, String> f) throws SQLException {
        return con.createArrayOf("text", items.stream().map(f).toArray());
    }

    record Position(String reportId, Instant observedAt, double lat, double lon) {
        static Position of(ValidReport r) {
            return new Position(r.reportId(), r.observedAt(), r.lat(), r.lon());
        }
    }

    record Locked(Map<String, Position> current, Map<String, Position> createdWith) {}

    record Transition(String assetId, Position from, ValidReport to) {}

    record AlertCandidate(String assetId, String zoneId, String reportId, Instant observedAt) {}
}
