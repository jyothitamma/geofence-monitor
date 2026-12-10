package dev.geofence.stats;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

@RestController
public class StatsController {

    public record Alerts(long open, long claimed, long resolved) {}
    public record Stats(long received, long accepted, long duplicates, long rejected, long assets, Alerts alerts,
                        long conflictingDuplicates) {}

    private final JdbcTemplate jdbc;

    public StatsController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** One read-only transaction, so the totals are one consistent snapshot. */
    @GetMapping("/api/v1/stats")
    @Transactional(readOnly = true)
    public Stats stats() {
        Stats s = jdbc.queryForObject("""
                SELECT sum(received), sum(accepted), sum(duplicates), sum(rejected), sum(conflicting_duplicates),
                       (SELECT count(*) FROM asset)
                FROM ingest_stats""", (rs, i) -> new Stats(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                rs.getLong(4), rs.getLong(6), null, rs.getLong(5)));
        Map<String, Long> byStatus = new HashMap<>();
        jdbc.query("SELECT status, count(*) FROM alert GROUP BY status",
                rs -> { byStatus.put(rs.getString(1), rs.getLong(2)); });
        return new Stats(s.received(), s.accepted(), s.duplicates(), s.rejected(), s.assets(),
                new Alerts(byStatus.getOrDefault("OPEN", 0L), byStatus.getOrDefault("CLAIMED", 0L),
                        byStatus.getOrDefault("RESOLVED", 0L)), s.conflictingDuplicates());
    }
}
