package dev.geofence;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/** A change committed by any request reaches a console connected to the stream. */
class StreamTest extends IntegrationTestBase {

    @Test
    void positionAndAlertChangesAreStreamed() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/stream"))
                .header("Authorization", "Bearer " + token("op01")).timeout(Duration.ofSeconds(30)).build();
        HttpResponse<java.io.InputStream> res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");

        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(res.body()))) {
                String l;
                while ((l = br.readLine()) != null) lines.add(l);
            } catch (Exception ignored) {
            }
        });
        Thread.sleep(1200);   // let the feed take its first snapshot

        String asset = newAsset();
        batch(report(newReportId(), asset, 1, OUTSIDE[0], OUTSIDE[1]), report(newReportId(), asset, 2, IN_Z01[0], IN_Z01[1]));

        boolean sawPosition = false, sawAlert = false;
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline && !(sawPosition && sawAlert)) {
            String l = lines.poll(500, TimeUnit.MILLISECONDS);
            if (l == null || !l.startsWith("data:")) continue;
            if (l.contains("\"assetId\":\"" + asset + "\"") && l.contains("\"lat\"")) sawPosition = true;
            if (l.contains("\"assetId\":\"" + asset + "\"") && l.contains("\"zoneId\":\"Z-01\"")) sawAlert = true;
        }
        reader.interrupt();
        assertThat(sawPosition).as("position streamed").isTrue();
        assertThat(sawAlert).as("alert streamed").isTrue();
    }
}
