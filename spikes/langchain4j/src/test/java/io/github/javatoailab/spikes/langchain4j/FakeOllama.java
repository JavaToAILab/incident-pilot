package io.github.javatoailab.spikes.langchain4j;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A stand-in for Ollama's /api/chat that records every request body and answers with a fixed
 * reply. It shows exactly what a framework puts on the wire, which no amount of reading its
 * docs will.
 */
final class FakeOllama implements AutoCloseable {

    final List<String> requests = new ArrayList<>();
    private final HttpServer server;
    private volatile String content;

    FakeOllama(String content) throws IOException {
        this.content = content;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            synchronized (requests) {
                requests.add(body);
            }
            String reply = "{\"model\":\"llama3.2\",\"created_at\":\"2026-11-03T02:13:05Z\","
                    + "\"message\":{\"role\":\"assistant\",\"content\":" + jsonString(this.content) + "},"
                    + "\"done\":true,\"done_reason\":\"stop\",\"total_duration\":1000000,"
                    + "\"prompt_eval_count\":1174,\"eval_count\":206}";
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void reply(String content) {
        this.content = content;
    }

    String last() {
        synchronized (requests) {
            return requests.getLast();
        }
    }

    static String jsonString(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
