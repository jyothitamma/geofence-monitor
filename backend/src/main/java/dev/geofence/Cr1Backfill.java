package dev.geofence;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;

/**
 * CR-1 backfill: sets report.source_type on the rows that existed before migration V3 (new rows are
 * filled by the trigger). Built so that it cannot hurt live traffic and can be stopped at any moment:
 *
 *  - small batches (BACKFILL_BATCH rows, default 5,000), each its own short transaction, walking the
 *    primary key in order (keyset), so no batch scans or locks more than it updates;
 *  - only rows still NULL are written: rows written since V3 are skipped without a write;
 *  - the position is saved in the same transaction as each batch (cr1_backfill_progress), so a stop,
 *    crash or restart resumes from the last committed batch and never repeats or skips work;
 *  - a pause after every batch (BACKFILL_PAUSE_MS, default 100 ms), doubled while batches are slow,
 *    leaves room for ingest; lock_timeout 2 s and statement_timeout 60 s mean it backs off instead of
 *    waiting behind, or holding up, anything else.
 * Ingest never updates report rows, so the backfill and live writes never wait on each other's row locks.
 */
final class Cr1Backfill {

    private Cr1Backfill() {}

    static void run(String url, String user, String password, int batch, long pauseMs) {
        try (Connection c = DriverManager.getConnection(url, user, password)) {
            try (Statement s = c.createStatement()) {
                s.execute("SET application_name = 'cr1-backfill'");
                s.execute("SET lock_timeout = '2s'");
                s.execute("SET statement_timeout = '60s'");
            }
            String lastKey;
            long done;
            try (ResultSet rs = c.createStatement().executeQuery(
                    "SELECT last_key, rows_done, finished_at FROM cr1_backfill_progress WHERE id = 1")) {
                rs.next();
                if (rs.getObject("finished_at") != null) {
                    log("backfill already finished", rs.getLong("rows_done"), 0, 0, null);
                    return;
                }
                lastKey = rs.getString("last_key");
                done = rs.getLong("rows_done");
            }
            long estimate;
            try (ResultSet rs = c.createStatement().executeQuery(
                    "SELECT greatest(reltuples, 0)::bigint FROM pg_class WHERE relname = 'report'")) {
                rs.next();
                estimate = rs.getLong(1);
            }

            c.setAutoCommit(false);
            Instant start = Instant.now();
            long scanned = 0, lastLog = 0, slowPause = pauseMs;
            int retries = 0;
            while (true) {
                long t0 = System.nanoTime();
                String maxKey;
                int inBatch, updated;
                try {
                    try (PreparedStatement ps = c.prepareStatement("""
                            WITH b AS (SELECT report_id FROM report WHERE report_id > ? ORDER BY report_id LIMIT ?),
                                 u AS (UPDATE report r SET source_type = source_type_of(r.source)
                                       FROM b WHERE r.report_id = b.report_id AND r.source_type IS NULL
                                       RETURNING 1)
                            SELECT (SELECT max(report_id) FROM b), (SELECT count(*) FROM b), (SELECT count(*) FROM u)""")) {
                        ps.setString(1, lastKey);
                        ps.setInt(2, batch);
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            maxKey = rs.getString(1);
                            inBatch = rs.getInt(2);
                            updated = rs.getInt(3);
                        }
                    }
                    if (inBatch == 0) {
                        try (PreparedStatement ps = c.prepareStatement(
                                "UPDATE cr1_backfill_progress SET finished_at = now(), updated_at = now() WHERE id = 1")) {
                            ps.executeUpdate();
                        }
                        c.commit();
                        log("backfill finished: run migrations to the latest version next", done, scanned,
                                Duration.between(start, Instant.now()).toMillis(), null);
                        return;
                    }
                    try (PreparedStatement ps = c.prepareStatement("""
                            UPDATE cr1_backfill_progress SET last_key = ?, rows_done = rows_done + ?, updated_at = now()
                            WHERE id = 1""")) {
                        ps.setString(1, maxKey);
                        ps.setLong(2, updated);
                        ps.executeUpdate();
                    }
                    c.commit();
                    retries = 0;
                } catch (SQLException e) {
                    c.rollback();
                    if (++retries > 20) throw e;
                    System.out.printf("{\"level\":\"WARN\",\"message\":\"batch failed, retrying\",\"sqlState\":\"%s\"}%n",
                            e.getSQLState());
                    Thread.sleep(Math.min(30_000, 1_000L * retries));
                    continue;
                }
                lastKey = maxKey;
                done += updated;
                scanned += inBatch;
                long ms = (System.nanoTime() - t0) / 1_000_000;
                slowPause = ms > 1_000 ? Math.min(slowPause * 2, 10_000) : pauseMs;   // back off while batches are slow
                long elapsed = Duration.between(start, Instant.now()).toMillis();
                if (elapsed - lastLog >= 5_000) {
                    lastLog = elapsed;
                    log("backfill progress", done, scanned, elapsed, estimate);
                }
                Thread.sleep(slowPause);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("backfill stopped: " + e.getSQLState() + " " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void log(String message, long updated, long scanned, long elapsedMs, Long estimate) {
        double rate = elapsedMs > 0 ? scanned * 1000.0 / elapsedMs : 0;
        String eta = estimate == null || rate == 0 ? "" : String.format(",\"etaSec\":%d",
                (long) (Math.max(0, estimate - scanned) / rate));
        System.out.printf("{\"timestamp\":\"%s\",\"level\":\"INFO\",\"logger\":\"cr1-backfill\",\"message\":\"%s\","
                        + "\"rowsUpdated\":%d,\"rowsScanned\":%d,\"rowsPerSec\":%.0f%s}%n",
                Instant.now(), message, updated, scanned, rate, eta);
    }
}
