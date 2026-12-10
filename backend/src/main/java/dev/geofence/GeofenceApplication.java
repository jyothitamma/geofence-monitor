package dev.geofence;

import org.flywaydb.core.Flyway;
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
     */
    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("migrate")) {
            migrate();
            return;
        }
        SpringApplication.run(GeofenceApplication.class, args);
    }

    private static void migrate() {
        String target = env("FLYWAY_TARGET", "latest");
        var result = Flyway.configure()
                .dataSource(env("DB_URL", "jdbc:postgresql://localhost:5432/geofence"),
                        env("DB_USER", "geofence"), env("DB_PASSWORD", ""))
                .locations("classpath:db/migration")
                .placeholderReplacement(false)   // V2 embeds GeoJSON, which may contain "${"
                .target(target)
                .load()
                .migrate();
        System.out.printf("{\"message\":\"migrations applied\",\"count\":%d,\"schemaVersion\":\"%s\"}%n",
                result.migrationsExecuted, result.targetSchemaVersion);
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }
}
