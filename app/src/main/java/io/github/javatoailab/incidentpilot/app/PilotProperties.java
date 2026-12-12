package io.github.javatoailab.incidentpilot.app;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Everything about the pipeline that an operator might tune, in one place ({@code incident-pilot.*}).
 * Model transport settings (base URL, model name, retries, timeouts) belong to Spring AI and Spring
 * Boot and live under their own prefixes.
 */
@ConfigurationProperties("incident-pilot")
public record PilotProperties(
        @DefaultValue Topics topics,
        @DefaultValue Logs logs,
        @DefaultValue Coalesce coalesce,
        @DefaultValue Summaries summaries,
        @DefaultValue Model model,
        @DefaultValue Runbooks runbooks) {

    /** Kafka topics. Both are keyed by service name, so one service's messages stay in order. */
    public record Topics(
            @DefaultValue("incident.alerts") String alerts,
            @DefaultValue("incident.logs") String logs,
            @DefaultValue("3") int partitions) {
    }

    /**
     * How much recent log history to keep per service, so it is there when an alert arrives.
     *
     * @param maxLinesPerService hard cap on memory per service
     * @param maxAge             lines older than this are dropped, whatever the count
     */
    public record Logs(
            @DefaultValue("2000") int maxLinesPerService,
            @DefaultValue("15m") Duration maxAge) {
    }

    /**
     * Folding repeated alerts into one incident.
     *
     * @param enabled false gives every alert its own incident and its own model call (for comparison)
     * @param window  a repeat of the same alert within this time joins the open incident
     * @param settle  how long a new incident waits before it is summarized, so late log lines and
     *                repeats of the alert can arrive first
     */
    public record Coalesce(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("10m") Duration window,
            @DefaultValue("3s") Duration settle) {
    }

    /**
     * The model-call bulkhead.
     *
     * @param maxConcurrent model calls in flight at once
     * @param queueCapacity incidents allowed to wait for a free slot; beyond that, summaries are skipped
     * @param prompt        prompt selector, {@code incident-summary} for the latest or {@code incident-summary@1} to pin
     * @param sendSchema    send the record's JSON Schema to the model server (Article 7)
     */
    public record Summaries(
            @DefaultValue("2") int maxConcurrent,
            @DefaultValue("20") int queueCapacity,
            @DefaultValue("incident-summary") String prompt,
            @DefaultValue("true") boolean sendSchema) {
    }

    /**
     * The context budget from Article 5. The context window is also sent to Ollama as {@code num_ctx},
     * so the budget and the model can't disagree.
     */
    public record Model(
            @DefaultValue("8192") int contextWindow,
            @DefaultValue("1024") int reservedForOutput) {
    }

    /**
     * The runbook index (Article 11). The embedding model itself is Spring AI configuration
     * ({@code spring.ai.ollama.embedding.model}); the prefixes are part of how that model is used.
     *
     * @param indexFile      where the built index is saved and reused from, if its manifest still matches
     * @param documentPrefix put in front of every chunk; nomic-embed-text expects {@code search_document: }
     * @param queryPrefix    put in front of every query; nomic-embed-text expects {@code search_query: }
     */
    public record Runbooks(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("HYBRID") RunbookSearch.Mode mode,
            @DefaultValue("${java.io.tmpdir}/incident-pilot/runbooks.index") String indexFile,
            @DefaultValue("search_document: ") String documentPrefix,
            @DefaultValue("search_query: ") String queryPrefix,
            @DefaultValue("16") int batchSize) {
    }
}
