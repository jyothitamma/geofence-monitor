package dev.geofence.alert;

import dev.geofence.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * claim / release / resolve.
 *
 * Each command is one transaction: SELECT ... FOR UPDATE locks the alert row, the state is
 * checked, the row is updated. When several operators claim the same alert at the same moment,
 * on any instance, the row lock makes them run one after the other: the first sees OPEN and wins,
 * the others then see CLAIMED and get 409 ALERT_ALREADY_CLAIMED (R4).
 * The audit entry is written by a database trigger in the same transaction (R5). A repeated
 * command that changes nothing does not update the row, so it adds no audit entry.
 */
@Service
public class AlertCommandService {

    private final JdbcTemplate jdbc;

    public AlertCommandService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public AlertView claim(long alertId, String user) {
        AlertView a = lock(alertId);
        switch (a.status()) {
            case "OPEN" -> update(alertId, """
                    UPDATE alert SET status = 'CLAIMED', claimed_by = ?, claimed_at = now(),
                           last_actor = ?, version = version + 1, change_xid = pg_current_xact_id()
                    WHERE alert_id = ?""", user, user);
            case "CLAIMED" -> {
                if (!a.claimedBy().equals(user)) {
                    throw new ApiException(HttpStatus.CONFLICT, "ALERT_ALREADY_CLAIMED",
                            "this alert is already claimed by " + a.claimedBy());
                }
                return a; // repeated by the owner: 200, no change
            }
            default -> throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "this alert is resolved");
        }
        return get(alertId);
    }

    @Transactional
    public AlertView release(long alertId, String user, boolean supervisor) {
        AlertView a = lock(alertId);
        if (!"CLAIMED".equals(a.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "only a claimed alert can be released");
        }
        if (!supervisor && !a.claimedBy().equals(user)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_ALERT_OWNER", "this alert is claimed by another operator");
        }
        update(alertId, """
                UPDATE alert SET status = 'OPEN', claimed_by = NULL, claimed_at = NULL,
                       last_actor = ?, version = version + 1, change_xid = pg_current_xact_id()
                WHERE alert_id = ?""", user);
        return get(alertId);
    }

    @Transactional
    public AlertView resolve(long alertId, String user, boolean supervisor, String note) {
        if (note == null || note.isBlank() || note.length() > 500) {
            throw ApiException.validation("note must be 1 to 500 characters and not blank");
        }
        AlertView a = lock(alertId);
        switch (a.status()) {
            case "OPEN" -> throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "claim the alert before resolving it");
            case "RESOLVED" -> {
                if (a.resolvedBy().equals(user)) return a; // repeated by the same user: 200, no change
                throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "this alert was resolved by another user");
            }
            default -> {
                if (!supervisor && !a.claimedBy().equals(user)) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "NOT_ALERT_OWNER", "this alert is claimed by another operator");
                }
            }
        }
        jdbc.update("""
                UPDATE alert SET status = 'RESOLVED', resolved_by = ?, resolved_at = now(), resolution_note = ?,
                       last_actor = ?, version = version + 1, change_xid = pg_current_xact_id()
                WHERE alert_id = ?""", user, note, user, alertId);
        return get(alertId);
    }

    private AlertView lock(long alertId) {
        List<AlertView> rows = jdbc.query("SELECT " + AlertRows.COLUMNS + " FROM alert WHERE alert_id = ? FOR UPDATE",
                AlertRows.MAPPER, alertId);
        if (rows.isEmpty()) throw ApiException.notFound("no alert " + alertId);
        return rows.get(0);
    }

    private AlertView get(long alertId) {
        return jdbc.queryForObject("SELECT " + AlertRows.COLUMNS + " FROM alert WHERE alert_id = ?",
                AlertRows.MAPPER, alertId);
    }

    private void update(long alertId, String sql, String... users) {
        Object[] args = new Object[users.length + 1];
        System.arraycopy(users, 0, args, 0, users.length);
        args[users.length] = alertId;
        jdbc.update(sql, args);
    }
}
