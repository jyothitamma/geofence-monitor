package dev.geofence.asset;

import java.time.Instant;

public record AssetView(String assetId, String kind, String reportId, Instant observedAt, double lat, double lon,
                        Double speedKn, Double headingDeg, String source) {}
