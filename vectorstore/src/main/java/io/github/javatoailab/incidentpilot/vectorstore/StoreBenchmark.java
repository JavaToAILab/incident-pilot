package io.github.javatoailab.incidentpilot.vectorstore;

import io.github.javatoailab.incidentpilot.runbooks.EmbeddingSpace;
import io.github.javatoailab.incidentpilot.runbooks.IndexMismatchException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Loads the same vectors into an exact scan, pgvector (HNSW and IVFFlat) and Lucene's HNSW, then asks
 * each the same questions: how close to the exact answer, how fast, how big, how long to build, and what
 * happens when the query carries a {@code WHERE service = ...}.
 *
 * <pre>
 * PGVECTOR_URL=jdbc:postgresql://localhost:5432/pilot?user=postgres \
 *   mvn -q -pl vectorstore exec:java -Drows=100000
 * </pre>
 *
 * The recall numbers are the ones to trust; latency depends on the machine, and pgvector's include a
 * JDBC round trip that Lucene, running in the same JVM, does not pay. Give PostgreSQL a
 * {@code shared_buffers} larger than the table plus its index (about 850 MB at 100,000 rows of 768
 * dimensions), or the first queries measure the disk.
 */
public final class StoreBenchmark {

    private static final int K = 10;

    public static void main(String[] args) {
        String url = System.getenv().getOrDefault("PGVECTOR_URL", "jdbc:postgresql://localhost:5432/pilot?user=postgres");
        int rows = Integer.getInteger("rows", 100_000);
        int dims = Integer.getInteger("dims", 768);
        int queries = Integer.getInteger("queries", 200);

        System.out.printf("%,d rows, %d dimensions, %d queries, k=%d. %d cores, Java %s%n%n", rows, dims, queries, K,
                Runtime.getRuntime().availableProcessors(), Runtime.version());
        long start = System.nanoTime();
        SyntheticCorpus.Corpus corpus = SyntheticCorpus.generate(rows, queries, dims, Math.max(10, rows / 100), 50, 7);
        System.out.printf("generated in %.1f s%n", secondsSince(start));
        EmbeddingSpace space = new EmbeddingSpace("synthetic-clusters", dims, "", "");

        // ------------------------------------------------------------------ load and build
        ExactStore exact = new ExactStore();
        exact.add(corpus.rows());

        System.out.println("\nLoad and build:");
        PgVectorStore hnsw = PgVectorStore.open(url, "bench_hnsw", space, PgVectorStore.Hnsw.defaults(), true);
        long load = timed(() -> loadInBatches(hnsw, corpus.rows()));
        hnsw.finishLoading();
        long[] hnswSize = hnsw.sizes();
        System.out.printf("  %-46s COPY %6.1f s, CREATE INDEX %6.1f s, table %s, index %s%n", "pgvector HNSW (m=16, ef_construction=64)",
                load / 1e3, hnsw.lastBuildMillis() / 1e3, mb(hnswSize[0]), mb(hnswSize[1]));

        PgVectorStore ivf = PgVectorStore.open(url, "bench_ivfflat", space, new PgVectorStore.IvfFlat(Math.max(10, rows / 1000)), true);
        load = timed(() -> loadInBatches(ivf, corpus.rows()));
        ivf.finishLoading();
        long[] ivfSize = ivf.sizes();
        System.out.printf("  %-46s COPY %6.1f s, CREATE INDEX %6.1f s, table %s, index %s%n",
                "pgvector IVFFlat (lists=" + Math.max(10, rows / 1000) + ")", load / 1e3, ivf.lastBuildMillis() / 1e3,
                mb(ivfSize[0]), mb(ivfSize[1]));

        LuceneHnswStore lucene = LuceneHnswStore.temporary(LuceneHnswStore.Settings.defaults());
        load = timed(() -> loadInBatches(lucene, corpus.rows()));
        lucene.finishLoading();
        System.out.printf("  %-46s add %7.1f s, merge+commit %6.1f s, index %s%n", "Lucene HNSW (maxConn=16, beamWidth=100)",
                load / 1e3, lucene.lastBuildMillis() / 1e3, mb(lucene.sizeOnDisk()));
        System.out.printf("  (raw float32 vectors alone: %s)%n", mb((long) rows * dims * 4));

        // ------------------------------------------------------------------ answer key
        List<List<Neighbor>> truth = new ArrayList<>();
        for (float[] q : corpus.queries()) {
            truth.add(exact.nearest(q, K, null));
        }

        // ------------------------------------------------------------------ unfiltered
        System.out.println("\nNo filter: recall@10 against the exact scan, latency per query");
        System.out.printf("  %-70s %8s %9s %9s%n", "store", "recall", "p50 ms", "p95 ms");
        report(exact, corpus.queries(), truth, null);
        for (int ef : new int[] {40, 100, 200}) {
            hnsw.setSearch(PgVectorStore.Search.defaults().withEfSearch(ef));
            report(hnsw, corpus.queries(), truth, null);
        }
        int lists = Math.max(10, rows / 1000);
        for (int probes : new int[] {1, (int) Math.round(Math.sqrt(lists)), lists / 4}) {
            ivf.setSearch(new PgVectorStore.Search(40, probes, PgVectorStore.IterativeScan.OFF));
            report(ivf, corpus.queries(), truth, null);
        }
        for (int n : new int[] {40, 100, 200}) {
            lucene.setSettings(LuceneHnswStore.Settings.defaults().withCandidates(n));
            report(lucene, corpus.queries(), truth, null);
        }

        // ------------------------------------------------------------------ filtered
        int[] pick = {0, 9, 49};
        for (int s : pick) {
            String service = corpus.services().get(s);
            long matching = corpus.rows().stream().filter(r -> r.services().contains(service)).count();
            System.out.printf("%nFilter WHERE service = '%s' (%,d rows, %.1f%% of the table): rows returned of %d, recall, latency%n",
                    service, matching, 100.0 * matching / rows, K);
            System.out.printf("  %-70s %8s %8s %9s %9s%n", "store", "returned", "recall", "p50 ms", "p95 ms");
            List<List<Neighbor>> filteredTruth = new ArrayList<>();
            for (float[] q : corpus.queries()) {
                filteredTruth.add(exact.nearest(q, K, service));
            }
            report(exact, corpus.queries(), filteredTruth, service);
            // How a first attempt usually looks: the vector bound as a string and cast in SQL, and PostgreSQL's
            // default plan caching, which may switch to a generic plan once pgjdbc server-prepares the statement.
            // Only the first 40 queries, because for a common service each one can take seconds.
            hnsw.setSearch(PgVectorStore.Search.defaults());
            hnsw.setCustomPlans(false);
            hnsw.setBindAsText(true);
            report(hnsw, corpus.queries().subList(0, 40), filteredTruth.subList(0, 40), service);
            System.out.println("      generic plan: " + firstLines(hnsw.explain(corpus.queries().get(0), K, service, true)));
            hnsw.setBindAsText(false);
            report(hnsw, corpus.queries().subList(0, 40), filteredTruth.subList(0, 40), service);
            hnsw.setCustomPlans(true);
            report(hnsw, corpus.queries(), filteredTruth, service);
            System.out.println("      custom plan:  " + firstLines(hnsw.explain(corpus.queries().get(0), K, service, false)));
            hnsw.setSearch(PgVectorStore.Search.defaults().withIterativeScan(PgVectorStore.IterativeScan.RELAXED_ORDER));
            report(hnsw, corpus.queries(), filteredTruth, service);
            hnsw.setSearch(PgVectorStore.Search.defaults().withIterativeScan(PgVectorStore.IterativeScan.STRICT_ORDER));
            report(hnsw, corpus.queries(), filteredTruth, service);
            lucene.setSettings(LuceneHnswStore.Settings.defaults());
            report(lucene, corpus.queries(), filteredTruth, service);
        }

        // ------------------------------------------------------------------ limits and guard rails
        System.out.println("\nLimits:");
        String err = hnsw.tryStatement("DROP TABLE IF EXISTS bench_wide; CREATE TABLE bench_wide (embedding vector(3072));"
                + " CREATE INDEX ON bench_wide USING hnsw (embedding vector_cosine_ops)");
        System.out.println("  HNSW on vector(3072):  " + (err == null ? "created" : err));
        err = hnsw.tryStatement("DROP TABLE IF EXISTS bench_wide; CREATE TABLE bench_wide (embedding halfvec(3072));"
                + " CREATE INDEX ON bench_wide USING hnsw (embedding halfvec_cosine_ops)");
        System.out.println("  HNSW on halfvec(3072): " + (err == null ? "created" : err));
        hnsw.tryStatement("DROP TABLE IF EXISTS bench_wide");

        System.out.println("\nReopening bench_hnsw with a different embedding model:");
        try {
            PgVectorStore.open(url, "bench_hnsw", new EmbeddingSpace("another-model", dims, "", ""),
                    PgVectorStore.Hnsw.defaults(), false).close();
            System.out.println("  opened (this should not happen)");
        } catch (IndexMismatchException e) {
            System.out.println("  refused: " + e.getMessage());
        }

        hnsw.close();
        ivf.close();
        lucene.close();
    }

