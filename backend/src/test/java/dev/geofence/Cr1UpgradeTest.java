package dev.geofence;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The CR-1 upgrade, step by step, on its own database that starts at v1.0.0 (schema version 2):
 * expand (V3) -> rows written by old and new writers -> the contract step is refused while rows are
 * NULL -> backfill (stopped half way and resumed) -> contract (V4-V6).
 */
class Cr1UpgradeTest {

    static final org.testcontainers.containers.PostgreSQLContainer<?> DB = IntegrationTestBase.DB;

    Flyway flyway(String url, String target) {
        return Flyway.configure().dataSource(url, DB.getUsername(), DB.getPassword())
                .locations("classpath:db/migration").placeholderReplacement(false).target(target).load();
    }

    long count(Connection c, String sql) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    void upgradeFromV1ToV11() throws Exception {
        String name = "cr1_" + System.nanoTime();
        try (Connection admin = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             Statement s = admin.createStatement()) {
            s.execute("CREATE DATABASE " + name);
        }
        String url = DB.getJdbcUrl().replaceAll("/[^/?]+(\\?|$)", "/" + name + "$1");

        flyway(url, "2").migrate();                                    // v1.0.0 schema
        try (Connection c = DriverManager.getConnection(url, DB.getUsername(), DB.getPassword());
             Statement s = c.createStatement()) {
            s.execute("""
                    INSERT INTO report (report_id, asset_id, observed_at, lat, lon, source)
                    SELECT 'r' || lpad(g::text, 6, '0'), 'AST-00001', now(), 1, 1,
                           (ARRAY['SAT-1', 'GND-2', 'MOB-3', 'XYZ-9', NULL])[1 + g % 5]
                    FROM generate_series(1, 2000) g""");

            flyway(url, "3").migrate();                                // step 1: expand
            assertThat(count(c, "SELECT count(*) FROM report WHERE source_type IS NULL")).isEqualTo(2000);
            s.execute("INSERT INTO report (report_id, asset_id, observed_at, lat, lon, source) "
                    + "VALUES ('z-new', 'AST-00001', now(), 1, 1, 'GND-9')");   // a v1.0.0 writer after V3
            assertThat(count(c, "SELECT count(*) FROM report WHERE report_id = 'z-new' AND source_type = 'GROUND'")).isEqualTo(1);

            // the contract steps refuse to complete while old rows are NULL, and leave nothing half done
            assertThatThrownBy(() -> flyway(url, "latest").migrate()).isInstanceOf(FlywayException.class);
            assertThat(count(c, "SELECT count(*) FROM flyway_schema_history WHERE version = '5' AND success")).isZero();
            s.execute("ALTER TABLE report DROP CONSTRAINT IF EXISTS report_source_type_nn");   // undo of V4 (rollback script)
            s.execute("DELETE FROM flyway_schema_history WHERE version IN ('4', '5')");

            // backfill: simulate a stop after part of the work, then resume
            s.execute("UPDATE cr1_backfill_progress SET last_key = 'r001000' WHERE id = 1");
            s.execute("UPDATE report SET source_type = source_type_of(source) WHERE report_id <= 'r001000'");
            Cr1Backfill.run(url, DB.getUsername(), DB.getPassword(), 300, 0);
            assertThat(count(c, "SELECT count(*) FROM report WHERE source_type IS NULL")).isZero();
            assertThat(count(c, "SELECT rows_done FROM cr1_backfill_progress")).isEqualTo(1000);   // only the rest
            assertThat(count(c, "SELECT count(*) FROM report WHERE source_type <> source_type_of(source)")).isZero();

            flyway(url, "latest").migrate();                           // steps 4-6: contract
            assertThat(count(c, "SELECT count(*) FROM information_schema.columns WHERE table_name = 'report' "
                    + "AND column_name = 'source_type' AND is_nullable = 'NO'")).isEqualTo(1);
            assertThat(count(c, "SELECT count(*) FROM pg_constraint WHERE conname = 'report_source_type_ck' AND convalidated")).isEqualTo(1);
        }
    }
}
