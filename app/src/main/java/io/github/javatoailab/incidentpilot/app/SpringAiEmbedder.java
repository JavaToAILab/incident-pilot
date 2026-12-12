package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.runbooks.Embedder;
import io.github.javatoailab.incidentpilot.runbooks.EmbeddingSpace;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.ollama.api.OllamaEmbeddingOptions;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * IncidentPilot's {@link Embedder}, carried by Spring AI (ADR 0001). Like {@code SpringAiLlmClient}, it
 * moves text and vectors and decides nothing: the prefixes and the model are configuration, and both
 * are part of the {@link EmbeddingSpace} that a saved index is checked against.
 *
 * <p>The model name is sent on every request. Lesson from Article 9: options built per call replace the
 * configured ones, and an unset model falls back to Spring AI's own default.
 */
public final class SpringAiEmbedder implements Embedder {

    private static final System.Logger LOG = System.getLogger(SpringAiEmbedder.class.getName());

    private final EmbeddingModel embeddingModel;
    private final String model;
    private final String documentPrefix;
    private final String queryPrefix;
    private final int batchSize;
    private volatile EmbeddingSpace space;

    public SpringAiEmbedder(EmbeddingModel embeddingModel, String model, String documentPrefix, String queryPrefix,
                            int batchSize) {
        this.embeddingModel = Objects.requireNonNull(embeddingModel);
        this.model = Objects.requireNonNull(model);
        this.documentPrefix = documentPrefix == null ? "" : documentPrefix;
        this.queryPrefix = queryPrefix == null ? "" : queryPrefix;
        this.batchSize = Math.max(1, batchSize);
    }

    /** Asks the model for one vector the first time, to learn its dimensions. */
    @Override
    public EmbeddingSpace space() {
        EmbeddingSpace s = space;
        if (s == null) {
            synchronized (this) {
                if (space == null) {
                    int dimensions = call(List.of("dimension probe")).getFirst().length;
                    space = new EmbeddingSpace(model, dimensions, documentPrefix, queryPrefix);
                }
                s = space;
            }
        }
        return s;
    }

    @Override
    public List<float[]> embedDocuments(List<String> texts) {
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (int from = 0; from < texts.size(); from += batchSize) {
            List<String> batch = texts.subList(from, Math.min(texts.size(), from + batchSize)).stream()
                    .map(t -> documentPrefix + t).toList();
            vectors.addAll(call(batch));
        }
        return vectors;
    }

    @Override
    public float[] embedQuery(String text) {
        return call(List.of(queryPrefix + text)).getFirst();
    }

    private List<float[]> call(List<String> texts) {
        long start = System.nanoTime();
        var response = embeddingModel.call(new EmbeddingRequest(texts,
                OllamaEmbeddingOptions.builder().model(model).build()));
        List<float[]> vectors = response.getResults().stream().map(Embedding::getOutput).toList();
        LOG.log(System.Logger.Level.DEBUG, "embed model={0} texts={1} latency_ms={2}", model, texts.size(),
                (System.nanoTime() - start) / 1_000_000);
        return vectors;
    }
}
