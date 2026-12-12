package io.github.javatoailab.incidentpilot.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.javatoailab.incidentpilot.runbooks.Chunk;
import io.github.javatoailab.incidentpilot.runbooks.Chunking;
import io.github.javatoailab.incidentpilot.runbooks.Embedder;
import io.github.javatoailab.incidentpilot.runbooks.EmbeddingSpace;
import io.github.javatoailab.incidentpilot.runbooks.HybridSearch;
import io.github.javatoailab.incidentpilot.runbooks.KeywordIndex;
import io.github.javatoailab.incidentpilot.runbooks.RetrievalEval;
import io.github.javatoailab.incidentpilot.runbooks.Runbook;
import io.github.javatoailab.incidentpilot.runbooks.RunbookLibrary;
import io.github.javatoailab.incidentpilot.runbooks.Searcher;
import io.github.javatoailab.incidentpilot.runbooks.VectorIndex;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.ollama.api.OllamaApi;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * How well does each way of indexing the runbooks find the right one? Runs every labelled query in
 * {@code eval/queries.jsonl} against keyword search, two embedding models, two chunkings, with and
 * without nomic-embed-text's prefixes, and a hybrid. Then measures what the exact scan costs as the
 * index grows. Needs a local Ollama with {@code nomic-embed-text} and {@code all-minilm} pulled.
 *
 * <pre>mvn -q -pl app exec:java -Dexec.mainClass=io.github.javatoailab.incidentpilot.app.RunbookEvalReport</pre>
 */
public final class RunbookEvalReport {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String NOMIC = "nomic-embed-text";
    private static final String MINILM = "all-minilm";
    private static final String DOC = "search_document: ";
    private static final String QUERY = "search_query: ";

