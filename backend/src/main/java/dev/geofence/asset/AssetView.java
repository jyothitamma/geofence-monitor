package dev.geofence.asset;

import java.time.Instant;

/** sourceType (CR-1, v1.1.0) is the source type of the latest report; extra field allowed by the contract. */
public record AssetView(String assetId, String kind, String reportId, Instant observedAt, double lat, double lon,
                        Double speedKn, Double headingDeg, String source, String sourceType) {}
