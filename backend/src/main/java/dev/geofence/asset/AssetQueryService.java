package dev.geofence.asset;

import dev.geofence.common.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
@Transactional(readOnly = true)
public class AssetQueryService {

    public record Page<T>(List<T> items, boolean truncated) {}

    private static final String COLUMNS =
            "asset_id, kind, report_id, observed_at, lat, lon, speed_kn, heading_deg, source, source_type_of(source) AS source_type";
    static final java.util.Set<String> SOURCE_TYPES = java.util.Set.of("SATELLITE", "GROUND", "MOBILE", "UNKNOWN");
    private static final RowMapper<AssetView> ASSET = (rs, i) -> new AssetView(rs.getString("asset_id"),
            rs.getString("kind"), rs.getString("report_id"), instant(rs, "observed_at"), rs.getDouble("lat"),
            rs.getDouble("lon"), nullableDouble(rs, "speed_kn"), nullableDouble(rs, "heading_deg"), rs.getString("source"),
            rs.getString("source_type"));

    private final JdbcTemplate jdbc;

    public AssetQueryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Current positions inside a bounding box, ordered by assetId. Uses the GiST index on
     * asset.geom (&& is the index-supported bounding box test; points on the edge are included).
     * A box with minLon greater than maxLon crosses the 180 degree meridian and is searched as two boxes.
     */
    public Page<AssetView> inBox(BBox box, int limit) {
        String where;
        List<Object> args = new ArrayList<>();
        if (box.crossesAntimeridian()) {
            where = "geom && ST_MakeEnvelope(?, ?, 180, ?, 4326) OR geom && ST_MakeEnvelope(-180, ?, ?, ?, 4326)";
            args.add(box.minLon()); args.add(box.minLat()); args.add(box.maxLat());
            args.add(box.minLat()); args.add(box.maxLon()); args.add(box.maxLat());
        } else {
            where = "geom && ST_MakeEnvelope(?, ?, ?, ?, 4326)";
            args.add(box.minLon()); args.add(box.minLat()); args.add(box.maxLon()); args.add(box.maxLat());
        }
        args.add(limit + 1);
        List<AssetView> rows = jdbc.query("SELECT " + COLUMNS + " FROM asset WHERE " + where
                + " ORDER BY asset_id LIMIT ?", ASSET, args.toArray());
        boolean truncated = rows.size() > limit;
        return new Page<>(truncated ? List.copyOf(rows.subList(0, limit)) : rows, truncated);
    }

    public AssetView get(String assetId) {
        List<AssetView> rows = jdbc.query("SELECT " + COLUMNS + " FROM asset WHERE asset_id = ?", ASSET, assetId);
        if (rows.isEmpty()) throw ApiException.notFound("no asset " + assetId);
        return rows.get(0);
    }

    /**
     * Stored reports of one asset, oldest observedAt first (reportId breaks ties). from and to are inclusive.
     * sourceType: the stored value; for a row the CR-1 backfill has not reached yet (only possible during
     * the upgrade) the same value is derived from source, so the answer never depends on backfill progress.
     */
    public Page<TrackPoint> track(String assetId, Instant from, Instant to, String sourceType, int limit) {
        if (sourceType != null && !SOURCE_TYPES.contains(sourceType)) {
            throw ApiException.validation("sourceType must be SATELLITE, GROUND, MOBILE or UNKNOWN");
        }
        get(assetId);
        if (from != null && to != null && from.isAfter(to)) throw ApiException.validation("from must not be after to");
        StringBuilder sql = new StringBuilder("""
                SELECT report_id, observed_at, lat, lon, source,
                       coalesce(source_type, source_type_of(source)) AS source_type
                FROM report WHERE asset_id = ?""");
        List<Object> args = new ArrayList<>();
        args.add(assetId);
        if (from != null) { sql.append(" AND observed_at >= ?"); args.add(OffsetDateTime.ofInstant(from, java.time.ZoneOffset.UTC)); }
        if (to != null) { sql.append(" AND observed_at <= ?"); args.add(OffsetDateTime.ofInstant(to, java.time.ZoneOffset.UTC)); }
        if (sourceType != null) { sql.append(" AND coalesce(source_type, source_type_of(source)) = ?"); args.add(sourceType); }
        sql.append(" ORDER BY observed_at, report_id LIMIT ?");
        args.add(limit + 1);
        List<TrackPoint> rows = jdbc.query(sql.toString(), (rs, i) -> new TrackPoint(rs.getString("report_id"),
                instant(rs, "observed_at"), rs.getDouble("lat"), rs.getDouble("lon"), rs.getString("source"),
                rs.getString("source_type")),
                args.toArray());
        boolean truncated = rows.size() > limit;
        return new Page<>(truncated ? List.copyOf(rows.subList(0, limit)) : rows, truncated);
    }

    static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static Double nullableDouble(ResultSet rs, String col) throws SQLException {
        double v = rs.getDouble(col);
        return rs.wasNull() ? null : v;
    }
}
