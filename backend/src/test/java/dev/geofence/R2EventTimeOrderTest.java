package dev.geofence;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

/** R2: the current position is always the accepted report with the newest observedAt. */
class R2EventTimeOrderTest extends IntegrationTestBase {

    @Test
    void lateReportIsStoredInTrackButDoesNotMoveCurrentPosition() {
        String asset = newAsset();
        String newest = newReportId();
        batch(report(newest, asset, 10, OUTSIDE[0], OUTSIDE[1]));
        JsonNode r = batch(report(newReportId(), asset, 5, OUTSIDE[0] + 0.1, OUTSIDE[1])).json();
        assertThat(r.get("accepted").asInt()).isEqualTo(1);
        assertThat(get("/api/v1/assets/" + asset, "op01").json().get("reportId").asText()).isEqualTo(newest);
        JsonNode track = get("/api/v1/assets/" + asset + "/track", "op01").json().get("items");
        assertThat(track).hasSize(2);
        assertThat(track.get(0).get("observedAt").asText()).isEqualTo("2026-11-02T06:05:00.000Z"); // oldest first
    }

    @Test
    void lateReportInsideZoneNeverRaisesAlert() {
        String asset = newAsset();
        batch(report(newReportId(), asset, 10, OUTSIDE[0], OUTSIDE[1]));
        batch(report(newReportId(), asset, 5, IN_Z01[0], IN_Z01[1]));   // older, inside
        assertThat(alertsOf(asset)).isEmpty();
    }

    @Test
    void tieOnObservedAtIsBrokenByReportId() {
        String asset = newAsset();
        batch(report("zzz-" + asset, asset, 3, OUTSIDE[0], OUTSIDE[1]));
        batch(report("aaa-" + asset, asset, 3, OUTSIDE[0] + 0.2, OUTSIDE[1]));   // same time, smaller id
        assertThat(get("/api/v1/assets/" + asset, "op01").json().get("reportId").asText()).isEqualTo("zzz-" + asset);
    }

    @Test
    void shuffledParallelDeliveryEndsAtNewestReport() throws Exception {
        List<String> assets = List.of(newAsset(), newAsset(), newAsset());
        List<String> lines = new ArrayList<>();
        for (String a : assets) {
            for (int i = 0; i < 60; i++) lines.add(report(a + "-r" + i, a, i, OUTSIDE[0] + i * 0.001, OUTSIDE[1]));
        }
        Collections.shuffle(lines, new Random(42));
        List<Callable<JsonNode>> tasks = new ArrayList<>();
        for (int k = 0; k < 6; k++) {
            List<String> slice = lines.subList(k * 30, (k + 1) * 30);
            tasks.add(() -> batch(slice.toArray(String[]::new)).json());
        }
        parallel(tasks);
        for (String a : assets) {
            assertThat(get("/api/v1/assets/" + a, "op01").json().get("reportId").asText()).isEqualTo(a + "-r59");
        }
    }

    @Test
    void outOfOrderInsideOneRequestIsReplayedInLineOrder() {
        String asset = newAsset();
        // line order: t=1 outside, t=3 inside (entry), t=2 inside (late: no effect)
        batch(report(newReportId(), asset, 1, OUTSIDE[0], OUTSIDE[1]),
              report(newReportId(), asset, 3, IN_Z01[0], IN_Z01[1]),
              report(newReportId(), asset, 2, IN_Z01[0], IN_Z01[1]));
        assertThat(alertsOf(asset)).hasSize(1);
        assertThat(get("/api/v1/assets/" + asset, "op01").json().get("observedAt").asText()).isEqualTo("2026-11-02T06:03:00.000Z");
    }
}
