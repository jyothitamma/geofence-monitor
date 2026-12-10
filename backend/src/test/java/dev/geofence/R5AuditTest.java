package dev.geofence;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** R5: every change of state is in an append-only audit trail, in the same transaction as the change. */
class R5AuditTest extends IntegrationTestBase {

    String openAlert() {
        String asset = newAsset();
        batch(report(newReportId(), asset, 1, OUTSIDE[0], OUTSIDE[1]), report(newReportId(), asset, 2, IN_Z01[0], IN_Z01[1]));
        return alertsOf(asset).get(0).get("alertId").asText();
    }

    @Test
    void everyChangeIsAuditedAndRepeatsAreNot() {
        String id = openAlert();
        claim(id, "op01");
        claim(id, "op01");               // no change
        release(id, "op01");
        claim(id, "op02");
        resolve(id, "op02", "done");
        resolve(id, "op02", "done");     // no change
        JsonNode items = get("/api/v1/alerts/" + id + "/audit", "op01").json().get("items");
        List<String> actions = new ArrayList<>();
        items.forEach(i -> actions.add(i.get("action").asText() + ":" + i.get("actor").asText()));
        assertThat(actions).containsExactly("OPENED:system", "CLAIMED:op01", "RELEASED:op01", "CLAIMED:op02", "RESOLVED:op02");
        assertThat(items.get(4).get("fromStatus").asText()).isEqualTo("CLAIMED");
        assertThat(items.get(4).get("toStatus").asText()).isEqualTo("RESOLVED");
    }

    @Test
    void auditTrailIsAppendOnly() {
        String id = openAlert();
        assertThatThrownBy(() -> jdbc.update("UPDATE alert_audit SET actor = 'x' WHERE alert_id = ?", Long.parseLong(id)))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM alert_audit WHERE alert_id = ?", Long.parseLong(id)))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void whenTheAuditWriteFailsTheStateChangeIsRolledBack() {
        String id = openAlert();
        // Make the next audit insert fail: occupy (alert_id, version 2) through the back door. The trigger
        // refuses UPDATE/DELETE on alert_audit but a plain INSERT is allowed (append-only), so we use it.
        jdbc.update("""
                INSERT INTO alert_audit (alert_id, actor, action, from_status, to_status, alert_version)
                VALUES (?, 'saboteur', 'CLAIMED', 'OPEN', 'CLAIMED', 2)""", Long.parseLong(id));
        Resp r = claim(id, "op01");
        assertThat(r.status()).isEqualTo(500);
        assertThat(r.json().get("code").asText()).isEqualTo("INTERNAL_ERROR");
        assertThat(r.body()).doesNotContain("alert_audit").doesNotContain("SQL");   // no internals leak
        JsonNode alert = get("/api/v1/alerts/" + id, "op01").json();
        assertThat(alert.get("status").asText()).isEqualTo("OPEN");                // neither happened
        assertThat(alert.get("claimedBy").isNull()).isTrue();
    }

    @Test
    void alertCannotChangeWithoutAStateTransition() {
        String id = openAlert();
        assertThatThrownBy(() -> jdbc.update("UPDATE alert SET claimed_by = 'ghost' WHERE alert_id = ?", Long.parseLong(id)))
                .isInstanceOf(DataAccessException.class);
    }
}
