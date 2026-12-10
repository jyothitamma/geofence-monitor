package dev.geofence.common;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Opaque keyset cursor. It only carries the last id of the previous page. */
public final class Cursor {
    private Cursor() {}

    public static String encode(long lastId) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("v1:" + lastId).getBytes(StandardCharsets.US_ASCII));
    }

    public static long decode(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII);
            if (!raw.startsWith("v1:")) throw new IllegalArgumentException();
            return Long.parseLong(raw.substring(3));
        } catch (RuntimeException e) {
            throw ApiException.validation("cursor is not valid");
        }
    }
}
