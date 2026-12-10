package dev.geofence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/**
 * Starts the real application on a random port against a real PostGIS database (Testcontainers)
 * and talks to it over HTTP, exactly like a client would. The database is shared by all test
 * classes; every test uses its own asset ids so tests do not interfere.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class IntegrationTestBase {

    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres"));
    static final Map<String, String> PASSWORDS = new LinkedHashMap<>();
    static final Path USERS_FILE;

    static {
        DB.start();
        try {
            USERS_FILE = Files.createTempFile("users", ".json");
            List<Map<String, String>> users = new ArrayList<>();
            addUser(users, "feed", "INGEST");
            addUser(users, "sup01", "SUPERVISOR");
            for (int i = 1; i <= 20; i++) addUser(users, String.format("op%02d", i), "OPERATOR");
            new ObjectMapper().writeValue(USERS_FILE.toFile(), users);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void addUser(List<Map<String, String>> users, String name, String role) {
        String password = UUID.randomUUID().toString();   // generated per run: no password in the repository
        PASSWORDS.put(name, password);
        users.add(Map.of("username", name, "password", password, "role", role));
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("spring.datasource.hikari.maximum-pool-size", () -> "30");
        r.add("spring.flyway.enabled", () -> "true");
        r.add("geofence.users-file", USERS_FILE::toString);
        r.add("geofence.jwt-secret", () -> "test-secret-test-secret-test-secret-0123456789");
    }

    @LocalServerPort int port;
    @Autowired protected JdbcTemplate jdbc;
    protected final ObjectMapper json = new ObjectMapper();
    protected final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static final Map<String, String> TOKENS = new ConcurrentHashMap<>();
    private static int assetCounter = 0;

    @BeforeEach
    void warm() {
        token("feed");
    }

    /** A fresh asset id for each use, so tests never share assets. */
    protected static synchronized String newAsset() {
        return String.format("T-%s-%05d", Long.toString(System.nanoTime() % 100000, 36).toUpperCase(), ++assetCounter);
    }

    protected static String newReportId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    protected String token(String user) {
        return TOKENS.computeIfAbsent(user, u -> {
            Resp r = call("POST", "/api/v1/auth/login", null, "application/json",
                    "{\"username\":\"" + u + "\",\"password\":\"" + PASSWORDS.get(u) + "\"}");
            if (r.status() != 200) throw new IllegalStateException("login failed for " + u + ": " + r.body());
            return r.json().get("accessToken").asText();
        });
    }

    public record Resp(int status, String body, JsonNode json, String contentType) {}

    protected Resp call(String method, String path, String user, String contentType, String body) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(30));
        if (user != null) b.header("Authorization", "Bearer " + token(user));
        if (contentType != null) b.header("Content-Type", contentType);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try {
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode node = null;
            try {
                if (!r.body().isEmpty()) node = json.readTree(r.body());
            } catch (IOException ignored) {
            }
            return new Resp(r.statusCode(), r.body(), node, r.headers().firstValue("Content-Type").orElse(""));
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    protected Resp get(String path, String user) {
        return call("GET", path, user, null, null);
    }

    protected Resp batch(String... lines) {
        return call("POST", "/api/v1/reports/batch", "feed", "application/x-ndjson", String.join("\n", lines) + "\n");
    }

    protected Resp claim(String alertId, String user) {
        return call("POST", "/api/v1/alerts/" + alertId + "/claim", user, null, null);
    }

    protected Resp release(String alertId, String user) {
        return call("POST", "/api/v1/alerts/" + alertId + "/release", user, null, null);
    }

    protected Resp resolve(String alertId, String user, String note) {
        String body = note == null ? "{}" : "{\"note\":" + quote(note) + "}";
        return call("POST", "/api/v1/alerts/" + alertId + "/resolve", user, "application/json", body);
    }

    protected String quote(String s) {
        try {
            return json.writeValueAsString(s);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One feed line. observedAt is minutes after 06:00 on the feed day. */
    protected String report(String reportId, String assetId, double minute, double lat, double lon) {
        long millis = Math.round(minute * 60_000);
        String ts = java.time.Instant.parse("2026-11-02T06:00:00Z").plusMillis(millis).toString();
        return String.format(Locale.ROOT,
                "{\"reportId\":\"%s\",\"assetId\":\"%s\",\"kind\":\"SURFACE\",\"observedAt\":\"%s\",\"lat\":%s,\"lon\":%s,\"speedKn\":10.0,\"headingDeg\":90.0,\"source\":\"SAT-1\"}",
                reportId, assetId, ts, lat, lon);
    }

    /** Runs the tasks at the same moment on separate threads and returns their results in order. */
    protected <T> List<T> parallel(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CyclicBarrier start = new CyclicBarrier(tasks.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> t : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return t.call();
                }));
            }
            List<T> out = new ArrayList<>();
            for (Future<T> f : futures) out.add(f.get(120, TimeUnit.SECONDS));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    // Points used by many tests (zones from the supplied zones.geojson)
    protected static final double[] OUTSIDE = {36.0, 169.5};        // lat, lon: in no zone
    protected static final double[] IN_Z01 = {38.3, 168.4};         // Alpha Range
    protected static final double[] IN_Z03_HOLE = {39.6, 173.2};    // inside the hole of Charlie Basin
    protected static final double[] IN_Z03 = {39.2, 172.7};         // Charlie Basin, outside the hole
    protected static final double[] IN_Z04_Z05 = {32.6, 174.8};     // Delta and Echo overlap
    protected static final double[] IN_Z06_PART2 = {33.5, 168.1};   // Foxtrot Islands, second part
    protected static final double[] IN_Z08_WEST = {34.5, 179.6};    // Hotel Line, west of 180
    protected static final double[] IN_Z08_EAST = {34.5, -179.6};   // Hotel Line, east of 180
    protected static final double[] FAR_FROM_Z08 = {34.5, 10.0};    // would be "inside" an unsplit Z-08
    protected static final double[] IN_Z09_ADVISORY = {40.8, 169.9};

    protected List<JsonNode> alertsOf(String assetId) {
        JsonNode items = get("/api/v1/alerts?assetId=" + assetId + "&limit=500", "op01").json().get("items");
        List<JsonNode> out = new ArrayList<>();
        items.forEach(out::add);
        return out;
    }
}
