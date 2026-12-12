package io.github.javatoailab.incidentpilot.runbooks;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Measures a searcher against labelled questions: for each query, is the right runbook first (hit@1),
 * in the top three (hit@3), and how high on average (mean reciprocal rank)?
 *
 * <p>This is the retrieval equivalent of checking a query plan: not "does it return something" but
 * "does it return the right thing first".
 */
public final class RetrievalEval {

    /** A labelled question. {@code kind}: an exact error string, a paraphrase, or a real IncidentPilot incident. */
    public record Query(String kind, String expected, String query) {
    }

    public record Score(int queries, int hitAt1, int hitAt3, double mrr) {
        public String format() {
            return "hit@1 %2d/%-2d  hit@3 %2d/%-2d  MRR %.2f".formatted(hitAt1, queries, hitAt3, queries, mrr);
        }
    }

    /** Overall and per-kind scores, plus each query's rank of the expected runbook (0 = not in the top 10). */
    public record Result(String searcher, Score overall, Map<String, Score> byKind, List<Integer> ranks) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private RetrievalEval() {
    }

    public static List<Query> loadQueries() {
        try (InputStream in = RetrievalEval.class.getClassLoader().getResourceAsStream("eval/queries.jsonl")) {
            if (in == null) {
                throw new IllegalStateException("missing eval/queries.jsonl");
            }
            List<Query> queries = new ArrayList<>();
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
                if (!line.isBlank()) {
                    queries.add(JSON.readValue(line, Query.class));
                }
            }
            return queries;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Result run(Searcher searcher, List<Query> queries) {
        List<Integer> ranks = new ArrayList<>();
        for (Query q : queries) {
            List<Hit> hits = searcher.searchRunbooks(q.query(), 10);
            int rank = 0;
            for (int i = 0; i < hits.size(); i++) {
                if (hits.get(i).chunk().runbookId().equals(q.expected())) {
                    rank = i + 1;
                    break;
                }
            }
            ranks.add(rank);
        }
        Map<String, List<Integer>> byKind = new LinkedHashMap<>();
        for (int i = 0; i < queries.size(); i++) {
            byKind.computeIfAbsent(queries.get(i).kind(), k -> new ArrayList<>()).add(ranks.get(i));
        }
        Map<String, Score> kindScores = new LinkedHashMap<>();
        byKind.forEach((kind, r) -> kindScores.put(kind, score(r)));
        return new Result(searcher.name(), score(ranks), kindScores, List.copyOf(ranks));
    }

    static Score score(List<Integer> ranks) {
        int at1 = 0;
        int at3 = 0;
        double rr = 0;
        for (int rank : ranks) {
            if (rank == 1) {
                at1++;
            }
            if (rank >= 1 && rank <= 3) {
                at3++;
            }
            if (rank >= 1) {
                rr += 1.0 / rank;
            }
        }
        return new Score(ranks.size(), at1, at3, ranks.isEmpty() ? 0 : rr / ranks.size());
    }
}
