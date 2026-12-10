package dev.geofence;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** R3: for one asset and one zone there is never more than one OPEN or CLAIMED alert. */
class R3OneActiveAlertTest extends IntegrationTestBase {

    @Test
    void reEntryWhileOpenRaisesNothing() {
        String asset = newAsset();
        batch(report(newReportId(), asset, 1, OUTSIDE[0], OUTSIDE[1]),
              report(newReportId(), asset, 2, IN_Z01[0], IN_Z01[1]),
              report(newReportId(), asset, 3, OUTSIDE[0], OUTSIDE[1]),
              report(newReportId(), asset, 4, IN_Z01[0], IN_Z01[1]));
        assertThat(alertsOf(asset)).hasSize(1);
    }

    @Test
    void parallelEntriesFromManyRequestsRaiseOneAlert() throws Exception {
        String asset = newAsset();
        batch(report(newReportId(), asset, 0, OUTSIDE[0], OUTSIDE[1]));
        List<Callable<JsonNode>> tasks = new ArrayList<>();
        for (int i = 1; i <= 16; i++) {
            final int k = i;
            // each request moves the asset out and back in, with increasing time
            tasks.add(() -> batch(report(newReportId(), asset, k * 2 - 1, OUTSIDE[0], OUTSIDE[1]),
                                  report(newReportId(), asset, k * 2, IN_Z01[0], IN_Z01[1])).json());
        }
        parallel(tasks);
        long active = alertsOf(asset).stream().filter(a -> !a.get("status").asText().equals("RESOLVED")).count();
        assertThat(active).isEqualTo(1);
    }

    @Test
    void afterResolveTheNextEntryRaisesANewAlert() {
        String asset = newAsset();
        batch(report(newReportId(), asset, 1, OUTSIDE[0], OUTSIDE[1]), report(newReportId(), asset, 2, IN_Z01[0], IN_Z01[1]));
        String id = alertsOf(asset).get(0).get("alertId").asText();
        claim(id, "op01");
        resolve(id, "op01", "checked");
        batch(report(newReportId(), asset, 3, IN_Z01[0] + 0.01, IN_Z01[1]));          // stays inside: nothing
        assertThat(alertsOf(asset)).hasSize(1);
        batch(report(newReportId(), asset, 4, OUTSIDE[0], OUTSIDE[1]), report(newReportId(), asset, 5, IN_Z01[0], IN_Z01[1]));
        assertThat(alertsOf(asset)).hasSize(2);
    }

    @Test
    void databaseRefusesASecondActiveAlert() {
        String asset = newAsset();
        batch(report(newReportId(), asset, 1, OUTSIDE[0], OUTSIDE[1]), report(newReportId(), asset, 2, IN_Z01[0], IN_Z01[1]));
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO alert (asset_id, zone_id, status, trigger_report_id, trigger_observed_at)
                VALUES (?, 'Z-01', 'OPEN', 'x', now())""", asset))
                .isInstanceOf(DuplicateKeyException.class);
    }
}
