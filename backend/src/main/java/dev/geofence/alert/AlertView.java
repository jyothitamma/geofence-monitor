package dev.geofence.alert;

import java.time.Instant;

/** The Alert schema of openapi.yaml. {@code version} is an extra field the console uses to
 *  order live updates; the contract allows additional properties. */
public record AlertView(String alertId, String assetId, String zoneId, String status, Instant openedAt,
                        String triggerReportId, Instant triggerObservedAt, String claimedBy, Instant claimedAt,
                        String resolvedBy, Instant resolvedAt, String resolutionNote, int version) {}
