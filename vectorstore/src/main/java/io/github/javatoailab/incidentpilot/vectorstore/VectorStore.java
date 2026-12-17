package io.github.javatoailab.incidentpilot.vectorstore;

import java.util.List;

/**
 * Somewhere to keep embeddings and ask for the nearest ones. Three implementations, so the same
 * vectors and the same queries can be compared: {@link ExactStore} (the full scan from Article 11),
 * {@link PgVectorStore} (PostgreSQL with pgvector) and {@link LuceneHnswStore} (an in-process index).
 *
 * <p>Every implementation expects normalized vectors and returns cosine similarity, so their answers
 * can be checked against each other row for row.
 */
public interface VectorStore extends AutoCloseable {

    /** What this store is and how it is configured, for reports. */
    String name();

    /** Adds rows. Call {@link #finishLoading()} after the last batch. */
    void add(List<StoredVector> rows);

    /**
     * Called once all rows are added: the point at which a store builds its index. Building after the
     * load is how you would bulk-load a database table too; it is much faster than maintaining an index
     * row by row.
     */
    default void finishLoading() {
    }

    /**
     * The {@code k} rows most similar to {@code query}, most similar first.
     *
     * @param service only rows for this service, or {@code null} for all rows. A store may return
     *                fewer than {@code k} rows even when more match; finding out which ones do is part
     *                of the point of this module.
     */
    List<Neighbor> nearest(float[] query, int k, String service);

    @Override
    default void close() {
    }
}
