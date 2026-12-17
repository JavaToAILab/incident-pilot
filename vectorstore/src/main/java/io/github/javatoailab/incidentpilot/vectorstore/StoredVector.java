package io.github.javatoailab.incidentpilot.vectorstore;

import java.util.List;
import java.util.Objects;

/**
 * One row of a vector store: an id, the metadata a query can filter on, and the embedding.
 *
 * <p>The metadata is the part vector-database comparisons tend to skip. An on-call engineer rarely
 * wants "the nearest runbook section in the company"; they want "the nearest one for the service that
 * is paging". How a store combines that {@code WHERE} with the nearest-neighbour search turns out to
 * matter as much as how fast it searches.
 *
 * @param id       stable id, e.g. {@code runbookId#section-slug}
 * @param services the services this row applies to (a filter matches if it contains the service)
 * @param vector   the embedding, normalized to length 1 so cosine similarity is a dot product
 */
public record StoredVector(String id, List<String> services, float[] vector) {

    public StoredVector {
        Objects.requireNonNull(id);
        services = List.copyOf(services);
        Objects.requireNonNull(vector);
    }
}
