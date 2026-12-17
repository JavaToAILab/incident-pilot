package io.github.javatoailab.incidentpilot.vectorstore;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The exact scan is the answer key; Lucene's HNSW has to stay close to it, with and without a filter. */
class StoresAgreeTest {

    private static SyntheticCorpus.Corpus corpus;
    private static ExactStore exact;
    private static LuceneHnswStore lucene;

    @BeforeAll
    static void load() {
        corpus = SyntheticCorpus.generate(3_000, 50, 128, 30, 20, 11);
        exact = new ExactStore();
        exact.add(corpus.rows());
        lucene = LuceneHnswStore.temporary(LuceneHnswStore.Settings.defaults());
        lucene.add(corpus.rows());
        lucene.finishLoading();
    }

    @AfterAll
    static void close() {
        lucene.close();
    }

    @Test
    void exactScanReturnsBestFirstAndHonoursTheFilter() {
        List<Neighbor> all = exact.nearest(corpus.queries().get(0), 10, null);
        assertEquals(10, all.size());
        for (int i = 1; i < all.size(); i++) {
            assertTrue(all.get(i - 1).score() >= all.get(i).score());
        }
        String rare = corpus.services().get(19);
        List<Neighbor> filtered = exact.nearest(corpus.queries().get(0), 10, rare);
        for (Neighbor n : filtered) {
            String id = n.id();
            assertTrue(corpus.rows().stream().anyMatch(r -> r.id().equals(id) && r.services().contains(rare)));
        }
    }

    @Test
    void luceneHnswRecallIsCloseToExact() {
        double recall = 0;
        for (float[] q : corpus.queries()) {
            recall += StoreBenchmark.recall(lucene.nearest(q, 10, null), exact.nearest(q, 10, null));
        }
        recall /= corpus.queries().size();
        assertTrue(recall >= 0.95, "recall " + recall);
    }

    @Test
    void luceneScoresAreCosineSimilarities() {
        float[] q = corpus.queries().get(3);
        Neighbor top = lucene.nearest(q, 1, null).get(0);
        Neighbor truth = exact.nearest(q, 1, null).get(0);
        assertEquals(truth.id(), top.id());
        assertEquals(truth.score(), top.score(), 1e-4);
    }

    @Test
    void luceneFilterStillReturnsKRowsForARareService() {
        String rare = corpus.services().get(19);
        long matching = corpus.rows().stream().filter(r -> r.services().contains(rare)).count();
        assertTrue(matching >= 10, "test needs at least 10 rows for the rare service, has " + matching);
        for (float[] q : corpus.queries()) {
            List<Neighbor> got = lucene.nearest(q, 10, rare);
            assertEquals(10, got.size());
            assertEquals(1.0, StoreBenchmark.recall(got, exact.nearest(q, 10, rare)), 1e-9);
        }
    }
}
