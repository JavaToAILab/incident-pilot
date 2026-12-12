package io.github.javatoailab.incidentpilot.runbooks;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A classic inverted index scored with BM25, the ranking function behind Lucene, Elasticsearch and
 * OpenSearch. It matches words, not meaning: brilliant for an exact exception name, blind to a
 * paraphrase that shares no words with the runbook.
 */
public final class KeywordIndex implements Searcher {

    private static final double K1 = 1.2;
    private static final double B = 0.75;
    private static final Set<String> STOP = Set.of("a", "an", "and", "are", "as", "at", "be", "but", "by", "for",
            "from", "has", "have", "in", "is", "it", "its", "of", "on", "or", "that", "the", "their", "then", "there",
            "this", "to", "was", "were", "will", "with", "we", "our", "not", "no", "so", "if", "all", "any", "only");

    private final List<Chunk> chunks;
    private final List<Map<String, Integer>> termFrequencies = new ArrayList<>();
    private final Map<String, Integer> documentFrequency = new HashMap<>();
    private final int[] lengths;
    private final double averageLength;

    public KeywordIndex(List<Chunk> chunks) {
        this.chunks = List.copyOf(chunks);
        this.lengths = new int[chunks.size()];
        long total = 0;
        for (int i = 0; i < chunks.size(); i++) {
            List<String> terms = tokenize(chunks.get(i).text());
            Map<String, Integer> tf = new HashMap<>();
            for (String term : terms) {
                tf.merge(term, 1, Integer::sum);
            }
            termFrequencies.add(tf);
            tf.keySet().forEach(t -> documentFrequency.merge(t, 1, Integer::sum));
            lengths[i] = terms.size();
            total += terms.size();
        }
        this.averageLength = chunks.isEmpty() ? 1 : (double) total / chunks.size();
    }

    @Override
    public String name() {
        return "keyword: BM25";
    }

    @Override
    public List<Hit> search(String query, int k) {
        List<String> terms = tokenize(query);
        int n = chunks.size();
        List<Hit> hits = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Map<String, Integer> tf = termFrequencies.get(i);
            double score = 0;
            for (String term : terms) {
                Integer f = tf.get(term);
                if (f == null) {
                    continue;
                }
                int df = documentFrequency.get(term);
                double idf = Math.log(1 + (n - df + 0.5) / (df + 0.5));
                score += idf * (f * (K1 + 1)) / (f + K1 * (1 - B + B * lengths[i] / averageLength));
            }
            if (score > 0) {
                hits.add(new Hit(chunks.get(i), score));
            }
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        return hits.subList(0, Math.min(k, hits.size()));
    }

    /** Lower-case words and identifiers; {@code HikariPool-1} becomes {@code hikaripool} and {@code 1}. */
    static List<String> tokenize(String text) {
        List<String> terms = new ArrayList<>();
        for (String token : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (token.length() > 1 && !STOP.contains(token)) {
                terms.add(token);
            }
        }
        return terms;
    }
}
