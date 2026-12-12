package io.github.javatoailab.incidentpilot.runbooks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A way of finding chunks for a query: by keyword, by embedding, or both. */
public interface Searcher {

    String name();

    /** The best {@code k} chunks, best first. */
    List<Hit> search(String query, int k);

    /**
     * The best {@code k} runbooks: chunk hits folded to their runbook, keeping each runbook's best chunk.
     * Searching sections but answering with runbooks is what an on-call engineer wants: "open this runbook,
     * at this section".
     */
    default List<Hit> searchRunbooks(String query, int k) {
        Map<String, Hit> best = new LinkedHashMap<>();
        for (Hit hit : search(query, Math.max(k * 8, 20))) {
            best.putIfAbsent(hit.chunk().runbookId(), hit);
            if (best.size() == k) {
                break;
            }
        }
        return new ArrayList<>(best.values());
    }
}
