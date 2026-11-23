package io.github.javatoailab.spikes.langchain4j;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.UserMessage;
import io.github.javatoailab.incidentpilot.context.Alert;
import io.github.javatoailab.incidentpilot.context.ContextBudget;
import io.github.javatoailab.incidentpilot.context.JTokkitTokenCounter;
import io.github.javatoailab.incidentpilot.llm.ChatRequest;
import io.github.javatoailab.incidentpilot.prompt.IncidentSummaryPrompt;
import io.github.javatoailab.incidentpilot.prompt.PromptRegistry;
import io.github.javatoailab.incidentpilot.structured.Confidence;
import io.github.javatoailab.incidentpilot.structured.Severity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Characterization tests: they pin down what LangChain4j 1.24.0 actually does with IncidentPilot's
 * request, as observed on the wire. If an upgrade changes any of it, a test here fails and says so.
 */
class LangChain4jSummarizerTest {

    static ChatRequest request() throws IOException {
        List<String> logs;
        try (InputStream in = LangChain4jSummarizerTest.class.getClassLoader()
                .getResourceAsStream("samples/payment-service-incident.log")) {
            logs = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
        Alert alert = new Alert("payment-service", "p99 latency above 2s for 5 minutes",
                "POST /v2/payments p99 latency 2.8s, error rate 4.1%", Instant.parse("2026-11-03T02:13:00Z"));
        return new IncidentSummaryPrompt(PromptRegistry.load(), "incident-summary", new JTokkitTokenCounter(),
                ContextBudget.defaults()).request(alert, logs);
    }

    /** A reply that follows prompt v2 exactly: snake_case names, lower-case confidence. */
    static final String PROMPT_V2_REPLY = """
            {"severity":"SEV2","suspected_component":"payment-service database connection pool",
             "summary":"Payments fail because the HikariCP pool is exhausted.",
             "evidence":["HikariPool-1 - Connection is not available, request timed out after 3000ms"],
             "confidence":"medium","unknowns":["Was there a deploy?"]}""";

    /** The same record with its JSON name declared on the component, the usual fix for naming mismatches. */
    record Annotated(Severity severity, @JsonProperty("suspected_component") String suspectedComponent, String summary,
                     List<String> evidence, Confidence confidence, List<String> unknowns) {
    }

    interface AnnotatedService {
        Annotated summarize(@UserMessage String alertAndLogs);
    }

    private final ObjectMapper json = new ObjectMapper();
    private ChatRequest request;

    @BeforeEach
    void setUp() throws IOException {
        request = request();
    }

    private Annotated callAnnotated(LangChain4jSummarizer summarizer) {
        return AiServices.builder(AnnotatedService.class)
                .chatModel(summarizer.model())
                .systemMessageProvider(memoryId -> request.systemPrompt())
                .build()
                .summarize(request.userMessage());
    }

    @Test
    void sendsOurOptionsAndTheSystemPromptUnchanged() throws Exception {
        try (FakeOllama ollama = new FakeOllama(PROMPT_V2_REPLY)) {
            callAnnotated(new LangChain4jSummarizer(ollama.baseUrl(), "llama3.2", 8192, true));
            JsonNode sent = json.readTree(ollama.last());

            assertEquals(0.0, sent.at("/options/temperature").asDouble());
            assertEquals(8192, sent.at("/options/num_ctx").asInt());
            assertEquals(1024, sent.at("/options/num_predict").asInt());
            assertEquals(request.systemPrompt(), sent.at("/messages/0/content").asText());
            assertEquals(request.userMessage(), sent.at("/messages/1/content").asText());
        }
    }

    @Test
    void unlessToldTheModelTakesASchemaItWritesFormatInstructionsIntoTheUserMessage() throws Exception {
        try (FakeOllama ollama = new FakeOllama(PROMPT_V2_REPLY)) {
            callAnnotated(new LangChain4jSummarizer(ollama.baseUrl(), "llama3.2", 8192, false));
            JsonNode sent = json.readTree(ollama.last());
            String user = sent.at("/messages/1/content").asText();

            assertFalse(sent.has("format"), "Ollama supports schemas, but nothing is sent until you declare it");
            assertTrue(user.startsWith(request.userMessage()));
            assertTrue(user.contains("You must answer strictly in the following JSON format"), user);
        }
    }

    @Test
    void theSchemaIgnoresJsonPropertyAndRequiresNothing() throws Exception {
        try (FakeOllama ollama = new FakeOllama(PROMPT_V2_REPLY)) {
            callAnnotated(new LangChain4jSummarizer(ollama.baseUrl(), "llama3.2", 8192, true));
            JsonNode schema = json.readTree(ollama.last()).get("format");

            assertTrue(schema.at("/properties").has("suspectedComponent"), "Java name, despite @JsonProperty");
            assertEquals("[\"HIGH\",\"MEDIUM\",\"LOW\"]", schema.at("/properties/confidence/enum").toString());
            assertEquals(0, schema.get("required").size(), "no field is required");
            assertFalse(schema.has("additionalProperties"));
        }
    }

    @Test
    void soAReplyThatFollowsTheSchemaDoesNotBindToTheAnnotatedRecord() throws Exception {
        String followsTheSchema = PROMPT_V2_REPLY.replace("suspected_component", "suspectedComponent");
        try (FakeOllama ollama = new FakeOllama(followsTheSchema)) {
            LangChain4jSummarizer summarizer = new LangChain4jSummarizer(ollama.baseUrl(), "llama3.2", 8192, true);

            RuntimeException e = assertThrows(RuntimeException.class, () -> callAnnotated(summarizer));
            assertTrue(e.getMessage().contains("Failed to parse"), e.getMessage());
        }
    }

    @Test
    void enumsBindIgnoringCaseAndUnknownFieldsAreRejected() throws Exception {
        try (FakeOllama ollama = new FakeOllama(PROMPT_V2_REPLY.replace("\"medium\"", "\"MEDIUM\""))) {
            LangChain4jSummarizer summarizer = new LangChain4jSummarizer(ollama.baseUrl(), "llama3.2", 8192, true);
            assertEquals(Confidence.MEDIUM, callAnnotated(summarizer).confidence());

            ollama.reply(PROMPT_V2_REPLY.replace("\"summary\"", "\"extra\":1,\"summary\""));
            assertThrows(RuntimeException.class, () -> callAnnotated(summarizer));
        }
    }

    @Test
    void aParseFailureCarriesTheWholeReplyInItsMessage() throws Exception {
        try (FakeOllama ollama = new FakeOllama("{\"summary\": \"customer 4111 card declined\", \"oops\": true}")) {
            LangChain4jSummarizer summarizer = new LangChain4jSummarizer(ollama.baseUrl(), "llama3.2", 8192, true);

            RuntimeException e = assertThrows(RuntimeException.class, () -> callAnnotated(summarizer));
            // Whatever logs this exception logs the model's output, and the model's output can quote the logs.
            assertTrue(e.getMessage().contains("customer 4111 card declined"), e.getMessage());
        }
    }

    @Test
    void reportsTokenUsageFromTheProvider() throws Exception {
        try (FakeOllama ollama = new FakeOllama(PROMPT_V2_REPLY.replace("suspected_component", "suspectedComponent"))) {
            LangChain4jSummarizer.Summary<?> result = new LangChain4jSummarizer(ollama.baseUrl(), "llama3.2", 8192, true)
                    .summarize(request.systemPrompt(), request.userMessage());

            assertEquals(1174, result.inputTokens());
            assertEquals(206, result.outputTokens());
        }
    }
}
