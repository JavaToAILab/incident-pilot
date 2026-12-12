package io.github.javatoailab.incidentpilot.runbooks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunbookIndexTest {

    private final List<Runbook> runbooks = RunbookLibrary.load();

    @Test
    void everyRunbookHasATitleAndTheFiveSections() {
        assertEquals(20, runbooks.size());
        for (Runbook runbook : runbooks) {
            assertEquals(List.of("Symptoms", "Likely causes", "Diagnose", "Mitigate", "Escalate"),
                    runbook.sections().stream().map(Runbook.Section::heading).toList(), runbook.id());
            assertFalse(runbook.services().isEmpty(), runbook.id());
        }
    }

    @Test
    void sectionChunksCarryTheirRunbookTitle() {
        List<Chunk> chunks = Chunking.SECTION.split(runbooks);
        assertEquals(100, chunks.size());
        Chunk mitigate = chunks.stream().filter(c -> c.id().equals("disk-space-exhaustion#mitigate")).findFirst().orElseThrow();
        assertTrue(mitigate.text().startsWith("Disk space exhaustion on a node or volume - Mitigate\n"), mitigate.text());
        assertEquals(20, Chunking.WHOLE_RUNBOOK.split(runbooks).size());
    }

    @Test
    void everyEvaluationQueryPointsAtARealRunbook() {
        Set<String> ids = runbooks.stream().map(Runbook::id).collect(Collectors.toSet());
        List<RetrievalEval.Query> queries = RetrievalEval.loadQueries();
        assertEquals(31, queries.size());
        queries.forEach(q -> assertTrue(ids.contains(q.expected()), q.expected()));
    }

    @Test
    void keywordSearchFindsAnExactErrorString() {
        KeywordIndex keyword = new KeywordIndex(Chunking.SECTION.split(runbooks));
        Hit top = keyword.searchRunbooks("java.io.IOException: No space left on device", 3).getFirst();
        assertEquals("disk-space-exhaustion", top.chunk().runbookId());
    }

    @Test
    void searchRunbooksReturnsEachRunbookOnceAtItsBestSection() {
        KeywordIndex keyword = new KeywordIndex(Chunking.SECTION.split(runbooks));
        List<Hit> hits = keyword.searchRunbooks("connection pool timed out waiting for connection", 5);
        assertEquals(hits.size(), hits.stream().map(h -> h.chunk().runbookId()).distinct().count());
    }

    @Test
    void anIndexSavedWithOneModelRefusesToLoadWithAnother(@TempDir Path dir) {
        List<Chunk> chunks = Chunking.SECTION.split(runbooks);
        VectorIndex index = VectorIndex.build(chunks, Chunking.SECTION, new HashingEmbedder("model-a", 64));
        Path file = dir.resolve("runbooks.index");
        index.save(file);

        VectorIndex reloaded = VectorIndex.load(file, new HashingEmbedder("model-a", 64), chunks);
        assertEquals(index.search("disk full", 3), reloaded.search("disk full", 3));

        IndexMismatchException otherModel = assertThrows(IndexMismatchException.class,
                () -> VectorIndex.load(file, new HashingEmbedder("model-b", 64), chunks));
        assertTrue(otherModel.getMessage().contains("index was built with model-a (64 dimensions)"), otherModel.getMessage());

        // Same model, same dimensions, different prefixes: still a different space.
        IndexMismatchException otherPrefix = assertThrows(IndexMismatchException.class, () -> VectorIndex.load(file,
                new HashingEmbedder(new EmbeddingSpace("model-a", 64, "search_document: ", "search_query: ")), chunks));
        assertTrue(otherPrefix.getMessage().contains("prefixes"), otherPrefix.getMessage());

        List<Chunk> edited = Chunking.SECTION.split(runbooks.subList(1, runbooks.size()));
        IndexMismatchException stale = assertThrows(IndexMismatchException.class,
                () -> VectorIndex.load(file, new HashingEmbedder("model-a", 64), edited));
        assertTrue(stale.getMessage().contains("different runbooks"), stale.getMessage());
    }

    @Test
    void hybridSearchRanksWhatBothMethodsAgreeOnFirst() {
        List<Chunk> chunks = Chunking.SECTION.split(runbooks);
        Searcher hybrid = new HybridSearch(new KeywordIndex(chunks),
                VectorIndex.build(chunks, Chunking.SECTION, new HashingEmbedder("model-a", 256)));
        assertEquals("disk-space-exhaustion",
                hybrid.searchRunbooks("No space left on device during export", 1).getFirst().chunk().runbookId());
    }

    @Test
    void theScoresAreComputedFromRanks() {
        RetrievalEval.Score score = RetrievalEval.score(List.of(1, 2, 0, 4));
        assertEquals(1, score.hitAt1());
        assertEquals(2, score.hitAt3());
        assertEquals((1 + 0.5 + 0 + 0.25) / 4, score.mrr(), 1e-9);
    }
}
