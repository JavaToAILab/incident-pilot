package io.github.javatoailab.incidentpilot.app;

import jakarta.annotation.PreDestroy;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Pushes incident changes to every connected browser as server-sent events.
 *
 * <p>Two rules keep slow clients from hurting the pipeline:
 * <ul>
 *   <li>Events are written on one dedicated thread, never on a Kafka listener or summary worker
 *       thread. A browser on a bad network can delay other browsers' events, but it can't stop alerts
 *       being consumed or summaries being made.</li>
 *   <li>A client that fails a write is dropped. Browsers reconnect on their own, and a reconnecting
 *       client gets a fresh snapshot, so nothing needs to be replayed.</li>
 * </ul>
 * A comment line goes out every 15 seconds, so proxies and load balancers don't close a quiet stream.
 */
@Component
public class IncidentEvents {

    /** Browsers reconnect after this; the snapshot on reconnect means nothing is lost. */
    static final Duration STREAM_TIMEOUT = Duration.ofMinutes(30);
    static final Duration HEARTBEAT = Duration.ofSeconds(15);

    private static final System.Logger LOG = System.getLogger(IncidentEvents.class.getName());

    private final List<SseEmitter> clients = new CopyOnWriteArrayList<>();
    private final AtomicLong sequence = new AtomicLong();
    private final ScheduledExecutorService sender = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("sse-sender").daemon().factory());

    public IncidentEvents() {
        sender.scheduleAtFixedRate(this::heartbeat, HEARTBEAT.toSeconds(), HEARTBEAT.toSeconds(), TimeUnit.SECONDS);
    }

    /**
     * A new stream that starts with every incident as it is now. The snapshot is taken on the sender
     * thread, in line with published events, so a change made while the client connects is either in
     * the snapshot or sent after it, never lost in between.
     */
    public SseEmitter subscribe(Supplier<List<IncidentView>> snapshot) {
        SseEmitter client = new SseEmitter(STREAM_TIMEOUT.toMillis());
        client.onCompletion(() -> clients.remove(client));
        client.onTimeout(() -> clients.remove(client));
        client.onError(e -> clients.remove(client));
        sender.execute(() -> {
            try {
                client.send(SseEmitter.event().id(String.valueOf(sequence.get())).name("snapshot")
                        .data(snapshot.get(), MediaType.APPLICATION_JSON));
                clients.add(client);
            } catch (Exception e) {
                client.completeWithError(e);
            }
        });
        return client;
    }

    /**
     * Publishes the incident as it is now. The snapshot is taken and queued under the incident's lock,
     * so two threads changing the same incident can't deliver its states out of order.
     *
     * @param name the event type, e.g. {@code incident.opened} or {@code summary.accepted}
     */
    void publish(String name, Incident incident) {
        synchronized (incident) {
            publish(name, incident.view());
        }
    }

    private void publish(String name, IncidentView view) {
        long id = sequence.incrementAndGet();
        sender.execute(() -> {
            for (SseEmitter client : clients) {
                try {
                    client.send(SseEmitter.event().id(String.valueOf(id)).name(name)
                            .data(view, MediaType.APPLICATION_JSON));
                } catch (Exception e) {
                    clients.remove(client);
                    client.completeWithError(e);
                }
            }
        });
    }

    public int clients() {
        return clients.size();
    }

    private void heartbeat() {
        for (SseEmitter client : clients) {
            try {
                client.send(SseEmitter.event().comment("keep-alive"));
            } catch (Exception e) {
                clients.remove(client);
                client.completeWithError(e);
            }
        }
    }

    @PreDestroy
    void close() {
        sender.shutdown();
        for (SseEmitter client : clients) {
            client.complete();
        }
        LOG.log(System.Logger.Level.DEBUG, "sse streams closed");
    }
}
