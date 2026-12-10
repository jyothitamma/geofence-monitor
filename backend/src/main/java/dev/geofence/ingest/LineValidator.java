package dev.geofence.ingest;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import dev.geofence.common.Times;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

import static dev.geofence.ingest.Rejection.*;

/**
 * Judges one line on its own (R6). Pure function of the line text and the clock: no database
 * access, so a bad line can never block or roll back a good one.
 *
 * Checks run in the order of Table 4 of the brief; the first failure decides the code.
 * Strictness decisions (see README, data findings):
 *  - numbers given as strings ("34.51601") are rejected: the contract says number
 *  - booleans, objects and arrays as coordinates are rejected (Jackson would not coerce them)
 *  - an observedAt without offset is rejected: it is not an instant
 *  - an observedAt more than {@code futureTolerance} after server time is rejected: accepting a
 *    2031 timestamp would freeze the asset's current position for years (R2)
 *  - unknown extra fields (altM, meta) are ignored
 */
@Component
public class LineValidator {

    static final Pattern ASSET_ID = Pattern.compile("^[A-Z0-9][A-Z0-9-]{2,31}$");
    static final int MAX_REPORT_ID = 64;
    static final int MAX_OPTIONAL_TEXT = 64;
    static final String[] REQUIRED = {"reportId", "assetId", "observedAt", "lat", "lon"};

    private final ObjectMapper mapper = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(JsonParser.Feature.ALLOW_NON_NUMERIC_NUMBERS)
            .build();
    private final Clock clock;
    private final Duration futureTolerance;

    public LineValidator(Clock clock,
                         @Value("${geofence.ingest.future-tolerance:PT5M}") Duration futureTolerance) {
        this.clock = clock;
        this.futureTolerance = futureTolerance;
    }

    /** Returns either a ValidReport or a Rejection. */
    public Object validate(int line, String text) {
        JsonNode node;
        try {
            node = mapper.readTree(text);
        } catch (Exception e) {
            return reject(line, MALFORMED_JSON, "the line is not valid JSON", text);
        }
        if (node == null || !node.isObject()) {
            return reject(line, MALFORMED_JSON, "the line is not a JSON object", text);
        }

        for (String field : REQUIRED) {
            JsonNode v = node.get(field);
            if (v == null || v.isNull() || (v.isTextual() && v.textValue().isEmpty())) {
                return reject(line, MISSING_FIELD, field + " is required", text);
            }
        }

        JsonNode latNode = node.get("lat");
        JsonNode lonNode = node.get("lon");
        if (!latNode.isNumber() || !lonNode.isNumber()) {
            return reject(line, INVALID_COORDINATE, "lat and lon must be JSON numbers", text);
        }
        double lat = latNode.doubleValue();
        double lon = lonNode.doubleValue();
        if (!Double.isFinite(lat) || lat < -90 || lat > 90) {
            return reject(line, INVALID_COORDINATE, "lat must be between -90 and 90", text);
        }
        if (!Double.isFinite(lon) || lon < -180 || lon > 180) {
            return reject(line, INVALID_COORDINATE, "lon must be between -180 and 180", text);
        }

        JsonNode tsNode = node.get("observedAt");
        if (!tsNode.isTextual()) {
            return reject(line, INVALID_TIMESTAMP, "observedAt must be an ISO-8601 string", text);
        }
        Instant observedAt;
        try {
            observedAt = Times.parseInstant(tsNode.textValue());
        } catch (DateTimeParseException e) {
            return reject(line, INVALID_TIMESTAMP,
                    "observedAt must be an ISO-8601 instant with an offset, for example 2026-11-02T06:00:05.120Z", text);
        }
        if (observedAt.isAfter(clock.instant().plus(futureTolerance))) {
            return reject(line, INVALID_TIMESTAMP, "observedAt is in the future", text);
        }

        JsonNode assetNode = node.get("assetId");
        if (!assetNode.isTextual() || !ASSET_ID.matcher(assetNode.textValue()).matches()) {
            return reject(line, INVALID_FIELD, "assetId must match ^[A-Z0-9][A-Z0-9-]{2,31}$", text);
        }
        JsonNode idNode = node.get("reportId");
        if (!idNode.isTextual() || idNode.textValue().length() > MAX_REPORT_ID) {
            return reject(line, INVALID_FIELD, "reportId must be a string of at most 64 characters", text);
        }

        String kind;
        String source;
        Double speed;
        Double heading;
        try {
            kind = optionalText(node, "kind");
            source = optionalText(node, "source");
            speed = optionalNumber(node, "speedKn");
            heading = optionalNumber(node, "headingDeg");
        } catch (IllegalArgumentException e) {
            return reject(line, INVALID_FIELD, e.getMessage(), text);
        }

        return new ValidReport(line, idNode.textValue(), assetNode.textValue(), observedAt,
                lat, lon, kind, speed, heading, source);
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) return null;
        if (!v.isTextual() || v.textValue().length() > MAX_OPTIONAL_TEXT) {
            throw new IllegalArgumentException(field + " must be a string of at most " + MAX_OPTIONAL_TEXT + " characters");
        }
        return v.textValue();
    }

    private static Double optionalNumber(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) return null;
        if (!v.isNumber() || !Double.isFinite(v.doubleValue())) {
            throw new IllegalArgumentException(field + " must be a number");
        }
        return v.doubleValue();
    }

    private static Rejection reject(int line, String code, String detail, String raw) {
        return new Rejection(line, code, detail, raw);
    }
}
