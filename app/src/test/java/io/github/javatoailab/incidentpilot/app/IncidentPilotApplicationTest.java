package io.github.javatoailab.incidentpilot.app;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.javatoailab.incidentpilot.llm.ChatRequest;
import io.github.javatoailab.incidentpilot.llm.ChatResponse;
import io.github.javatoailab.incidentpilot.llm.LlmClient;
import io.github.javatoailab.incidentpilot.llm.LlmException;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The application end to end: a real Kafka broker (embedded, in this JVM), the real Spring AI client,
 * and a fake Ollama that records what it was sent. Each test uses its own service names, because the
 * application context, and so the incident list, is shared between them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "incident-pilot.coalesce.settle=1s"})
@EmbeddedKafka(partitions = 3, topics = {"incident.alerts", "incident.logs", "incident.alerts-dlt", "incident.logs-dlt"})
class IncidentPilotApplicationTest {

    private static final FakeOllama OLLAMA = new FakeOllama();

    @DynamicPropertySource
    static void ollama(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.ollama.base-url", OLLAMA::baseUrl);
    }

    @AfterAll
    static void stopOllama() {
        OLLAMA.close();
    }

    @LocalServerPort
    int port;

    @Autowired
    LlmClient llm;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    LogWindow logWindow;

    @Autowired
    EmbeddedKafkaBroker broker;

    @AfterEach
    void resetOllama() {
        OLLAMA.reset();
    }

    // ------------------------------------------------------------------ the Spring AI adapter

    @Test
    void theAdapterSendsBothMessagesExactlyAsWrittenWithTheBudgetedOptions() {
        String schema = "{\"type\":\"object\",\"properties\":{\"severity\":{\"type\":\"string\"}}}";
        ChatResponse response = llm.chat(new ChatRequest("SYSTEM: the versioned instructions", "ALERT\nservice: x",
                0.0, 512, "incident-summary@v2#test", schema));

        JsonNode sent = OLLAMA.lastRequest();
        JsonNode messages = sent.path("messages");
        assertEquals(2, messages.size());
        assertEquals("system", messages.get(0).path("role").asText());
        assertEquals("SYSTEM: the versioned instructions", messages.get(0).path("content").asText());
        assertEquals("user", messages.get(1).path("role").asText());
        // Article 6's rule: nothing appended to the data. No format instructions, no schema in the text.
        assertEquals("ALERT\nservice: x", messages.get(1).path("content").asText());
        assertEquals("llama3.2", sent.path("model").asText());
        assertEquals(8192, sent.path("options").path("num_ctx").asInt(), "num_ctx comes from the context budget");
        assertEquals(512, sent.path("options").path("num_predict").asInt());
        assertEquals(0.0, sent.path("options").path("temperature").asDouble());
        assertEquals("object", sent.path("format").path("type").asText(), "the schema goes to Ollama's format field");

        assertEquals(1174, response.inputTokens());
        assertEquals(206, response.outputTokens());
        assertEquals("stop", response.stopReason());
        assertFalse(response.truncated());
    }

    @Test
    void aReplyCutOffByTheTokenLimitIsReportedAsTruncated() {
        OLLAMA.doneReason("length");
        ChatResponse response = llm.chat(new ChatRequest(null, "ALERT\nservice: x", 0.0, 64));
        assertEquals("length", response.stopReason());
        assertTrue(response.truncated(), "Article 7's summarizer relies on this to reject a cut-off reply");
    }

    @Test
    void anOverloadedModelIsRetriedOnceThenReportedQuickly() {
        OLLAMA.status(503);
        long start = System.nanoTime();
        LlmException e = assertThrows(LlmException.class, () -> llm.chat(ChatRequest.of(null, "ALERT\nservice: retry-check")));
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertEquals(2, OLLAMA.callsContaining("retry-check"), "max-attempts=1 is one call and one retry");
        assertTrue(took.compareTo(Duration.ofSeconds(5)) < 0, "took " + took);
        assertTrue(e.isRetryable());
    }

    // ------------------------------------------------------------------ alerts in, events out

