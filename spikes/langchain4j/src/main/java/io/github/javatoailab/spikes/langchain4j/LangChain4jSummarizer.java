package io.github.javatoailab.spikes.langchain4j;

import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import io.github.javatoailab.incidentpilot.structured.IncidentSummary;

import java.time.Duration;

/**
 * The incident-summary call written with LangChain4j's AI Services: an interface, and the framework
 * generates the implementation.
 */
public final class LangChain4jSummarizer {

    /** What one call produced: the bound record and the token counts the framework reports. */
    public record Summary<T>(T summary, Integer inputTokens, Integer outputTokens) {
    }

    /** The whole "client": LangChain4j implements this interface at run time. */
    interface IncidentSummaryService {
        Result<IncidentSummary> summarize(@UserMessage String alertAndLogs);
    }

    private final OllamaChatModel model;
    private final IncidentSummaryService service;
    private volatile String systemPrompt;

    /**
     * @param sendSchema whether to tell LangChain4j the model accepts a JSON Schema. Without it,
     *                   LangChain4j asks for JSON by adding instructions to the user message.
     */
    public LangChain4jSummarizer(String baseUrl, String model, int contextWindow, boolean sendSchema) {
        OllamaChatModel.OllamaChatModelBuilder builder = OllamaChatModel.builder()
                .baseUrl(baseUrl)
                .modelName(model)
                .temperature(0.0)
                .numCtx(contextWindow)
                .numPredict(1024)
                .timeout(Duration.ofSeconds(120))
                .maxRetries(2);
        if (sendSchema) {
            builder.supportedCapabilities(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
        }
        this.model = builder.build();
        this.service = AiServices.builder(IncidentSummaryService.class)
                .chatModel(this.model)
                .systemMessageProvider(memoryId -> systemPrompt)
                .build();
    }

    /**
     * @param systemPrompt the rendered, versioned system prompt from Article 6
     * @param userMessage  the alert and logs from Article 5's context builder
     */
    public Summary<IncidentSummary> summarize(String systemPrompt, String userMessage) {
        this.systemPrompt = systemPrompt;
        Result<IncidentSummary> result = service.summarize(userMessage);
        TokenUsage usage = result.tokenUsage();
        return new Summary<>(result.content(), usage.inputTokenCount(), usage.outputTokenCount());
    }

    /** The configured model, for building an AI Service around another return type. */
    OllamaChatModel model() {
        return model;
    }
}
