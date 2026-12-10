package dev.geofence.ingest;

import java.time.Instant;

/** A line that passed validation. {@code line} is its 1-based position among the non-empty lines. */
public record ValidReport(int line, String reportId, String assetId, Instant observedAt,
                          double lat, double lon, String kind, Double speedKn, Double headingDeg,
                          String source) {

    /** Event-time order used by R2. Ties on observedAt are broken by reportId so that every
     *  instance chooses the same current position (the feed has 3,735 such ties). */
    public boolean isNewerThan(Instant otherObservedAt, String otherReportId) {
        int c = observedAt.compareTo(otherObservedAt);
        return c > 0 || (c == 0 && reportId.compareTo(otherReportId) > 0);
    }
}
