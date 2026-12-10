package dev.geofence.ingest;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.List;

/** Per-instance counters, scraped from the management port (/actuator/prometheus). */
@Component
public class IngestMetrics {
    private final MeterRegistry registry;
    private final Counter received, accepted, duplicates, alertsOpened, conflicting;

    public IngestMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.received = Counter.builder("ingest.lines").tag("outcome", "received").register(registry);
        this.accepted = Counter.builder("ingest.lines").tag("outcome", "accepted").register(registry);
        this.duplicates = Counter.builder("ingest.lines").tag("outcome", "duplicate").register(registry);
        this.alertsOpened = Counter.builder("alerts.opened").register(registry);
        this.conflicting = Counter.builder("ingest.conflicting.duplicates").register(registry);
    }

    void batch(int receivedN, int acceptedN, int duplicatesN, List<Rejection> rejections, int opened, int conflictingN) {
        received.increment(receivedN);
        accepted.increment(acceptedN);
        duplicates.increment(duplicatesN);
        for (Rejection r : rejections) {
            registry.counter("ingest.rejections", "code", r.code()).increment();
        }
        alertsOpened.increment(opened);
        conflicting.increment(conflictingN);
    }
}