    public static void main(String[] args) throws Exception {
        String baseUrl = System.getenv().getOrDefault("LLM_BASE_URL", "http://localhost:11434");
        List<Runbook> runbooks = RunbookLibrary.load();
        List<RetrievalEval.Query> queries = RetrievalEval.loadQueries();
        List<Chunk> sections = Chunking.SECTION.split(runbooks);
        List<Chunk> wholes = Chunking.WHOLE_RUNBOOK.split(runbooks);
        Map<String, Long> kinds = new LinkedHashMap<>();
        queries.forEach(q -> kinds.merge(q.kind(), 1L, Long::sum));
        System.out.printf("%d runbooks, %d sections, %d labelled queries %s%n%n", runbooks.size(), sections.size(),
                queries.size(), kinds);

        // ------------------------------------------------------------------ retrieval quality
        KeywordIndex bm25 = new KeywordIndex(sections);
        Map<String, VectorIndex> built = new LinkedHashMap<>();
        built.put("nomic, whole runbook", index(wholes, Chunking.WHOLE_RUNBOOK, embedder(baseUrl, NOMIC, DOC, QUERY)));
        built.put("nomic, sections", index(sections, Chunking.SECTION, embedder(baseUrl, NOMIC, DOC, QUERY)));
        built.put("nomic, sections, no prefixes", index(sections, Chunking.SECTION, embedder(baseUrl, NOMIC, "", "")));
        built.put("nomic, sections, query sent as a document",
                index(sections, Chunking.SECTION, embedder(baseUrl, NOMIC, DOC, DOC)));
        built.put("all-minilm, whole runbook", index(wholes, Chunking.WHOLE_RUNBOOK, embedder(baseUrl, MINILM, "", "")));
        built.put("all-minilm, sections", index(sections, Chunking.SECTION, embedder(baseUrl, MINILM, "", "")));

        Map<String, Searcher> searchers = new LinkedHashMap<>();
        searchers.put("keyword (BM25), sections", bm25);
        searchers.putAll(built);
        searchers.put("hybrid: BM25 + nomic, sections", new HybridSearch(bm25, built.get("nomic, sections")));

        System.out.printf("%-44s %-30s %-16s %-16s %-16s%n", "method", "all queries", "exact error", "paraphrase", "real incident");
        Map<String, RetrievalEval.Result> results = new LinkedHashMap<>();
        for (var e : searchers.entrySet()) {
            RetrievalEval.Result r = RetrievalEval.run(e.getValue(), queries);
            results.put(e.getKey(), r);
            System.out.printf("%-44s %-30s %-16s %-16s %-16s%n", e.getKey(), r.overall().format(),
                    short1(r.byKind().get("exact")), short1(r.byKind().get("paraphrase")), short1(r.byKind().get("incident")));
        }

        System.out.println("\nRank of the right runbook per query (0 = not in the top 10): keyword | nomic sections | hybrid");
        List<Integer> kw = results.get("keyword (BM25), sections").ranks();
        List<Integer> nomic = results.get("nomic, sections").ranks();
        List<Integer> hybrid = results.get("hybrid: BM25 + nomic, sections").ranks();
        for (int i = 0; i < queries.size(); i++) {
            RetrievalEval.Query q = queries.get(i);
            System.out.printf("  %2d | %2d | %2d  %-10s %-34s %s%n", kw.get(i), nomic.get(i), hybrid.get(i), q.kind(),
                    q.expected(), q.query().replace('\n', ' ').substring(0, Math.min(70, q.query().length())));
        }

        // ------------------------------------------------------------------ query latency
        System.out.println("\nEmbedding one query (average of 20, after warm-up):");
        for (var e : Map.of(NOMIC, embedder(baseUrl, NOMIC, DOC, QUERY), MINILM, embedder(baseUrl, MINILM, "", "")).entrySet()) {
            e.getValue().embedQuery("warm up");
            long start = System.nanoTime();
            for (int i = 0; i < 20; i++) {
                e.getValue().embedQuery(queries.get(i).query());
            }
            System.out.printf("  %-18s %6.1f ms%n", e.getKey(), (System.nanoTime() - start) / 20 / 1e6);
        }

        // ------------------------------------------------------------------ silent truncation
        System.out.println("\nTokens per whole runbook, as each model counted them (prompt_eval_count):");
        for (String model : List.of(NOMIC, MINILM)) {
            List<Integer> counts = new ArrayList<>();
            for (Chunk c : wholes) {
                counts.add(promptTokens(baseUrl, model, c.text()));
            }
            int max = counts.stream().mapToInt(Integer::intValue).max().orElse(0);
            int big = promptTokens(baseUrl, model, "word ".repeat(5000));
            long cut = counts.stream().filter(n -> n >= big).count();
            System.out.printf("  %-18s longest runbook %d tokens; a 5,000-word input reports %d, so %d of %d runbooks were cut short%n",
                    model, max, big, cut, counts.size());
        }

        // ------------------------------------------------------------------ the cost of the full scan
        System.out.println("\nExact scan cost (768-dimension vectors, one query, average of 50):");
        Random random = new Random(42);
        for (int n : new int[] {100, 10_000, 100_000}) {
            List<Chunk> fake = new ArrayList<>(n);
            List<float[]> vectors = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                fake.add(new Chunk("c" + i, "r" + i, "t", null, "x"));
                vectors.add(randomVector(random, 768));
            }
            VectorIndex index = VectorIndex.build(fake, Chunking.SECTION, new FixedEmbedder(vectors));
            float[] q = randomVector(random, 768);
            for (int w = 0; w < 5; w++) {
                index.nearest(q, 5);
            }
            long start = System.nanoTime();
            for (int i = 0; i < 50; i++) {
                index.nearest(randomVector(random, 768), 5);
            }
            double ms = (System.nanoTime() - start) / 50 / 1e6;
            System.out.printf("  %,9d vectors  %8.2f ms per query  (%,d MB of floats)%n", n, ms, (long) n * 768 * 4 / 1_000_000);
        }
        System.out.println("\nCPU: " + Runtime.getRuntime().availableProcessors() + " cores, Java " + Runtime.version());
    }

    private static String short1(RetrievalEval.Score s) {
        return s == null ? "" : "%d/%d at 1, %d at 3".formatted(s.hitAt1(), s.queries(), s.hitAt3());
    }

    private static VectorIndex index(List<Chunk> chunks, Chunking chunking, Embedder embedder) {
        long start = System.nanoTime();
        VectorIndex index = VectorIndex.build(chunks, chunking, embedder);
        System.out.printf("  built %-60s %3d chunks in %6.1f s%n", index.manifest().space().describe() + ", " + chunking,
                chunks.size(), (System.nanoTime() - start) / 1e9);
        return index;
    }

    private static Embedder embedder(String baseUrl, String model, String docPrefix, String queryPrefix) {
        return new SpringAiEmbedder(OllamaEmbeddingModel.builder()
                .ollamaApi(OllamaApi.builder().baseUrl(baseUrl).build()).build(), model, docPrefix, queryPrefix, 16);
    }

    /** How many tokens the model actually read. Spring AI doesn't expose it, so this asks Ollama directly. */
    private static int promptTokens(String baseUrl, String model, String text) throws Exception {
        String body = JSON.writeValueAsString(Map.of("model", model, "input", text));
        HttpResponse<String> response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/embed"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode node = JSON.readTree(response.body());
        return node.path("prompt_eval_count").asInt(-1);
    }

    private static float[] randomVector(Random random, int dims) {
        float[] v = new float[dims];
        for (int i = 0; i < dims; i++) {
            v[i] = (float) random.nextGaussian();
        }
        return v;
    }

    /** Hands back vectors that were made up front, for timing the scan without a model. */
    private record FixedEmbedder(List<float[]> vectors) implements Embedder {
        @Override
        public EmbeddingSpace space() {
            return new EmbeddingSpace("random", 768, "", "");
        }

        @Override
        public List<float[]> embedDocuments(List<String> texts) {
            return vectors;
        }

        @Override
        public float[] embedQuery(String text) {
            throw new UnsupportedOperationException();
        }
    }
}
