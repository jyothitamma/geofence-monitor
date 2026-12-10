package dev.geofence.alert;

import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;

public final class AlertRows {
    public static final String COLUMNS = """
            alert_id, asset_id, zone_id, status, opened_at, trigger_report_id, trigger_observed_at,
            claimed_by, claimed_at, resolved_by, resolved_at, resolution_note, version""";

    public static final RowMapper<AlertView> MAPPER = (rs, i) -> new AlertView(
            Long.toString(rs.getLong("alert_id")), rs.getString("asset_id"), rs.getString("zone_id"),
            rs.getString("status"), instant(rs, "opened_at"), rs.getString("trigger_report_id"),
            instant(rs, "trigger_observed_at"), rs.getString("claimed_by"), instant(rs, "claimed_at"),
            rs.getString("resolved_by"), instant(rs, "resolved_at"), rs.getString("resolution_note"),
            rs.getInt("version"));

    static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private AlertRows() {}
}
