package io.github.javatoailab.incidentpilot.vectorstore;

import io.github.javatoailab.incidentpilot.runbooks.EmbeddingSpace;
import io.github.javatoailab.incidentpilot.runbooks.IndexMismatchException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Needs a PostgreSQL with pgvector 0.8 or later; skipped unless {@code PGVECTOR_URL} is set, e.g.
 * {@code docker compose up -d pgvector} and
 * {@code PGVECTOR_URL=jdbc:postgresql://localhost:5432/pilot?user=postgres&password=pilot}.
 */
@EnabledIfEnvironmentVariable(named = "PGVECTOR_URL", matches = ".+")
class PgVectorStoreTest {

    private static final EmbeddingSpace SPACE = new EmbeddingSpace("synthetic-clusters", 128, "", "");
    private static SyntheticCorpus.Corpus corpus;
    private static ExactStore exact;
    private static PgVectorStore pg;

    @BeforeAll
    static void load() {
        corpus = SyntheticCorpus.generate(3_000, 50, 128, 30, 20, 11);
        exact = new ExactStore();
        exact.add(corpus.rows());
        pg = PgVectorStore.open(System.getenv("PGVECTOR_URL"), "test_vectors", SPACE, PgVectorStore.Hnsw.defaults(), true);
        pg.add(corpus.rows());
        pg.finishLoading();
    }

    @AfterAll
    static void close() {
        pg.close();
    }

    @Test
    void hnswRecallIsCloseToExact() {
        double recall = 0;
        for (float[] q : corpus.queries()) {
            recall += StoreBenchmark.recall(pg.nearest(q, 10, null), exact.nearest(q, 10, null));
        }
        assertTrue(recall / corpus.queries().size() >= 0.95, "recall " + recall / corpus.queries().size());
    }

    @Test
    void scoresAreCosineSimilarities() {
        float[] q = corpus.queries().get(3);
        assertEquals(exact.nearest(q, 1, null).get(0).score(), pg.nearest(q, 1, null).get(0).score(), 1e-4);
    }

    @Test
    void iterativeScanReturnsKRowsForARareService() {
        String rare = corpus.services().get(19);
        pg.setSearch(PgVectorStore.Search.defaults().withIterativeScan(PgVectorStore.IterativeScan.RELAXED_ORDER));
        try {
            for (float[] q : corpus.queries()) {
                List<Neighbor> got = pg.nearest(q, 10, rare);
                assertEquals(exact.nearest(q, 10, rare).size(), got.size());
            }
        } finally {
            pg.setSearch(PgVectorStore.Search.defaults());
        }
    }

    @Test
    void refusesATableBuiltWithAnotherModel() {
        IndexMismatchException e = assertThrows(IndexMismatchException.class, () -> PgVectorStore.open(
                System.getenv("PGVECTOR_URL"), "test_vectors", new EmbeddingSpace("another-model", 128, "", ""),
                PgVectorStore.Hnsw.defaults(), false));
        assertTrue(e.getMessage().contains("synthetic-clusters"), e.getMessage());
    }
}
