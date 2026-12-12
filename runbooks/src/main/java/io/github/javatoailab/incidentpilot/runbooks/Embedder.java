package io.github.javatoailab.incidentpilot.runbooks;

import java.util.List;

/**
 * Turns text into vectors. IncidentPilot's own interface, like {@code LlmClient} for chat: the Spring AI
 * adapter lives in the application, and tests use a fake.
 */
public interface Embedder {

    /** The space this embedder's vectors live in. Fixed for the embedder's lifetime. */
    EmbeddingSpace space();

    /** Embeds chunks for indexing. Implementations add {@link EmbeddingSpace#documentPrefix()}. */
    List<float[]> embedDocuments(List<String> texts);

    /** Embeds one search query. Implementations add {@link EmbeddingSpace#queryPrefix()}. */
    float[] embedQuery(String text);
}
