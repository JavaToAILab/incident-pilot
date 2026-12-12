package io.github.javatoailab.incidentpilot.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A stand-in for Ollama's {@code /api/chat}. It records every request body and, by default, answers with
 * a summary that passes IncidentPilot's checks: it quotes the first ERROR line it was sent as evidence.
 * Latency, HTTP status and stop reason can be changed per test.
 */
final class FakeOllama implements AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpServer server;
    private final List<String> requests = new ArrayList<>();
    private final List<String> embedRequests = new ArrayList<>();
    private final AtomicInteger calls = new AtomicInteger();
    private volatile Duration latency = Duration.ZERO;
    private volatile int status = 200;
    private volatile String doneReason = "stop";

    FakeOllama() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/api/chat", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            synchronized (requests) {
                requests.add(body);
            }
            calls.incrementAndGet();
            sleep(latency);
            byte[] bytes;
            int code = status;
            if (code == 200) {
                bytes = reply(body).getBytes(StandardCharsets.UTF_8);
            } else {
                bytes = "{\"error\":\"model is overloaded\"}".getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.createContext("/api/embed", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            synchronized (embedRequests) {
                embedRequests.add(body);
            }
            JsonNode request = JSON.readTree(body);
            ObjectNode response = JSON.createObjectNode();
            response.put("model", request.path("model").asText());
            var embeddings = response.putArray("embeddings");
            JsonNode input = request.path("input");
            for (JsonNode text : input.isArray() ? input : JSON.createArrayNode().add(input)) {
                var vector = embeddings.addArray();
                for (float f : hashVector(text.asText())) {
                    vector.add(f);
                }
            }
            byte[] bytes = JSON.writeValueAsBytes(response);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    /** Word-hash vectors: similar wording, similar vectors. Enough to test plumbing, nothing about meaning. */
    static float[] hashVector(String text) {
        float[] v = new float[64];
        for (String word : text.toLowerCase(java.util.Locale.ROOT).split("[^a-z0-9]+")) {
            if (word.length() > 1) {
                v[Math.floorMod(word.hashCode(), v.length)] += 1;
            }
        }
        v[0] += 0.01f;
        return v;
    }

    /** Every /api/embed request body received, oldest first. */
    List<JsonNode> embedRequests() {
        synchronized (embedRequests) {
            return embedRequests.stream().map(b -> {
                try {
                    return JSON.readTree(b);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).toList();
        }
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    FakeOllama latency(Duration latency) {
        this.latency = latency;
        return this;
    }

    FakeOllama status(int status) {
        this.status = status;
        return this;
    }

    FakeOllama doneReason(String doneReason) {
        this.doneReason = doneReason;
        return this;
    }

    /** Back to answering promptly and correctly. */
    void reset() {
        latency = Duration.ZERO;
        status = 200;
        doneReason = "stop";
    }

    int calls() {
        return calls.get();
    }

    /** Requests whose body contains the marker, so a test counts only its own calls. */
    int callsContaining(String marker) {
        synchronized (requests) {
            return (int) requests.stream().filter(r -> r.contains(marker)).count();
        }
    }

    JsonNode lastRequest() {
        synchronized (requests) {
            try {
                return JSON.readTree(requests.getLast());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private String reply(String requestBody) throws IOException {
        JsonNode request = JSON.readTree(requestBody);
        String user = "";
        for (JsonNode message : request.path("messages")) {
            if ("user".equals(message.path("role").asText())) {
                user = message.path("content").asText();
            }
        }
        String service = user.lines().filter(l -> l.startsWith("service: ")).map(l -> l.substring(9).trim())
                .findFirst().orElse("unknown");
        String evidence = user.lines().filter(l -> l.contains("ERROR") && l.length() >= 40).findFirst().orElse(null);

        ObjectNode summary = JSON.createObjectNode();
        summary.put("severity", "SEV2");
        summary.put("suspected_component", service);
        summary.put("summary", service + " is failing requests; see the quoted error.");
        var list = summary.putArray("evidence");
        if (evidence != null) {
            list.add(evidence.strip());
        }
        summary.put("confidence", "medium");
        summary.putArray("unknowns").add("what changed just before the errors started");

        ObjectNode response = JSON.createObjectNode();
        response.put("model", request.path("model").asText("llama3.2"));
        response.put("created_at", "2026-11-03T02:13:05Z");
        ObjectNode message = response.putObject("message");
        message.put("role", "assistant");
        message.put("content", JSON.writeValueAsString(summary));
        response.put("done", true);
        response.put("done_reason", doneReason);
        response.put("prompt_eval_count", 1174);
        response.put("eval_count", 206);
        return JSON.writeValueAsString(response);
    }

    private static void sleep(Duration d) {
        if (d.isZero()) {
            return;
        }
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
