package dev.geofence;

import org.flywaydb.core.Flyway;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class GeofenceApplication {

    /**
     * {@code java -jar app.jar}          runs the API server.
     * {@code java -jar app.jar migrate}  applies the schema migrations and exits. Set FLYWAY_TARGET
     *                                     to stop at a given version (used by the CR-1 upgrade).
     * {@code java -jar app.jar backfill} CR-1: fills report.source_type for rows that existed before V3.
     */
    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("migrate")) {
            migrate();
            return;
        }
        if (args.length > 0 && args[0].equals("backfill")) {
            Cr1Backfill.run(env("DB_URL", "jdbc:postgresql://localhost:5432/geofence"), env("DB_USER", "geofence"),
                    dbPassword(), Integer.parseInt(env("BACKFILL_BATCH", "5000")),
                    Long.parseLong(env("BACKFILL_PAUSE_MS", "100")));
            return;
        }
        if (args.length > 0 && args[0].equals("init-secrets")) {
            initSecrets(Path.of(env("SECRETS_DIR", "/run/geofence-secrets")));
            return;
        }
        SpringApplication.run(GeofenceApplication.class, args);
    }

    private static void migrate() {
        String target = env("FLYWAY_TARGET", "latest");
        var result = Flyway.configure()
                .dataSource(env("DB_URL", "jdbc:postgresql://localhost:5432/geofence"),
                        env("DB_USER", "geofence"), dbPassword())
                .locations("classpath:db/migration")
                .placeholderReplacement(false)   // V2 embeds GeoJSON, which may contain "${"
                .connectRetries(30)               // wait for the database instead of failing at once
                .target(target)
                .load()
                .migrate();
        System.out.printf("{\"message\":\"migrations applied\",\"count\":%d,\"schemaVersion\":\"%s\"}%n",
                result.migrationsExecuted, result.targetSchemaVersion);
    }

    /**
     * Creates the database password and the token signing secret on first start, in a volume
     * shared only with the database and the backends. Existing values are never replaced, so a
     * restart or an upgrade keeps them. Nothing secret is in an image or in the repository.
     */
    private static void initSecrets(Path dir) {
        try {
            Files.createDirectories(dir);
            for (String name : new String[]{"db-password", "jwt-secret"}) {
                Path file = dir.resolve(name);
                if (Files.exists(file)) continue;
                byte[] random = new byte[36];
                new SecureRandom().nextBytes(random);
                String value = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
                Files.writeString(file, value, StandardOpenOption.CREATE_NEW);
                file.toFile().setReadable(true, false);   // the database runs as another user
            }
            System.out.println("{\"message\":\"secrets ready\"}");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String dbPassword() {
        String file = System.getenv("DB_PASSWORD_FILE");
        if (file != null && !file.isBlank()) {
            try {
                return Files.readString(Path.of(file)).trim();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return env("DB_PASSWORD", "");
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }
}