    private static void loadInBatches(VectorStore store, List<StoredVector> rows) {
        for (int i = 0; i < rows.size(); i += 5_000) {
            store.add(rows.subList(i, Math.min(rows.size(), i + 5_000)));
        }
    }

    private static void report(VectorStore store, List<float[]> queries, List<List<Neighbor>> truth, String service) {
        if (store instanceof PgVectorStore pg) {
            pg.prewarm();
        }
        // one untimed pass, so every configuration is measured warm (caches, JIT, pgjdbc's prepared statements)
        for (float[] q : queries) {
            store.nearest(q, K, service);
        }
        double[] ms = new double[queries.size()];
        double recall = 0;
        long returned = 0;
        for (int i = 0; i < queries.size(); i++) {
            long t = System.nanoTime();
            List<Neighbor> got = store.nearest(queries.get(i), K, service);
            ms[i] = (System.nanoTime() - t) / 1e6;
            returned += got.size();
            recall += recall(got, truth.get(i));
        }
        Arrays.sort(ms);
        String label = store.name();
        if (service == null) {
            System.out.printf("  %-70s %8.3f %9.2f %9.2f%n", label, recall / queries.size(), ms[ms.length / 2],
                    ms[(int) (ms.length * 0.95)]);
        } else {
            System.out.printf("  %-70s %8.1f %8.3f %9.2f %9.2f%n", label, (double) returned / queries.size(),
                    recall / queries.size(), ms[ms.length / 2], ms[(int) (ms.length * 0.95)]);
        }
    }

    /** Share of the true top {@code k} that the store found. A short answer counts its missing rows as misses. */
    static double recall(List<Neighbor> got, List<Neighbor> truth) {
        if (truth.isEmpty()) {
            return 1.0;
        }
        Set<String> want = new HashSet<>();
        truth.forEach(n -> want.add(n.id()));
        long found = got.stream().filter(n -> want.contains(n.id())).count();
        return (double) found / truth.size();
    }

    private static String firstLines(String plan) {
        return String.join(" | ", plan.lines().map(String::strip)
                .map(l -> l.replaceAll("'\\[[^\\]]*\\]'(::vector)?", "'[...]'")).toList());
    }

    private static long timed(Runnable r) {
        long t = System.nanoTime();
        r.run();
        return (System.nanoTime() - t) / 1_000_000;
    }

    private static double secondsSince(long start) {
        return (System.nanoTime() - start) / 1e9;
    }

    private static String mb(long bytes) {
        return "%,.0f MB".formatted(bytes / 1e6);
    }
}
