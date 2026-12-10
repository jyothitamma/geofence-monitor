package dev.geofence;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

/** R4: an alert has at most one owner; of several simultaneous claims exactly one succeeds. */
class R4OneOwnerTest extends IntegrationTestBase {

    String openAlert() {
        String asset = newAsset();
        batch(report(newReportId(), asset, 1, OUTSIDE[0], OUTSIDE[1]), report(newReportId(), asset, 2, IN_Z01[0], IN_Z01[1]));
        return alertsOf(asset).get(0).get("alertId").asText();
    }

    @Test
    void twentyOperatorsClaimAtTheSameMomentExactlyOneWins() throws Exception {
        for (int round = 0; round < 5; round++) {
            String id = openAlert();
            List<Callable<Resp>> tasks = new ArrayList<>();
            for (int i = 1; i <= 20; i++) {
                String user = String.format("op%02d", i);
                tasks.add(() -> claim(id, user));
            }
            List<Resp> results = parallel(tasks);
            assertThat(results.stream().filter(r -> r.status() == 200).count()).isEqualTo(1);
            assertThat(results.stream().filter(r -> r.status() == 409)
                    .allMatch(r -> r.json().get("code").asText().equals("ALERT_ALREADY_CLAIMED"))).isTrue();
            assertThat(results.stream().filter(r -> r.status() == 409).count()).isEqualTo(19);
            String winner = results.stream().filter(r -> r.status() == 200).findFirst().orElseThrow()
                    .json().get("claimedBy").asText();
            assertThat(get("/api/v1/alerts/" + id, "op01").json().get("claimedBy").asText()).isEqualTo(winner);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM alert_audit WHERE alert_id = ? AND action = 'CLAIMED'",
                    Long.class, Long.parseLong(id))).isEqualTo(1);
        }
    }

    @Test
    void lifecycleRules() {
        String id = openAlert();
        assertThat(release(id, "op01").json().get("code").asText()).isEqualTo("INVALID_STATE");      // not claimed
        assertThat(resolve(id, "op01", "x").json().get("code").asText()).isEqualTo("INVALID_STATE"); // open
        assertThat(claim(id, "op01").status()).isEqualTo(200);
        assertThat(claim(id, "op01").status()).isEqualTo(200);                                         // repeat by owner
        Resp other = release(id, "op02");
        assertThat(other.status()).isEqualTo(403);
        assertThat(other.json().get("code").asText()).isEqualTo("NOT_ALERT_OWNER");
        assertThat(resolve(id, "op02", "x").status()).isEqualTo(403);
        assertThat(resolve(id, "op01", "").status()).isEqualTo(400);
        assertThat(resolve(id, "op01", "   ").status()).isEqualTo(400);
        assertThat(resolve(id, "op01", "x".repeat(501)).status()).isEqualTo(400);
        assertThat(release(id, "sup01").status()).isEqualTo(200);                                      // supervisor
        assertThat(claim(id, "op02").status()).isEqualTo(200);
        assertThat(resolve(id, "sup01", "closed by supervisor").json().get("resolvedBy").asText()).isEqualTo("sup01");
        assertThat(resolve(id, "sup01", "again").status()).isEqualTo(200);                             // repeat by same user
        assertThat(resolve(id, "op02", "late").json().get("code").asText()).isEqualTo("INVALID_STATE");
        Resp resolvedClaim = claim(id, "op03");
        assertThat(resolvedClaim.status()).isEqualTo(409);
        assertThat(resolvedClaim.json().get("code").asText()).isEqualTo("INVALID_STATE");
        assertThat(claim("999999999", "op01").status()).isEqualTo(404);
    }

    @Test
    void ingestRoleCannotClaim() {
        String id = openAlert();
        Resp r = claim(id, "feed");
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.json().get("code").asText()).isEqualTo("FORBIDDEN");
    }
}
