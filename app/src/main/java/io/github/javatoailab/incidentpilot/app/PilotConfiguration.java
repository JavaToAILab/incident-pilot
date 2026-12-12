package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.context.ContextBudget;
import io.github.javatoailab.incidentpilot.context.JTokkitTokenCounter;
import io.github.javatoailab.incidentpilot.context.TokenCounter;
import io.github.javatoailab.incidentpilot.llm.LlmClient;
import io.github.javatoailab.incidentpilot.prompt.IncidentSummaryPrompt;
import io.github.javatoailab.incidentpilot.prompt.PromptRegistry;
import io.github.javatoailab.incidentpilot.structured.IncidentSummarizer;
import org.apache.kafka.clients.admin.NewTopic;
import io.github.javatoailab.incidentpilot.runbooks.Embedder;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import java.nio.file.Path;
import java.time.Clock;

/**
 * Wires the modules from Articles 3 to 7 into the application. They are plain Java and know nothing
 * about Spring; this is the only place they meet it.
 */
@Configuration(proxyBeanMethods = false)
public class PilotConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    // ------------------------------------------------------------------ the summary pipeline

    /** Loads the versioned prompts and fails at startup if any released prompt doesn't match the lock file. */
    @Bean
    PromptRegistry promptRegistry() {
        return PromptRegistry.load();
    }

    @Bean
    TokenCounter tokenCounter() {
        return new JTokkitTokenCounter();
    }

    @Bean
    IncidentSummaryPrompt incidentSummaryPrompt(PromptRegistry registry, TokenCounter counter, PilotProperties properties) {
        ContextBudget budget = new ContextBudget(properties.model().contextWindow(),
                properties.model().reservedForOutput(), 0.10);
        return new IncidentSummaryPrompt(registry, properties.summaries().prompt(), counter, budget);
    }

    /** Spring AI's chat model, behind IncidentPilot's own interface (ADR 0001). */
    @Bean
    LlmClient llmClient(ChatModel chatModel, PilotProperties properties) {
        return new SpringAiLlmClient(chatModel, properties.model().contextWindow());
    }

    @Bean
    IncidentSummarizer incidentSummarizer(LlmClient llm, PromptRegistry registry, IncidentSummaryPrompt prompt,
                                          PilotProperties properties) {
        return new IncidentSummarizer(llm, registry, prompt, properties.summaries().sendSchema());
    }

    // ------------------------------------------------------------------ runbooks (Article 11)

    @Bean
    Embedder runbookEmbedder(EmbeddingModel embeddingModel, PilotProperties properties,
                             @Value("${spring.ai.ollama.embedding.model}") String model) {
        PilotProperties.Runbooks r = properties.runbooks();
        return new SpringAiEmbedder(embeddingModel, model, r.documentPrefix(), r.queryPrefix(), r.batchSize());
    }

    @Bean
    RunbookSearch runbookSearch(Embedder runbookEmbedder, PilotProperties properties) {
        PilotProperties.Runbooks r = properties.runbooks();
        return new RunbookSearch(runbookEmbedder, r.indexFile().isBlank() ? null : Path.of(r.indexFile()), r.mode());
    }

    /** Builds the index after startup, on its own thread: the application serves alerts meanwhile. */
    @Bean
    ApplicationListener<ApplicationReadyEvent> buildRunbookIndex(RunbookSearch search, PilotProperties properties) {
        return event -> {
            if (properties.runbooks().enabled()) {
                Thread.ofPlatform().name("runbook-index").daemon().start(search::build);
            }
        };
    }

    // ------------------------------------------------------------------ Kafka

    @Bean
    NewTopic alertsTopic(PilotProperties properties) {
        return TopicBuilder.name(properties.topics().alerts()).partitions(properties.topics().partitions()).build();
    }

    @Bean
    NewTopic logsTopic(PilotProperties properties) {
        return TopicBuilder.name(properties.topics().logs()).partitions(properties.topics().partitions()).build();
    }

    @Bean
    NewTopic alertsDeadLetterTopic(PilotProperties properties) {
        return TopicBuilder.name(properties.topics().alerts() + "-dlt").partitions(properties.topics().partitions()).build();
    }

    @Bean
    NewTopic logsDeadLetterTopic(PilotProperties properties) {
        return TopicBuilder.name(properties.topics().logs() + "-dlt").partitions(properties.topics().partitions()).build();
    }

    /**
     * A record that can't be parsed goes to {@code <topic>-dlt} at once, with the reason in its headers.
     * Anything else gets two quick retries first. Spring Boot wires this into every listener.
     */
    @Bean
    CommonErrorHandler kafkaErrorHandler(KafkaOperations<Object, Object> kafka) {
        DefaultErrorHandler handler = new DefaultErrorHandler(new DeadLetterPublishingRecoverer(kafka),
                new FixedBackOff(500, 2));
        handler.addNotRetryableExceptions(InvalidMessageException.class);
        return handler;
    }
}
