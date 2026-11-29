package io.github.javatoailab.incidentpilot.app;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The last few minutes of log lines for each service, kept in memory so they are there when an alert
 * arrives.
 *
 * <p>Logs and alerts come in on different topics, at different rates, from different producers. An
 * alert says "something is wrong with payment-service"; the evidence is in the lines that arrived just
 * before it, and a few that arrive just after. This is the "join" between the two streams: a bounded
 * buffer per service, by count and by age, so a noisy service can't take all the memory.
 */
@Component
public class LogWindow {

    private record Entry(String line, Instant receivedAt) {
    }

    private final Map<String, Deque<Entry>> byService = new ConcurrentHashMap<>();
    private final int maxLines;
    private final java.time.Duration maxAge;
    private final Clock clock;

    public LogWindow(PilotProperties properties, Clock clock) {
        this.maxLines = properties.logs().maxLinesPerService();
        this.maxAge = properties.logs().maxAge();
        this.clock = clock;
        if (maxLines <= 0) {
            throw new IllegalArgumentException("incident-pilot.logs.max-lines-per-service must be positive");
        }
    }

    public void append(String service, String line) {
        Instant now = clock.instant();
        Deque<Entry> lines = byService.computeIfAbsent(service, s -> new ArrayDeque<>());
        synchronized (lines) {
            lines.addLast(new Entry(line, now));
            while (lines.size() > maxLines) {
                lines.removeFirst();
            }
            expire(lines, now);
        }
    }

    /** The service's recent lines, oldest first, as they will be handed to the context builder. */
    public List<String> snapshot(String service) {
        Deque<Entry> lines = byService.get(service);
        if (lines == null) {
            return List.of();
        }
        synchronized (lines) {
            expire(lines, clock.instant());
            return lines.stream().map(Entry::line).toList();
        }
    }

    public int size(String service) {
        Deque<Entry> lines = byService.get(service);
        if (lines == null) {
            return 0;
        }
        synchronized (lines) {
            return lines.size();
        }
    }

    private void expire(Deque<Entry> lines, Instant now) {
        Instant cutoff = now.minus(maxAge);
        while (!lines.isEmpty() && lines.peekFirst().receivedAt().isBefore(cutoff)) {
            lines.removeFirst();
        }
    }
}
