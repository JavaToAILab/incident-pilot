package io.github.javatoailab.spikes.springai;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.javatoailab.incidentpilot.context.Alert;
import io.github.javatoailab.incidentpilot.context.ContextBudget;
import io.github.javatoailab.incidentpilot.context.JTokkitTokenCounter;
import io.github.javatoailab.incidentpilot.llm.ChatRequest;
import io.github.javatoailab.incidentpilot.prompt.IncidentSummaryPrompt;
import io.github.javatoailab.incidentpilot.prompt.PromptRegistry;
import io.github.javatoailab.incidentpilot.structured.Confidence;
import io.github.javatoailab.incidentpilot.structured.IncidentSummary;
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
 * Characterization tests: they pin down what Spring AI 2.1.0 actually does with IncidentPilot's
 * request, as observed on the wire. If an upgrade changes any of it, a test here fails and says so.
 */
class SpringAiSummarizerTest {

    static ChatRequest request() throws IOException {
        List<String> logs;
        try (InputStream in = SpringAiSummarizerTest.class.getClassLoader()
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

    private final ObjectMapper json = new ObjectMapper();
    private ChatRequest request;

    @BeforeEach
    void setUp() throws IOException {
        request = request();
    }

    @Test
    void sendsOurOptionsAndLeavesBothMessagesAloneWhenTheSchemaGoesToTheProvider() throws Exception {
        try (FakeOllama ollama = new FakeOllama(PROMPT_V2_REPLY)) {
            new SpringAiSummarizer(ollama.baseUrl(), "llama3.2", 8192)
                    .summarize(request.systemPrompt(), request.userMessage(), Annotated.class, true);
            JsonNode sent = json.readTree(ollama.last());

            assertEquals(0.0, sent.at("/options/temperature").asDouble());
            assertEquals(8192, sent.at("/options/num_ctx").asInt());
            assertEquals(1024, sent.at("/options/num_predict").asInt());
            assertEquals(request.systemPrompt(), sent.at("/messages/0/content").asText());
            assertEquals(request.userMessage(), sent.at("/messages/1/content").asText());
            assertTrue(sent.has("format"));
        }
    }

    @Test
    void byDefaultItWritesFormatInstructionsIntoTheUserMessage() throws Exception {
        try (FakeOllama ollama = new FakeOllama(PROMPT_V2_REPLY)) {
            new SpringAiSummarizer(ollama.baseUrl(), "llama3.2", 8192)
                    .summarize(request.systemPrompt(), request.userMessage(), Annotated.class, false);
            String user = json.readTree(ollama.last()).at("/messages/1/content").asText();

            // Article 6 keeps instructions out of the data. The default path appends them to it.
            assertTrue(user.startsWith(request.userMessage()));
            assertTrue(user.contains("Your response should be in JSON format."), user);
        }
    }

    @Test
    void theGeneratedSchemaUsesJavaNamesSoAReplyThatFollowsThePromptDoesNotBind() throws Exception {
        try (FakeOllama ollama = new FakeOllama(PROMPT_V2_REPLY)) {
            SpringAiSummarizer summarizer = new SpringAiSummarizer(ollama.baseUrl(), "llama3.2", 8192);

            RuntimeException e = assertThrows(RuntimeException.class,
                    () -> summarizer.summarize(request.systemPrompt(), request.userMessage()));
            JsonNode schema = json.readTree(ollama.last()).get("format");

            assertTrue(schema.at("/properties").has("suspectedComponent"), "schema field named from the record");
            assertFalse(schema.at("/properties").has("suspected_component"), "not the prompt's name");
            assertTrue(e.getMessage().contains("suspected_component must not be blank"), e.getMessage());
        }
    }

    @Test
    void withAnAnnotatedRecordTheSchemaAndTheParserDisagreeAboutEnumValues() throws Exception {
        String followsTheSchema = PROMPT_V2_REPLY.replace("\"medium\"", "\"MEDIUM\"");
        try (FakeOllama ollama = new FakeOllama(followsTheSchema)) {
            SpringAiSummarizer summarizer = new SpringAiSummarizer(ollama.baseUrl(), "llama3.2", 8192);

            RuntimeException e = assertThrows(RuntimeException.class,
                    () -> summarizer.summarize(request.systemPrompt(), request.userMessage(), Annotated.class, true));
            JsonNode schema = json.readTree(ollama.last()).get("format");

            // The component's @JsonProperty is honoured in the schema...
            assertTrue(schema.at("/properties").has("suspected_component"));
            // ...the enum constants' @JsonProperty is not, so the schema demands "MEDIUM"...
            assertEquals("[\"HIGH\",\"MEDIUM\",\"LOW\"]", schema.at("/properties/confidence/enum").toString());
            // ...and the parser, which does honour it, rejects "MEDIUM".
            assertTrue(e.getMessage().contains("not one of the values accepted"), e.getMessage());
            // The renamed field also drops out of "required".
            assertFalse(schema.get("required").toString().contains("suspected_component"), schema.get("required").toString());
        }
    }

    @Test
    void reportsTokenUsageFromTheProvider() throws Exception {
        try (FakeOllama ollama = new FakeOllama(PROMPT_V2_REPLY)) {
            SpringAiSummarizer.Result<Annotated> result = new SpringAiSummarizer(ollama.baseUrl(), "llama3.2", 8192)
                    .summarize(request.systemPrompt(), request.userMessage(), Annotated.class, true);

            assertEquals(1174, result.inputTokens());
            assertEquals(206, result.outputTokens());
            assertEquals(Confidence.MEDIUM, result.summary().confidence());
        }
    }

    @Test
    void withOurSchemaAndOurParserTheSameReplyBinds() throws Exception {
        try (FakeOllama ollama = new FakeOllama(PROMPT_V2_REPLY)) {
            SpringAiSummarizer.Result<io.github.javatoailab.incidentpilot.structured.ParseResult<IncidentSummary>> result =
                    new SpringAiSummarizer(ollama.baseUrl(), "llama3.2", 8192)
                            .summarizeWithOurContract(request.systemPrompt(), request.userMessage());
            JsonNode sent = json.readTree(ollama.last());

            assertEquals(new io.github.javatoailab.incidentpilot.structured.JsonContract<>(IncidentSummary.class).schema(),
                    sent.get("format").toString(), "Article 7's schema, exactly");
            assertEquals(request.userMessage(), sent.at("/messages/1/content").asText());
            assertEquals(8192, sent.at("/options/num_ctx").asInt(), "per-call options merge with the defaults");
            assertInstanceOf(io.github.javatoailab.incidentpilot.structured.ParseResult.Valid.class, result.summary());
        }
    }
}
