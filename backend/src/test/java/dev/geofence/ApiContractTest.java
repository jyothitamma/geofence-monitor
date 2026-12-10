package dev.geofence;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Contract details: errors, roles, limits, paging, bbox. */
class ApiContractTest extends IntegrationTestBase {

    @Test
    void health() {
        assertThat(get("/health", null).json().get("status").asText()).isEqualTo("UP");
    }

    @Test
    void errorsAreProblemJsonWithCodes() {
        Resp noToken = get("/api/v1/alerts", null);
        assertThat(noToken.status()).isEqualTo(401);
        assertThat(noToken.contentType()).startsWith("application/problem+json");
        assertThat(noToken.json().get("code").asText()).isEqualTo("UNAUTHENTICATED");

        Resp badLogin = call("POST", "/api/v1/auth/login", null, "application/json", "{\"username\":\"op01\",\"password\":\"wrong\"}");
        assertThat(badLogin.status()).isEqualTo(401);

        Resp wrongType = call("POST", "/api/v1/reports/batch", "feed", "application/json", "{}");
        assertThat(wrongType.status()).isEqualTo(415);
        assertThat(wrongType.json().get("code").asText()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");

        String tooMany = "x\n".repeat(1001);
        Resp big = call("POST", "/api/v1/reports/batch", "feed", "application/x-ndjson", tooMany);
        assertThat(big.status()).isEqualTo(413);
        assertThat(big.json().get("code").asText()).isEqualTo("PAYLOAD_TOO_LARGE");

        assertThat(call("POST", "/api/v1/reports/batch", "op01", "application/x-ndjson", "x").status()).isEqualTo(403);
        assertThat(get("/api/v1/assets?bbox=1,2,3", "op01").json().get("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(get("/api/v1/assets?bbox=0,0,1,1&limit=0", "op01").status()).isEqualTo(400);
        assertThat(get("/api/v1/assets?bbox=0,0,1,1&limit=5001", "op01").status()).isEqualTo(400);
        assertThat(get("/api/v1/alerts?limit=501", "op01").status()).isEqualTo(400);
        assertThat(get("/api/v1/alerts?cursor=garbage", "op01").status()).isEqualTo(400);
        assertThat(get("/api/v1/assets/NOPE-404", "op01").json().get("code").asText()).isEqualTo("NOT_FOUND");
        assertThat(get("/api/v1/stats", "feed").status()).isEqualTo(200);
    }

    @Test
    void requestIdIsEchoed() throws Exception {
        var req = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/health"))
                .header("X-Request-Id", "abc-123").build();
        var res = http.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(res.headers().firstValue("X-Request-Id")).contains("abc-123");
    }

    @Test
    void bboxAcrossTheAntimeridian() {
        String east = newAsset(), west = newAsset(), far = newAsset();
        batch(report(newReportId(), east, 1, 50.0, -179.9), report(newReportId(), west, 1, 50.0, 179.9),
              report(newReportId(), far, 1, 50.0, 0.0));
        JsonNode items = get("/api/v1/assets?bbox=179.5,49.5,-179.5,50.5&limit=5000", "op01").json().get("items");
        Set<String> ids = new HashSet<>();
        items.forEach(i -> ids.add(i.get("assetId").asText()));
        assertThat(ids).contains(east, west).doesNotContain(far);
    }

    @Test
    void viewportIsTruncatedAtTheLimit() {
        String a = newAsset(), b = newAsset();
        batch(report(newReportId(), a, 1, -60.0, -60.0), report(newReportId(), b, 1, -60.0, -60.0));
        JsonNode r = get("/api/v1/assets?bbox=-60.1,-60.1,-59.9,-59.9&limit=1", "op01").json();
        assertThat(r.get("items")).hasSize(1);
        assertThat(r.get("truncated").asBoolean()).isTrue();
    }

    @Test
    void alertPagingReturnsEveryAlertExactlyOnce() {
        for (int i = 0; i < 7; i++) {
            String asset = newAsset();
            batch(report(newReportId(), asset, 1, IN_Z01[0], IN_Z01[1]));
        }
        Set<String> seen = new HashSet<>();
        int total = 0;
        String cursor = null;
        do {
            JsonNode page = get("/api/v1/alerts?limit=3" + (cursor == null ? "" : "&cursor=" + cursor), "op01").json();
            for (JsonNode a : page.get("items")) {
                seen.add(a.get("alertId").asText());
                total++;
            }
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
        } while (cursor != null);
        assertThat(total).isEqualTo(seen.size());
        assertThat(total).isEqualTo(jdbc.queryForObject("SELECT count(*) FROM alert", Integer.class));
    }
}
