package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.llm.ChatRequest;
import io.github.javatoailab.incidentpilot.llm.ChatResponse;
import io.github.javatoailab.incidentpilot.llm.LlmClient;
import io.github.javatoailab.incidentpilot.llm.LlmException;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.web.client.ResourceAccessException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * The adapter from ADR 0001: IncidentPilot's {@link LlmClient} interface, carried by Spring AI.
 *
 * <p>This is the only class in IncidentPilot that imports Spring AI. Everything it is given is already
 * decided: the system prompt comes from a versioned prompt file, the user message from the context
 * builder, the schema from {@code JsonContract}. It adds nothing to either message and parses nothing;
 * it moves the request and maps the reply, tokens and stop reason back into IncidentPilot's types.
 * Retries and HTTP timeouts are Spring AI and Spring Boot configuration ({@code spring.ai.retry.*},
 * {@code spring.http.clients.*}).
 */
public final class SpringAiLlmClient implements LlmClient {

    private static final System.Logger LOG = System.getLogger(SpringAiLlmClient.class.getName());

    private final ChatModel chatModel;
    private final int contextWindow;

    /**
     * @param contextWindow sent as Ollama's {@code num_ctx} on every call; the same number the context
     *                      budget was planned against (Article 5)
     */
    public SpringAiLlmClient(ChatModel chatModel, int contextWindow) {
        this.chatModel = Objects.requireNonNull(chatModel);
        if (contextWindow <= 0) {
            throw new IllegalArgumentException("contextWindow must be positive");
        }
        this.contextWindow = contextWindow;
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        List<Message> messages = new ArrayList<>(2);
        if (request.systemPrompt() != null && !request.systemPrompt().isBlank()) {
            messages.add(new SystemMessage(request.systemPrompt()));
        }
        messages.add(new UserMessage(request.userMessage()));

        // The model name must be copied from the configured defaults: OllamaChatOptions fills a missing
        // model with Spring AI's own default ("mistral"), and per-call options win over configuration.
        var options = OllamaChatOptions.builder()
                .model(chatModel.getDefaultOptions().getModel())
                .temperature(request.temperature())
                .numPredict(request.maxTokens())
                .numCtx(contextWindow);
        if (request.outputSchema() != null) {
            options.outputSchema(request.outputSchema());
        }

        long start = System.nanoTime();
        org.springframework.ai.chat.model.ChatResponse response;
        try {
            response = chatModel.call(new Prompt(messages, options.build()));
        } catch (RuntimeException e) {
            throw translate(e, request);
        }
        Duration latency = Duration.ofNanos(System.nanoTime() - start);

        Generation generation = response.getResult();
        if (generation == null || generation.getOutput() == null) {
            throw new LlmException("the model returned no reply", false, 0);
        }
        String text = generation.getOutput().getText();
        String finish = generation.getMetadata() == null ? null : generation.getMetadata().getFinishReason();
        String stopReason = finish == null ? "unknown" : finish.toLowerCase(Locale.ROOT);
        Usage usage = response.getMetadata().getUsage();
        int in = usage == null || usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        int out = usage == null || usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();

        // Metadata only. The reply can quote customer data from the logs, so it is never logged here.
        LOG.log(System.Logger.Level.INFO, "llm.call model={0} prompt={1} in={2} out={3} stop={4} latency_ms={5}",
                response.getMetadata().getModel(), request.promptRef(), in, out, stopReason, latency.toMillis());
        // Spring AI's retry hides how many attempts it took, so this adapter reports the one that succeeded.
        return new ChatResponse(text == null ? "" : text, response.getMetadata().getModel(), in, out, stopReason,
                latency, 1);
    }

    /** Spring AI's exceptions become Article 3's typed error, so callers handle one kind of failure. */
    private static LlmException translate(RuntimeException e, ChatRequest request) {
        LOG.log(System.Logger.Level.WARNING, "llm.call failed prompt={0} error={1}",
                request.promptRef(), e.getClass().getSimpleName());
        if (e instanceof LlmException llm) {
            return llm;
        }
        boolean retryable = e instanceof TransientAiException || e instanceof ResourceAccessException;
        if (e instanceof NonTransientAiException) {
            retryable = false;
        }
        return new LlmException("model call failed: " + e.getClass().getSimpleName(), retryable, 0, e);
    }
}
