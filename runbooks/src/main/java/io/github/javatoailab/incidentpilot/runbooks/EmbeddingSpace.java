package io.github.javatoailab.incidentpilot.runbooks;

import java.util.Objects;

/**
 * Everything that decides what an embedding vector means. Two vectors can only be compared if they come
 * from the same space, the way two strings can only be compared under the same collation.
 *
 * <p>The model name alone is not enough. Some models are trained to see a different prefix on queries
 * and on documents ({@code search_query: } and {@code search_document: } for nomic-embed-text). Change
 * the prefixes and the numbers still come out, with the same dimensions, but they mean something else.
 *
 * @param model          the embedding model, as the server names it, e.g. {@code nomic-embed-text}
 * @param dimensions     length of every vector
 * @param documentPrefix added in front of every chunk before embedding (may be empty)
 * @param queryPrefix    added in front of every query before embedding (may be empty)
 */
public record EmbeddingSpace(String model, int dimensions, String documentPrefix, String queryPrefix) {

    public EmbeddingSpace {
        Objects.requireNonNull(model);
        if (dimensions <= 0) {
            throw new IllegalArgumentException("dimensions must be positive");
        }
        documentPrefix = documentPrefix == null ? "" : documentPrefix;
        queryPrefix = queryPrefix == null ? "" : queryPrefix;
    }

    public String describe() {
        return model + " (" + dimensions + " dimensions"
                + (documentPrefix.isEmpty() && queryPrefix.isEmpty() ? "" : ", prefixes '" + documentPrefix.strip()
                + "' / '" + queryPrefix.strip() + "'") + ")";
    }
}
