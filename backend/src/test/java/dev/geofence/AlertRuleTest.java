package dev.geofence;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The alert rule: entering a RESTRICTED zone (outside or no position -> inside) raises an alert. */
class AlertRuleTest extends IntegrationTestBase {

    List<String> zonesEntered(double[]... path) {
        String asset = newAsset();
        String[] lines = new String[path.length];
        for (int i = 0; i < path.length; i++) lines[i] = report(newReportId(), asset, i, path[i][0], path[i][1]);
        batch(lines);
        return alertsOf(asset).stream().map(a -> a.get("zoneId").asText()).sorted().toList();
    }

    @Test void firstPositionInsideAZoneIsAnEntry() { assertThat(zonesEntered(IN_Z01)).containsExactly("Z-01"); }
    @Test void stayingInsideRaisesOnlyOne() { assertThat(zonesEntered(IN_Z01, IN_Z01, IN_Z01)).containsExactly("Z-01"); }
    @Test void holeIsNotInside() { assertThat(zonesEntered(OUTSIDE, IN_Z03_HOLE)).isEmpty(); }
    @Test void fromHoleToBodyIsAnEntry() { assertThat(zonesEntered(IN_Z03_HOLE, IN_Z03)).containsExactly("Z-03"); }
    @Test void secondPartOfMultiPolygonCounts() { assertThat(zonesEntered(OUTSIDE, IN_Z06_PART2)).containsExactly("Z-06"); }
    @Test void overlappingZonesEachRaiseTheirOwn() { assertThat(zonesEntered(OUTSIDE, IN_Z04_Z05)).containsExactly("Z-04", "Z-05"); }
    @Test void advisoryZonesNeverRaise() { assertThat(zonesEntered(OUTSIDE, IN_Z09_ADVISORY)).isEmpty(); }
    @Test void zoneAcrossTheAntimeridianWestSide() { assertThat(zonesEntered(OUTSIDE, IN_Z08_WEST)).containsExactly("Z-08"); }
    @Test void zoneAcrossTheAntimeridianEastSide() { assertThat(zonesEntered(OUTSIDE, IN_Z08_EAST)).containsExactly("Z-08"); }
    @Test void unsplitAntimeridianBoxWouldCatchThisPointButOursDoesNot() { assertThat(zonesEntered(FAR_FROM_Z08)).isEmpty(); }
    @Test void crossingTheMeridianInsideTheZoneIsNotANewEntry() {
        assertThat(zonesEntered(OUTSIDE, IN_Z08_WEST, IN_Z08_EAST, IN_Z08_WEST)).containsExactly("Z-08");
    }
    @Test void noInterpolationBetweenReports() {
        // A straight line from (38.3, 167.5) to (38.3, 169.3) would cross Z-01; only reported positions count.
        assertThat(zonesEntered(new double[]{38.3, 167.5}, new double[]{38.3, 169.3})).isEmpty();
    }

    @Test
    void alertCarriesItsTrigger() {
        String asset = newAsset();
        String trigger = newReportId();
        batch(report(newReportId(), asset, 1, OUTSIDE[0], OUTSIDE[1]), report(trigger, asset, 2, IN_Z01[0], IN_Z01[1]));
        JsonNode a = alertsOf(asset).get(0);
        assertThat(a.get("status").asText()).isEqualTo("OPEN");
        assertThat(a.get("triggerReportId").asText()).isEqualTo(trigger);
        assertThat(a.get("triggerObservedAt").asText()).isEqualTo("2026-11-02T06:02:00.000Z");
        assertThat(a.get("openedAt").asText()).matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}Z");
    }
}
