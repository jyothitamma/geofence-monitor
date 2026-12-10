package dev.geofence.stream;

import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Live updates for the console as Server-Sent Events. The token is sent in the Authorization
 * header (the console reads the stream with fetch), never in the URL, so it cannot end up in
 * an access log. Events: hello, positions, alerts, heartbeat, resync.
 */
@RestController
public class StreamController {

    private final StreamHub hub;

    public StreamController(StreamHub hub) {
        this.hub = hub;
    }

    @GetMapping(path = "/api/v1/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@AuthenticationPrincipal Jwt jwt) {
        return hub.connect(jwt.getSubject());
    }
}