    @Test
    void repeatedAlertsBecomeOneIncidentAndOneModelCall() throws Exception {
        for (int i = 0; i < 30; i++) {
            String level = i % 10 == 9 ? "ERROR" : "INFO ";
            kafka.send("incident.logs", "billing-service", "2026-11-03T02:12:%02d.000Z %s [billing-service-6d4f] "
                    .formatted(i, level) + (level.equals("ERROR")
                    ? "c.a.b.InvoiceJob - invoice run failed: timeout waiting for ledger-db after 5000 ms"
                    : "c.a.b.InvoiceJob - invoice batch " + i + " written"));
        }
        await(() -> logWindow.size("billing-service") == 30, Duration.ofSeconds(20));

        try (SseClient sse = connect()) {
            for (int i = 0; i < 10; i++) {
                kafka.send("incident.alerts", "billing-service", alert("billing-service", "invoice job error rate above 5%"));
            }
            kafka.send("incident.alerts", "ledger-service", alert("ledger-service", "ledger-db connections above 90%"));

            List<SseClient.Event> done = sse.await(e -> e.name().equals("summary.accepted")
                    && e.data().path("service").asText().matches("billing-service|ledger-service"), 2, Duration.ofSeconds(30));

            assertEquals(1, sse.await(e -> e.name().equals("incident.opened")
                    && e.data().path("service").asText().equals("billing-service"), 1, Duration.ofSeconds(1)).size());
            assertEquals(9, sse.named("incident.updated").stream()
                    .filter(e -> e.data().path("service").asText().equals("billing-service")).count());
            assertEquals(1, OLLAMA.callsContaining("service: billing-service"), "ten alerts, one incident, one model call");
            assertEquals(1, OLLAMA.callsContaining("service: ledger-service"));

            JsonNode billing = done.stream().filter(e -> e.data().path("service").asText().equals("billing-service"))
                    .findFirst().orElseThrow().data();
            assertEquals(10, billing.path("alertCount").asInt());
            assertEquals(30, billing.path("logLines").asInt());
            assertEquals("billing-service", billing.path("summary").path("suspectedComponent").asText());
            assertTrue(billing.path("summary").path("evidence").get(0).asText().contains("timeout waiting for ledger-db"));
            assertEquals("medium", billing.path("summary").path("confidence").asText());
        }
    }

    @Test
    void anAlertThatCanNeverBeParsedGoesToTheDeadLetterTopicAndTheNextOneStillArrives() throws Exception {
        try (SseClient sse = connect();
             Consumer<String, String> dlt = new DefaultKafkaConsumerFactory<>(
                     KafkaTestUtils.consumerProps(broker, "dlt-check", true),
                     new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            broker.consumeFromAnEmbeddedTopic(dlt, "incident.alerts-dlt");

            kafka.send("incident.alerts", "search-service", "{\"service\":\"search-service\",\"title\":\"oops\"");
            kafka.send("incident.alerts", "search-service", alert("search-service", "query latency above 1s"));

            sse.await(e -> e.name().equals("incident.opened") && e.data().path("service").asText().equals("search-service"),
                    1, Duration.ofSeconds(20));
            ConsumerRecord<String, String> dead = KafkaTestUtils.getSingleRecord(dlt, "incident.alerts-dlt", Duration.ofSeconds(20));
            assertEquals("{\"service\":\"search-service\",\"title\":\"oops\"", dead.value());
            String reason = new String(dead.headers().lastHeader("kafka_dlt-exception-message").value(), StandardCharsets.UTF_8);
            assertTrue(reason.contains("alert message is not JSON"), reason);
        }
    }

    @Test
    void aSlowModelDoesNotSlowDownConsumingAlerts() throws Exception {
        OLLAMA.latency(Duration.ofSeconds(4));
        try (SseClient sse = connect()) {
            Instant sent = Instant.now();
            for (int i = 0; i < 20; i++) {
                kafka.send("incident.alerts", "orders-service", alert("orders-service", "order placement errors above 2%"));
            }
            List<SseClient.Event> updates = sse.await(e -> e.name().equals("incident.updated")
                    && e.data().path("service").asText().equals("orders-service"), 19, Duration.ofSeconds(10));
            JsonNode last = updates.getLast().data();
            Duration consumed = Duration.between(sent, updates.getLast().receivedAt());

            assertEquals(20, last.path("alertCount").asInt());
            assertTrue(last.path("summary").isNull() || last.path("summary").isMissingNode(),
                    "all 20 alerts were consumed before the 4-second model call could have finished");
            assertTrue(consumed.compareTo(Duration.ofSeconds(4)) < 0, "consumed in " + consumed);

            JsonNode accepted = sse.await(e -> e.name().equals("summary.accepted")
                    && e.data().path("service").asText().equals("orders-service"), 1, Duration.ofSeconds(20)).getFirst().data();
            assertNotNull(accepted.path("finishedMillis").asText());
        }
    }

    // ------------------------------------------------------------------ helpers

    private SseClient connect() throws InterruptedException {
        SseClient sse = new SseClient("http://localhost:" + port + "/incidents/stream");
        sse.await(e -> e.name().equals("snapshot"), 1, Duration.ofSeconds(10));
        return sse;
    }

    static String alert(String service, String title) {
        return "{\"service\":\"%s\",\"title\":\"%s\",\"description\":\"from a test\",\"fired_at\":\"%s\"}"
                .formatted(service, title, Instant.now());
    }

    private static void await(java.util.function.BooleanSupplier condition, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met within " + timeout);
            }
            Thread.sleep(50);
        }
    }
}
