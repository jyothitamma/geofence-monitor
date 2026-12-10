package dev.geofence.ingest;

import java.util.List;

/** Response of POST /api/v1/reports/batch (BatchResult in openapi.yaml). */
public record BatchResult(int received, int accepted, int duplicates, int rejected,
                          List<LineRejection> rejections) {
    public record LineRejection(int line, String code, String detail) {}
}
