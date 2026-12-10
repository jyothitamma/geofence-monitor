package dev.geofence;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

/** R1: delivering a report again, once or many times, at any time and on any connection, changes nothing. */
class R1ExactlyOnceTest extends IntegrationTestBase {

    @Test
    void sameBatchDeliveredInParallelIsStoredOnce() throws Exception {
        String asset = newAsset();
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            double[] p = i == 25 ? IN_Z01 : OUTSIDE;          // one entry into Z-01
            lines.add(report(newReportId(), asset, i, p[0], p[1] + i * 0.0001));
        }
        String[] batch = lines.toArray(String[]::new);

        List<Callable<JsonNode>> tasks = new ArrayList<>();
        for (int i = 0; i < 12; i++) tasks.add(() -> batch(batch).json());
        List<JsonNode> results = parallel(tasks);

        int accepted = results.stream().mapToInt(r -> r.get("accepted").asInt()).sum();
        int duplicates = results.stream().mapToInt(r -> r.get("duplicates").asInt()).sum();
        assertThat(accepted).isEqualTo(50);
        assertThat(duplicates).isEqualTo(50 * 11);
        assertThat(get("/api/v1/assets/" + asset + "/track?limit=5000", "op01").json().get("items")).hasSize(50);
        assertThat(alertsOf(asset)).hasSize(1);

        JsonNode before = get("/api/v1/assets/" + asset, "op01").json();
        // ... and again, later, one line at a time
        for (String line : batch) assertThat(batch(line).json().get("duplicates").asInt()).isEqualTo(1);
        assertThat(get("/api/v1/assets/" + asset, "op01").json()).isEqualTo(before);
        assertThat(get("/api/v1/assets/" + asset + "/track?limit=5000", "op01").json().get("items")).hasSize(50);
        assertThat(alertsOf(asset)).hasSize(1);
    }

    @Test
    void sameReportIdTwiceInOneRequestFirstLineWins() {
        String asset = newAsset();
        String id = newReportId();
        JsonNode r = batch(report(id, asset, 1, OUTSIDE[0], OUTSIDE[1]), report(id, asset, 2, IN_Z01[0], IN_Z01[1])).json();
        assertThat(r.get("accepted").asInt()).isEqualTo(1);
        assertThat(r.get("duplicates").asInt()).isEqualTo(1);
        assertThat(get("/api/v1/assets/" + asset, "op01").json().get("lat").asDouble()).isEqualTo(OUTSIDE[0]);
        assertThat(alertsOf(asset)).isEmpty();
    }

    @Test
    void duplicateWithDifferentContentChangesNothingAndIsCounted() {
        String asset = newAsset();
        String id = newReportId();
        batch(report(id, asset, 1, OUTSIDE[0], OUTSIDE[1]));
        long before = get("/api/v1/stats", "op01").json().get("conflictingDuplicates").asLong();
        JsonNode r = batch(report(id, asset, 1, IN_Z01[0], IN_Z01[1])).json();   // same id, moved 0.5 degrees
        assertThat(r.get("duplicates").asInt()).isEqualTo(1);
        assertThat(get("/api/v1/assets/" + asset, "op01").json().get("lat").asDouble()).isEqualTo(OUTSIDE[0]);
        assertThat(alertsOf(asset)).isEmpty();
        assertThat(get("/api/v1/stats", "op01").json().get("conflictingDuplicates").asLong()).isEqualTo(before + 1);
    }
}
