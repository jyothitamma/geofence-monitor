package dev.geofence.stats;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.Map;

@Service
public class StatsService {

    public record Alerts(long open, long claimed, long resolved) {}
    public record Stats(long received, long accepted, long duplicates, long rejected, long assets, Alerts alerts,
                        long conflictingDuplicates) {}

    private final JdbcTemplate jdbc;

    public StatsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** One read-only transaction, so the totals are one consistent snapshot. */
    @Transactional(readOnly = true)
    public Stats current() {
        long[] t = jdbc.queryForObject("""
                SELECT sum(received), sum(accepted), sum(duplicates), sum(rejected), sum(conflicting_duplicates),
                       (SELECT count(*) FROM asset)
                FROM ingest_stats""", (rs, i) -> new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3),
                rs.getLong(4), rs.getLong(5), rs.getLong(6)});
        Map<String, Long> byStatus = new HashMap<>();
        jdbc.query("SELECT status, count(*) FROM alert GROUP BY status",
                rs -> { byStatus.put(rs.getString(1), rs.getLong(2)); });
        return new Stats(t[0], t[1], t[2], t[3], t[5],
                new Alerts(byStatus.getOrDefault("OPEN", 0L), byStatus.getOrDefault("CLAIMED", 0L),
                        byStatus.getOrDefault("RESOLVED", 0L)), t[4]);
    }
}
