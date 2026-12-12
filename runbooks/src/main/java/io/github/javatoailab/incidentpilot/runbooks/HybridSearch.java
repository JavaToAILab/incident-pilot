package io.github.javatoailab.incidentpilot.runbooks;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Keyword and embedding search combined with reciprocal rank fusion: each result scores
 * {@code 1 / (60 + rank)} in each list it appears in, and the scores are added. Ranks, not raw scores,
 * because a BM25 score and a cosine similarity aren't on the same scale.
 */
public final class HybridSearch implements Searcher {

    static final int RRF_K = 60;

    private final Searcher keyword;
    private final Searcher embedding;

    public HybridSearch(Searcher keyword, Searcher embedding) {
        this.keyword = keyword;
        this.embedding = embedding;
    }

    @Override
    public String name() {
        return "hybrid: " + keyword.name() + " + " + embedding.name();
    }

    @Override
    public List<Hit> search(String query, int k) {
        int depth = Math.max(k * 4, 40);
        Map<String, Double> scores = new HashMap<>();
        Map<String, Chunk> byId = new LinkedHashMap<>();
        for (Searcher searcher : List.of(keyword, embedding)) {
            List<Hit> hits = searcher.search(query, depth);
            for (int rank = 0; rank < hits.size(); rank++) {
                Chunk chunk = hits.get(rank).chunk();
                byId.putIfAbsent(chunk.id(), chunk);
                scores.merge(chunk.id(), 1.0 / (RRF_K + rank + 1), Double::sum);
            }
        }
        List<Hit> fused = new ArrayList<>();
        scores.forEach((id, score) -> fused.add(new Hit(byId.get(id), score)));
        fused.sort(Comparator.comparingDouble(Hit::score).reversed());
        return fused.subList(0, Math.min(k, fused.size()));
    }
}
