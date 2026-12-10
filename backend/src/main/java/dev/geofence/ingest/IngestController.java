package dev.geofence.ingest;

import dev.geofence.common.ApiException;
import dev.geofence.config.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** POST /api/v1/reports/batch. No data access here: parsing and validation, then one service call. */
@RestController
public class IngestController {

    static final int MAX_LINES = 1000;
    static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final MediaType NDJSON = MediaType.parseMediaType("application/x-ndjson");

    private final LineValidator validator;
    private final IngestService service;

    public IngestController(LineValidator validator, IngestService service) {
        this.validator = validator;
        this.service = service;
    }

    @PostMapping(path = "/api/v1/reports/batch", produces = MediaType.APPLICATION_JSON_VALUE)
    public BatchResult batch(HttpServletRequest request) throws IOException {
        checkContentType(request.getContentType());
        String body = readLimited(request.getInputStream());

        List<String> lines = new ArrayList<>();
        for (String raw : body.split("\n", -1)) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (line.isBlank()) continue;
            lines.add(line);
            if (lines.size() > MAX_LINES) {
                throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE",
                        "at most " + MAX_LINES + " non-empty lines per request");
            }
        }

        List<ValidReport> valid = new ArrayList<>(lines.size());
        List<Rejection> rejected = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Object result = validator.validate(i + 1, lines.get(i));
            if (result instanceof ValidReport v) valid.add(v); else rejected.add((Rejection) result);
        }
        return service.ingest(lines.size(), valid, rejected, RequestIdFilter.currentRequestId());
    }

    private static void checkContentType(String contentType) {
        try {
            if (contentType != null && NDJSON.isCompatibleWith(MediaType.parseMediaType(contentType))
                    && !MediaType.parseMediaType(contentType).isWildcardSubtype()) {
                return;
            }
        } catch (RuntimeException ignored) {
            // falls through to 415
        }
        throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                "Content-Type must be application/x-ndjson");
    }

    private static String readLimited(InputStream in) throws IOException {
        byte[] bytes = in.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "at most 5 MB per request");
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
