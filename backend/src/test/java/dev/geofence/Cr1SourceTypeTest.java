package dev.geofence;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** CR-1 (v1.1.0): every report has a source type derived from its source. */
class Cr1SourceTypeTest extends IntegrationTestBase {

    String withSource(String line, String source) {
        return source == null ? line.replace(",\"source\":\"SAT-1\"", "") : line.replace("\"SAT-1\"", "\"" + source + "\"");
    }

    @Test
    void trackReturnsSourceTypeAndFilters() {
        String asset = newAsset();
        String[] sources = {"SAT-1", "GND-2", "MOB-3", "XYZ-9", null, "sat-1"};
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < sources.length; i++) {
            lines.add(withSource(report(newReportId(), asset, i, OUTSIDE[0], OUTSIDE[1]), sources[i]));
        }
        batch(lines.toArray(String[]::new));
        JsonNode items = get("/api/v1/assets/" + asset + "/track", "op01").json().get("items");
        List<String> types = new ArrayList<>();
        items.forEach(p -> types.add(p.get("sourceType").asText()));
        // prefix decides, case-sensitive; anything else or no source: UNKNOWN
        assertThat(types).containsExactly("SATELLITE", "GROUND", "MOBILE", "UNKNOWN", "UNKNOWN", "UNKNOWN");

        assertThat(get("/api/v1/assets/" + asset + "/track?sourceType=GROUND", "op01").json().get("items")).hasSize(1);
        assertThat(get("/api/v1/assets/" + asset + "/track?sourceType=UNKNOWN", "op01").json().get("items")).hasSize(3);
        Resp bad = get("/api/v1/assets/" + asset + "/track?sourceType=RADAR", "op01");
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.json().get("code").asText()).isEqualTo("VALIDATION_FAILED");
        // asset detail: the latest report's source type
        assertThat(get("/api/v1/assets/" + asset, "op01").json().get("sourceType").asText()).isEqualTo("UNKNOWN");
    }

    @Test
    void columnIsMandatoryAndFilledEvenByWritersThatDoNotKnowIt() {
        String asset = newAsset();
        batch(report(newReportId(), asset, 1, OUTSIDE[0], OUTSIDE[1]));
        // a v1.0.0 instance inserts without the column: the trigger fills it
        jdbc.update("""
                INSERT INTO report (report_id, asset_id, observed_at, lat, lon, source)
                VALUES (?, ?, now(), 1, 1, 'MOB-7')""", "old-writer-" + asset, asset);
        assertThat(jdbc.queryForObject("SELECT source_type FROM report WHERE report_id = ?", String.class,
                "old-writer-" + asset)).isEqualTo("MOBILE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM report WHERE source_type IS NULL", Long.class)).isZero();
        assertThatThrownBy(() -> jdbc.update("UPDATE report SET source_type = NULL WHERE asset_id = ?", asset))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE report SET source_type = 'RADAR' WHERE asset_id = ?", asset))
                .isInstanceOf(DataAccessException.class);
    }
}
