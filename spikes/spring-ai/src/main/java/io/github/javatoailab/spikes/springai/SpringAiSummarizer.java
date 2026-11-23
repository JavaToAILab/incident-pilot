package io.github.javatoailab.spikes.springai;

import io.github.javatoailab.incidentpilot.structured.IncidentSummary;
import io.github.javatoailab.incidentpilot.structured.JsonContract;
import io.github.javatoailab.incidentpilot.structured.ParseResult;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;

/**
 * The incident-summary call written with Spring AI, without Spring Boot, so it compares like for like
 * with the LangChain4j spike. In an application, the model and options would come from a Boot
 * starter and application properties instead of this constructor.
 */
public final class SpringAiSummarizer {

    /** What one call produced: the bound record and the token counts the framework reports. */
    public record Result<T>(T summary, Integer inputTokens, Integer outputTokens) {
    }

    private final ChatClient chat;
    private final JsonContract<IncidentSummary> contract = new JsonContract<>(IncidentSummary.class);

    public SpringAiSummarizer(String baseUrl, String model, int contextWindow) {
        OllamaApi api = OllamaApi.builder().baseUrl(baseUrl).build();
        OllamaChatModel chatModel = OllamaChatModel.builder()
                .ollamaApi(api)
                .options(OllamaChatOptions.builder()
                        .model(model)
                        .temperature(0.0)
                        .numCtx(contextWindow)
                        .numPredict(1024)
                        .build())
                .build();
        this.chat = ChatClient.create(chatModel);
    }

    /**
     * @param systemPrompt the rendered, versioned system prompt from Article 6
     * @param userMessage  the alert and logs from Article 5's context builder
     */
    public Result<IncidentSummary> summarize(String systemPrompt, String userMessage) {
        return summarize(systemPrompt, userMessage, IncidentSummary.class, true);
    }

    /**
     * @param providerSchema true to send the schema to the model server (Ollama's format field);
     *                       false for Spring AI's default, which describes the format in the prompt
     */
    public <T> Result<T> summarize(String systemPrompt, String userMessage, Class<T> type, boolean providerSchema) {
        ResponseEntity<ChatResponse, T> response = chat.prompt()
                .system(systemPrompt)
                .user(userMessage)
                .call()
                .responseEntity(type, spec -> {
                    if (providerSchema) {
                        spec.useProviderStructuredOutput();
                    }
                });
        Usage usage = response.response().getMetadata().getUsage();
        return new Result<>(response.entity(), usage.getPromptTokens(), usage.getCompletionTokens());
    }

    /**
     * The way IncidentPilot will use it: Spring AI carries the request, IncidentPilot owns the contract.
     * The schema comes from Article 7's {@link JsonContract}, the reply comes back as text, and the
     * same strict parser decides whether it is valid.
     */
    public Result<ParseResult<IncidentSummary>> summarizeWithOurContract(String systemPrompt, String userMessage) {
        ChatResponse response = chat.prompt()
                .system(systemPrompt)
                .user(userMessage)
                .options(OllamaChatOptions.builder().outputSchema(contract.schema()))
                .call()
                .chatResponse();
        Usage usage = response.getMetadata().getUsage();
        String text = response.getResult().getOutput().getText();
        return new Result<>(contract.parse(text), usage.getPromptTokens(), usage.getCompletionTokens());
    }
}
