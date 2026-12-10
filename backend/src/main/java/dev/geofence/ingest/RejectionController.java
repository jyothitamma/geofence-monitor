package dev.geofence.ingest;

import dev.geofence.common.Cursor;
import dev.geofence.common.Limits;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * R6: every rejected line can be inspected later - what it was, why, and when.
 * SUPERVISOR only, because a raw line can hold anything the upstream sent.
 */
@RestController
public class RejectionController {

    public record RejectedLine(String rejectionId, Instant receivedAt, String requestId, int line, String code,
                               String detail, String rawLine, boolean rawTruncated) {}
    public record Page(List<RejectedLine> items, String nextCursor) {}

    private final JdbcTemplate jdbc;

    public RejectionController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/v1/rejections")
    @Transactional(readOnly = true)
    public Page list(@RequestParam(required = false) String code,
                     @RequestParam(required = false) Integer limit,
                     @RequestParam(required = false) String cursor) {
        int n = Limits.check(limit, 100, 500);
        long after = cursor == null ? 0 : Cursor.decode(cursor);
        List<RejectedLine> rows = jdbc.query("""
                SELECT rejection_id, received_at, request_id, line_no, code, detail, raw_line, raw_truncated
                FROM rejected_line WHERE rejection_id > ? AND (?::text IS NULL OR code = ?)
                ORDER BY rejection_id LIMIT ?""",
                (rs, i) -> new RejectedLine(Long.toString(rs.getLong(1)), rs.getObject(2, OffsetDateTime.class).toInstant(),
                        rs.getString(3), rs.getInt(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getBoolean(8)),
                after, code, code, n + 1);
        if (rows.size() <= n) return new Page(rows, null);
        List<RejectedLine> page = List.copyOf(rows.subList(0, n));
        return new Page(page, Cursor.encode(Long.parseLong(page.get(n - 1).rejectionId())));
    }
}
