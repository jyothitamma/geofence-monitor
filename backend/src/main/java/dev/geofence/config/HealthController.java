package dev.geofence.config;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Readiness of this instance: 200 only when it can reach the database. */
@RestController
public class HealthController {
    private final DatabaseHealth db;

    public HealthController(DatabaseHealth db) {
        this.db = db;
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        return db.up() ? ResponseEntity.ok(Map.of("status", "UP"))
                : ResponseEntity.status(503).body(Map.of("status", "DOWN"));
    }
}
