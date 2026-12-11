package dev.geofence.stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The consoles connected to THIS instance. Each console gets its own small queue and its own
 * (virtual) sender thread, so one slow browser cannot hold up the others or the change feed.
 * When a console's queue is full, its pending updates are dropped and it is told to reload
 * ("resync"): it then fetches a fresh snapshot over REST. Nothing is lost, only re-read.
 */
@Component
public class StreamHub {

    public record Position(String assetId, String kind, String reportId, Instant observedAt, double lat, double lon,
                           Double speedKn, Double headingDeg, String source, String sourceType) {}

    record Event(String name, Object data) {}

    private static final Logger log = LoggerFactory.getLogger(StreamHub.class);
    private static final int QUEUE = 64;
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();

    public int connected() {
        return clients.size();
    }

    public SseEmitter connect(String user) {
        SseEmitter emitter = new SseEmitter(30 * 60_000L);   // the console reconnects after 30 minutes
        Client c = new Client(emitter, user);
        clients.add(c);
        emitter.onCompletion(c::close);
        emitter.onTimeout(c::close);
        emitter.onError(e -> c.close());
        c.offer(new Event("hello", Map.of("serverTime", Instant.now().toString())));
        Thread.ofVirtual().name("sse-" + user).start(c::run);
        return emitter;
    }

    void broadcast(String name, Object data) {
        Event e = new Event(name, data);
        for (Client c : clients) c.offer(e);
    }

    /** A heartbeat every 5 s: the console treats 12 s of silence as a lost connection, so an operator sees
     *  the warning well within a 30-second network loss. Also keeps proxies from closing an idle stream. */
    @Scheduled(fixedDelay = 5_000)
    void heartbeat() {
        broadcast("heartbeat", Map.of("serverTime", Instant.now().toString()));
    }

    private final class Client {
        final SseEmitter emitter;
        final String user;
        final BlockingQueue<Event> queue = new ArrayBlockingQueue<>(QUEUE);
        final AtomicBoolean open = new AtomicBoolean(true);

        Client(SseEmitter emitter, String user) {
            this.emitter = emitter;
            this.user = user;
        }

        void offer(Event e) {
            if (!queue.offer(e)) {               // too slow: drop and ask for a reload
                queue.clear();
                queue.offer(new Event("resync", Map.of("reason", "client too slow")));
            }
        }

        void run() {
            try {
                while (open.get()) {
                    Event e = queue.poll(1, java.util.concurrent.TimeUnit.SECONDS);
                    if (e == null) continue;
                    emitter.send(SseEmitter.event().name(e.name()).data(e.data()));
                }
            } catch (IOException | IllegalStateException e) {
                log.debug("Stream closed for {}", user);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                close();
            }
        }

        void close() {
            if (open.compareAndSet(true, false)) {
                clients.remove(this);
                try {
                    emitter.complete();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }
}
