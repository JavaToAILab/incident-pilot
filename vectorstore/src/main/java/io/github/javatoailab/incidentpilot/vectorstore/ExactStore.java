package io.github.javatoailab.incidentpilot.vectorstore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Compares the query with every row: the full table scan. Always right, so it is the answer key the
 * approximate stores are graded against, and cheap enough below roughly ten thousand vectors that an
 * index is not worth running.
 */
public final class ExactStore implements VectorStore {

    private final List<StoredVector> rows = new ArrayList<>();

    @Override
    public String name() {
        return "exact scan (in memory)";
    }

    @Override
    public void add(List<StoredVector> batch) {
        rows.addAll(batch);
    }

    @Override
    public List<Neighbor> nearest(float[] query, int k, String service) {
        PriorityQueue<Neighbor> top = new PriorityQueue<>(Comparator.comparingDouble(Neighbor::score));
        for (StoredVector row : rows) {
            if (service != null && !row.services().contains(service)) {
                continue;
            }
            double score = Vectors.dot(query, row.vector());
            if (top.size() < k) {
                top.add(new Neighbor(row.id(), score));
            } else if (score > top.peek().score()) {
                top.poll();
                top.add(new Neighbor(row.id(), score));
            }
        }
        List<Neighbor> result = new ArrayList<>(top);
        result.sort(Comparator.comparingDouble(Neighbor::score).reversed());
        return result;
    }

    public int size() {
        return rows.size();
    }
}
