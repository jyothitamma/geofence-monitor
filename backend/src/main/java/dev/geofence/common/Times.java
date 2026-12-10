package dev.geofence.common;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/** House convention: UTC, ISO-8601 with milliseconds and Z in the API. */
public final class Times {
    private static final DateTimeFormatter API =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private Times() {}

    public static String format(Instant instant) {
        return instant == null ? null : API.format(instant);
    }

    /** Parses an ISO-8601 instant that carries an offset (Z or +hh:mm). Throws on anything else. */
    public static Instant parseInstant(String text) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.parse(text, Instant::from);
    }

    public static Instant parseQueryParam(String name, String text) {
        if (text == null) return null;
        try {
            return parseInstant(text);
        } catch (DateTimeParseException e) {
            throw ApiException.validation(name + " must be an ISO-8601 instant, for example 2026-11-02T06:00:05.120Z");
        }
    }
}
