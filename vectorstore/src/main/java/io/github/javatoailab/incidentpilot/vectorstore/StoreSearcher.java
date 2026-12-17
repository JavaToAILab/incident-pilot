package io.github.javatoailab.incidentpilot.vectorstore;

import io.github.javatoailab.incidentpilot.runbooks.Chunk;
import io.github.javatoailab.incidentpilot.runbooks.Embedder;
import io.github.javatoailab.incidentpilot.runbooks.Hit;
import io.github.javatoailab.incidentpilot.runbooks.Runbook;
import io.github.javatoailab.incidentpilot.runbooks.Searcher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Puts a {@link VectorStore} behind Article 11's {@link Searcher}, so the same retrieval evaluation can
 * grade any store: embed the query, ask the store, map row ids back to runbook chunks.
 */
public final class StoreSearcher implements Searcher {

    private final VectorStore store;
    private final Embedder embedder;
    private final Map<String, Chunk> chunks;

    public StoreSearcher(VectorStore store, Embedder embedder, List<Chunk> chunks) {
        this.store = store;
        this.embedder = embedder;
        this.chunks = chunks.stream().collect(Collectors.toMap(Chunk::id, Function.identity(), (a, b) -> a, LinkedHashMap::new));
    }

    /**
     * Embeds every chunk once and returns rows ready for any store, tagged with the services each
     * runbook names. "Any JVM service" is not a service name, so a runbook that applies everywhere gets
     * no tag, and a filter on one service would hide it; see {@link #namedServices}.
     */
    public static List<StoredVector> embed(List<Chunk> chunks, List<Runbook> runbooks, Embedder embedder) {
        Map<String, List<String>> services = new LinkedHashMap<>();
        for (Runbook r : runbooks) {
            services.put(r.id(), namedServices(r.services()));
        }
        List<float[]> vectors = embedder.embedDocuments(chunks.stream().map(Chunk::text).toList());
        List<StoredVector> rows = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            Chunk c = chunks.get(i);
            rows.add(new StoredVector(c.id(), services.getOrDefault(c.runbookId(), List.of()), Vectors.normalize(vectors.get(i))));
        }
        return rows;
    }

    /** {@code "payment-service, order-service, any service using HikariCP"} gives the first two. */
    public static List<String> namedServices(String servicesLine) {
        return Arrays.stream(servicesLine.split(","))
                .map(String::strip)
                .filter(s -> s.matches("[a-z][a-z0-9]*(-[a-z0-9]+)+"))
                .toList();
    }

    @Override
    public String name() {
        return store.name();
    }

    @Override
    public List<Hit> search(String query, int k) {
        float[] q = Vectors.normalize(embedder.embedQuery(query));
        List<Hit> hits = new ArrayList<>(k);
        for (Neighbor n : store.nearest(q, k, null)) {
            Chunk chunk = chunks.get(n.id());
            if (chunk != null) {
                hits.add(new Hit(chunk, n.score()));
            }
        }
        return hits;
    }
}
