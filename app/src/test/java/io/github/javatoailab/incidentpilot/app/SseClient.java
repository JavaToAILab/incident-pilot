package io.github.javatoailab.incidentpilot.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Reads {@code /incidents/stream} the way a browser's EventSource does, and remembers when each event
 * arrived. Used by the tests and by the storm report to measure what a user would see.
 */
final class SseClient implements AutoCloseable {

    record Event(String name, JsonNode data, Instant receivedAt) {
        String incidentId() {
            return data.path("id").asText();
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final List<Event> events = new ArrayList<>();
    private final HttpClient http = HttpClient.newHttpClient();
    private final CompletableFuture<HttpResponse<Stream<String>>> response;

    SseClient(String url) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).header("Accept", "text/event-stream").build();
        response = http.sendAsync(request, HttpResponse.BodyHandlers.ofLines());
        response.thenAcceptAsync(r -> {
            String name = "message";
            StringBuilder data = new StringBuilder();
            var lines = r.body().iterator();
            while (lines.hasNext()) {
                String line = lines.next();
                if (line.isEmpty()) {
                    if (!data.isEmpty()) {
                        add(name, data.toString());
                    }
                    name = "message";
                    data.setLength(0);
                } else if (line.startsWith("event:")) {
                    name = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    data.append(line.substring(5).trim());
                }
            }
        });
    }

    private void add(String name, String data) {
        try {
            JsonNode node = JSON.readTree(data);
            synchronized (events) {
                events.add(new Event(name, node, Instant.now()));
                events.notifyAll();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    List<Event> events() {
        synchronized (events) {
            return List.copyOf(events);
        }
    }

    List<Event> named(String name) {
        return events().stream().filter(e -> e.name().equals(name)).toList();
    }

    /** Waits until {@code count} events match, or fails after the timeout. */
    List<Event> await(Predicate<Event> match, int count, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (events) {
            while (true) {
                List<Event> matching = events.stream().filter(match).toList();
                if (matching.size() >= count) {
                    return matching;
                }
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    throw new AssertionError("expected " + count + " matching events within " + timeout
                            + ", got " + matching.size() + "; all events: "
                            + events.stream().map(e -> e.name() + " " + e.incidentId()).toList());
                }
                events.wait(Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
            }
        }
    }

    @Override
    public void close() {
        response.cancel(true);
        http.shutdownNow();
    }
}
