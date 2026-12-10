package dev.geofence.common;

/** Every list endpoint is bounded (house convention). */
public final class Limits {
    private Limits() {}

    public static int check(Integer requested, int defaultValue, int max) {
        if (requested == null) return defaultValue;
        if (requested < 1 || requested > max) {
            throw ApiException.validation("limit must be between 1 and " + max);
        }
        return requested;
    }
}
