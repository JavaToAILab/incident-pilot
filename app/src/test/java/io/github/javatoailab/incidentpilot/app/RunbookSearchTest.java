package io.github.javatoailab.incidentpilot.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.javatoailab.incidentpilot.runbooks.Embedder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The runbook index in the running application: built in the background with the Spring AI embedder,
 * saved, reused when nothing changed, and rebuilt when the embedding space did.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}"})
@EmbeddedKafka(partitions = 1, topics = {"incident.alerts", "incident.logs"})
class RunbookSearchTest {

    private static final FakeOllama OLLAMA = new FakeOllama();
    private static final Path INDEX_DIR;

    static {
        try {
            INDEX_DIR = Files.createTempDirectory("runbook-index-test");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.ollama.base-url", OLLAMA::baseUrl);
        registry.add("incident-pilot.runbooks.index-file", () -> INDEX_DIR.resolve("runbooks.index").toString());
    }

    @AfterAll
    static void stop() {
        OLLAMA.close();
    }

    @LocalServerPort
    int port;

    @Autowired
    RunbookSearch search;

    @Autowired
    Embedder embedder;

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void theIndexIsBuiltWithTheConfiguredModelAndPrefixes() throws Exception {
        awaitReady(search);
        List<JsonNode> embeds = OLLAMA.embedRequests();
        JsonNode documents = embeds.stream().filter(r -> r.path("input").size() > 1).findFirst().orElseThrow();
        assertEquals("nomic-embed-text", documents.path("model").asText(), "the model is sent on every request");
        assertTrue(documents.path("input").get(0).asText().startsWith("search_document: "),
                documents.path("input").get(0).asText());
        assertEquals(16, documents.path("input").size(), "chunks are embedded in batches of 16");
        assertEquals("nomic-embed-text (64 dimensions, prefixes 'search_document:' / 'search_query:')",
                embedder.space().describe());
        assertTrue(Files.exists(INDEX_DIR.resolve("runbooks.index")), "the built index is saved");
    }

    @Test
    void searchReturnsTheRightRunbookAtItsBestSection() throws Exception {
        awaitReady(search);
        JsonNode results = get("/runbooks/search?q=" + URLEncoder.encode(
                "export failed: java.io.IOException: No space left on device", StandardCharsets.UTF_8) + "&k=3");
        assertEquals("disk-space-exhaustion", results.get(0).path("runbookId").asText(), results.toString());
        assertEquals(3, results.size());

        JsonNode query = OLLAMA.embedRequests().getLast();
        assertTrue(query.path("input").get(0).asText().startsWith("search_query: "), query.toString());
    }

    @Test
    void aSavedIndexIsReusedOnlyWhileItsSpaceStillMatches() throws Exception {
        awaitReady(search);
        Path file = INDEX_DIR.resolve("runbooks.index");

        int before = documentBatches();
        RunbookSearch again = new RunbookSearch(embedder, file, RunbookSearch.Mode.EMBEDDING);
        again.build();
        assertEquals(RunbookSearch.State.READY, again.state());
        assertTrue(again.detail().startsWith("loaded 100 chunks"), again.detail());
        assertEquals(before, documentBatches(), "nothing re-embedded");

        // Same model, different query/document prefixes: a different space, so the index is rebuilt.
        Embedder noPrefixes = new SpringAiEmbedder(
                org.springframework.ai.ollama.OllamaEmbeddingModel.builder()
                        .ollamaApi(org.springframework.ai.ollama.api.OllamaApi.builder().baseUrl(OLLAMA.baseUrl()).build())
                        .build(),
                "nomic-embed-text", "", "", 16);
        RunbookSearch rebuilt = new RunbookSearch(noPrefixes, file, RunbookSearch.Mode.EMBEDDING);
        rebuilt.build();
        assertTrue(rebuilt.detail().startsWith("embedded 100 chunks"), rebuilt.detail());
        assertTrue(documentBatches() > before);
    }

    private int documentBatches() {
        return (int) OLLAMA.embedRequests().stream().filter(r -> r.path("input").size() > 1).count();
    }

    private JsonNode get(String path) throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    private static void awaitReady(RunbookSearch search) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (search.state() != RunbookSearch.State.READY) {
            if (search.state() == RunbookSearch.State.FAILED || System.nanoTime() > deadline) {
                throw new AssertionError("index not ready: " + search.state() + " " + search.detail());
            }
            Thread.sleep(50);
        }
    }
}
