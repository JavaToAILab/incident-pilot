package io.github.javatoailab.incidentpilot.runbooks;

import java.util.List;

/**
 * A deterministic stand-in for an embedding model: each word adds 1 to a dimension picked by its hash.
 * Similar wording gives similar vectors, which is enough to test the plumbing. It knows nothing about
 * meaning, so it is useless for measuring retrieval quality.
 */
final class HashingEmbedder implements Embedder {

    private final EmbeddingSpace space;

    HashingEmbedder(String model, int dimensions) {
        this(new EmbeddingSpace(model, dimensions, "", ""));
    }

    HashingEmbedder(EmbeddingSpace space) {
        this.space = space;
    }

    @Override
    public EmbeddingSpace space() {
        return space;
    }

    @Override
    public List<float[]> embedDocuments(List<String> texts) {
        return texts.stream().map(t -> vector(space.documentPrefix() + t)).toList();
    }

    @Override
    public float[] embedQuery(String text) {
        return vector(space.queryPrefix() + text);
    }

    private float[] vector(String text) {
        float[] v = new float[space.dimensions()];
        for (String word : KeywordIndex.tokenize(text)) {
            v[Math.floorMod(word.hashCode(), v.length)] += 1;
        }
        v[0] += 0.01f; // never a zero vector
        return v;
    }
}
