package dev.geofence.ingest;

/** A line that is not a valid report: which line, why, and the raw text (kept for inspection). */
public record Rejection(int line, String code, String detail, String rawLine) {
    public static final String MALFORMED_JSON = "MALFORMED_JSON";
    public static final String MISSING_FIELD = "MISSING_FIELD";
    public static final String INVALID_COORDINATE = "INVALID_COORDINATE";
    public static final String INVALID_TIMESTAMP = "INVALID_TIMESTAMP";
    public static final String INVALID_FIELD = "INVALID_FIELD";
}
