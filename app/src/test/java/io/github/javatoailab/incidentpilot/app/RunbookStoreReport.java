package io.github.javatoailab.incidentpilot.app;

import io.github.javatoailab.incidentpilot.runbooks.Chunk;
import io.github.javatoailab.incidentpilot.runbooks.Chunking;
import io.github.javatoailab.incidentpilot.runbooks.Embedder;
import io.github.javatoailab.incidentpilot.runbooks.RetrievalEval;
import io.github.javatoailab.incidentpilot.runbooks.Runbook;
import io.github.javatoailab.incidentpilot.runbooks.RunbookLibrary;
import io.github.javatoailab.incidentpilot.vectorstore.ExactStore;
import io.github.javatoailab.incidentpilot.vectorstore.LuceneHnswStore;
import io.github.javatoailab.incidentpilot.vectorstore.PgVectorStore;
import io.github.javatoailab.incidentpilot.vectorstore.StoreSearcher;
import io.github.javatoailab.incidentpilot.vectorstore.StoredVector;
import io.github.javatoailab.incidentpilot.vectorstore.Vectors;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.ollama.api.OllamaApi;

import java.util.List;

/**
 * Article 11's labelled runbook questions, asked of the same section vectors stored three ways: the
 * exact scan, pgvector with an HNSW index, and Lucene's HNSW. At this size the three should agree
 * exactly; this checks that they do, and shows which plan PostgreSQL actually picks.
 *
 * <pre>
 * PGVECTOR_URL=jdbc:postgresql://localhost:5432/pilot?user=postgres&amp;password=pilot \
 *   mvn -q -pl app exec:java -Dexec.mainClass=io.github.javatoailab.incidentpilot.app.RunbookStoreReport
 * </pre>
 */
public final class RunbookStoreReport {

    public static void main(String[] args) {
        String baseUrl = System.getenv().getOrDefault("LLM_BASE_URL", "http://localhost:11434");
        String url = System.getenv().getOrDefault("PGVECTOR_URL", "jdbc:postgresql://localhost:5432/pilot?user=postgres&password=pilot");
        Embedder embedder = new SpringAiEmbedder(OllamaEmbeddingModel.builder()
                .ollamaApi(OllamaApi.builder().baseUrl(baseUrl).build()).build(),
                "nomic-embed-text", "search_document: ", "search_query: ", 16);

        List<Runbook> runbooks = RunbookLibrary.load();
        List<Chunk> sections = Chunking.SECTION.split(runbooks);
        List<RetrievalEval.Query> queries = RetrievalEval.loadQueries();
        long tagged = runbooks.stream().filter(r -> !StoreSearcher.namedServices(r.services()).isEmpty()).count();
        long anyService = runbooks.stream().filter(r -> r.services().contains("any ")).count();
        System.out.printf("%d runbooks, %d sections, %d queries. %d runbooks name a specific service; %d say \"any ...\"%n%n",
                runbooks.size(), sections.size(), queries.size(), tagged, anyService);

        long start = System.nanoTime();
        List<StoredVector> rows = StoreSearcher.embed(sections, runbooks, embedder);
        System.out.printf("embedded once in %.1f s; every store below gets these same %d vectors%n%n",
                (System.nanoTime() - start) / 1e9, rows.size());

        ExactStore exact = new ExactStore();
        exact.add(rows);
        try (PgVectorStore pg = PgVectorStore.open(url, "runbook_sections", embedder.space(), PgVectorStore.Hnsw.defaults(), true);
             LuceneHnswStore lucene = LuceneHnswStore.temporary(LuceneHnswStore.Settings.defaults())) {
            pg.add(rows);
            pg.finishLoading();
            lucene.add(rows);
            lucene.finishLoading();

            RetrievalEval.Result truth = RetrievalEval.run(new StoreSearcher(exact, embedder, sections), queries);
            System.out.printf("%-80s %s%n", exact.name(), truth.overall().format());
            for (var store : List.of(pg, lucene)) {
                RetrievalEval.Result r = RetrievalEval.run(new StoreSearcher(store, embedder, sections), queries);
                long same = 0;
                for (int i = 0; i < queries.size(); i++) {
                    if (r.ranks().get(i).equals(truth.ranks().get(i))) {
                        same++;
                    }
                }
                System.out.printf("%-80s %s  same rank as exact on %d/%d queries%n", store.name(), r.overall().format(),
                        same, queries.size());
            }

            float[] q = Vectors.normalize(embedder.embedQuery(queries.get(0).query()));
            System.out.println("\nPostgreSQL's plan for one of these queries, at this table size:");
            pg.explain(q, 80, null).lines().map(l -> "  " + l.replaceAll("'\\[[^\\]]*\\]'::vector", "'[...]'::vector"))
                    .forEach(System.out::println);
            long[] size = pg.sizes();
            System.out.printf("table %,d bytes, HNSW index %,d bytes%n", size[0], size[1]);
        }
    }
}
