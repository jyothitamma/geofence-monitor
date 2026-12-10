package dev.geofence;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

/** R6: a bad line never blocks, delays or corrupts good lines; every rejected line is counted and kept. */
class R6BadInputIsolatedTest extends IntegrationTestBase {

    @Test
    void badLinesAreRejectedAndGoodLinesInTheSameRequestAreStored() {
        String asset = newAsset();
        String marker = UUID.randomUUID().toString();
        JsonNode r = batch(
                report(newReportId(), asset, 1, OUTSIDE[0], OUTSIDE[1]),                       // 1 ok
                "{\"reportId\":\"" + marker + "\",\"assetId\":\"AST-1",                       // 2 truncated
                "\"heartbeat\"",                                                                // 3 not an object
                report(newReportId(), "<script>alert(1)</script>", 2, 1, 1),                    // 4 bad assetId
                report(newReportId(), asset, 3, 210.5, OUTSIDE[1]),                             // 5 lat out of range
                report(newReportId(), asset, 4, IN_Z01[0], IN_Z01[1]).replace("\"lat\":38.3", "\"lat\":\"38.3\""), // 6 string
                report("", asset, 5, OUTSIDE[0], OUTSIDE[1]),                                   // 7 empty reportId
                report(newReportId(), asset, 6, OUTSIDE[0], OUTSIDE[1]).replace("2026-11-02T06:06:00Z", "yesterday"), // 8
                report(newReportId(), asset, 7, OUTSIDE[0], OUTSIDE[1]).replace("2026-11-02", "2031-01-01"),         // 9 future
                report(newReportId(), asset, 8, IN_Z01[0], IN_Z01[1])).json();                  // 10 ok
        assertThat(r.get("received").asInt()).isEqualTo(10);
        assertThat(r.get("accepted").asInt()).isEqualTo(2);
        assertThat(r.get("rejected").asInt()).isEqualTo(8);
        Map<Integer, String> codes = new TreeMap<>();
        r.get("rejections").forEach(x -> codes.put(x.get("line").asInt(), x.get("code").asText()));
        assertThat(codes).containsExactlyEntriesOf(new TreeMap<>(Map.of(
                2, "MALFORMED_JSON", 3, "MALFORMED_JSON", 4, "INVALID_FIELD", 5, "INVALID_COORDINATE",
                6, "INVALID_COORDINATE", 7, "MISSING_FIELD", 8, "INVALID_TIMESTAMP", 9, "INVALID_TIMESTAMP")));
        assertThat(alertsOf(asset)).hasSize(1);   // line 10 entered Z-01

        // kept for inspection: what, why, when
        JsonNode kept = get("/api/v1/rejections?code=MALFORMED_JSON&limit=500", "sup01").json().get("items");
        boolean found = false;
        for (JsonNode k : kept) {
            if (k.get("rawLine").asText().contains(marker)) {
                found = true;
                assertThat(k.get("receivedAt").asText()).endsWith("Z");
                assertThat(k.get("detail").asText()).isNotBlank();
            }
        }
        assertThat(found).isTrue();
    }

    @Test
    void blankLinesAreIgnoredAndLineNumbersCountNonEmptyLines() {
        String body = "\n" + report(newReportId(), newAsset(), 1, OUTSIDE[0], OUTSIDE[1]) + "\n\n   \nnot json\n";
        JsonNode r = call("POST", "/api/v1/reports/batch", "feed", "application/x-ndjson", body).json();
        assertThat(r.get("received").asInt()).isEqualTo(2);
        assertThat(r.get("rejections").get(0).get("line").asInt()).isEqualTo(2);
    }

    @Test
    void parallelBadBatchesDoNotAffectGoodOnes() throws Exception {
        String asset = newAsset();
        List<Callable<JsonNode>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            final int k = i;
            tasks.add(() -> batch(Collections.nCopies(200, "{broken").toArray(String[]::new)).json());
            tasks.add(() -> batch(report(newReportId(), asset, k, OUTSIDE[0], OUTSIDE[1] + k * 0.001)).json());
        }
        List<JsonNode> results = parallel(tasks);
        assertThat(results.stream().mapToInt(r -> r.get("accepted").asInt()).sum()).isEqualTo(8);
        assertThat(results.stream().mapToInt(r -> r.get("rejected").asInt()).sum()).isEqualTo(1600);
        assertThat(get("/api/v1/assets/" + asset + "/track", "op01").json().get("items")).hasSize(8);
    }

    @Test
    void statsCountEveryLine() {
        JsonNode before = get("/api/v1/stats", "feed").json();
        batch(report(newReportId(), newAsset(), 1, OUTSIDE[0], OUTSIDE[1]), "nope");
        JsonNode after = get("/api/v1/stats", "feed").json();
        assertThat(after.get("received").asLong() - before.get("received").asLong()).isGreaterThanOrEqualTo(2);
        assertThat(after.get("rejected").asLong() - before.get("rejected").asLong()).isGreaterThanOrEqualTo(1);
    }
}
