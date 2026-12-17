package io.github.javatoailab.incidentpilot.vectorstore;

import org.apache.lucene.codecs.Codec;
import org.apache.lucene.codecs.FilterCodec;
import org.apache.lucene.codecs.KnnVectorsFormat;
import org.apache.lucene.codecs.lucene99.Lucene99HnswVectorsFormat;
import org.apache.lucene.codecs.perfield.PerFieldKnnVectorsFormat;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.KnnFloatVectorQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.store.FSDirectory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Embeddings in a Lucene index inside the JVM: the same HNSW algorithm pgvector uses, as a library.
 * Elasticsearch, OpenSearch and Solr are built on this code, so it is also a fair look at what they
 * do underneath, without a cluster.
 *
 * <p>Lucene treats a filter differently from pgvector. It works out which documents match first, and if
 * too few match for the graph to be worth walking it scores those documents exactly, so a filtered
 * query returns {@code k} results whenever {@code k} rows match.
 */
public final class LuceneHnswStore implements VectorStore {

    /**
     * @param maxConn    links per node (pgvector's {@code m})
     * @param beamWidth  candidates considered while building (pgvector's {@code ef_construction})
     * @param candidates how many neighbours to ask the graph for before keeping the best {@code k}
     *                   (plays the role of pgvector's {@code ef_search})
     */
    public record Settings(int maxConn, int beamWidth, int candidates) {
        public static Settings defaults() {
            return new Settings(16, 100, 40);
        }

        public Settings withCandidates(int n) {
            return new Settings(maxConn, beamWidth, n);
        }
    }

    private static final String ID = "id";
    private static final String SERVICE = "service";
    private static final String VECTOR = "vector";

    private final Path directory;
    private final FSDirectory store;
    private final IndexWriter writer;
    private Settings settings;
    private DirectoryReader reader;
    private IndexSearcher searcher;
    private long lastBuildMillis;

    public LuceneHnswStore(Path directory, Settings settings) {
        this.directory = directory;
        this.settings = settings;
        try {
            this.store = FSDirectory.open(directory);
            IndexWriterConfig config = new IndexWriterConfig()
                    .setCodec(codec(settings.maxConn(), settings.beamWidth()))
                    .setOpenMode(IndexWriterConfig.OpenMode.CREATE)
                    .setRAMBufferSizeMB(512);
            this.writer = new IndexWriter(store, config);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A temporary index, deleted on {@link #close()}. */
    public static LuceneHnswStore temporary(Settings settings) {
        try {
            return new LuceneHnswStore(Files.createTempDirectory("lucene-hnsw"), settings);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The default codec, with the HNSW parameters set for every vector field. */
    private static Codec codec(int maxConn, int beamWidth) {
        Codec base = Codec.getDefault();
        KnnVectorsFormat hnsw = new Lucene99HnswVectorsFormat(maxConn, beamWidth);
        return new FilterCodec(base.getName(), base) {
            @Override
            public KnnVectorsFormat knnVectorsFormat() {
                return new PerFieldKnnVectorsFormat() {
                    @Override
                    public KnnVectorsFormat getKnnVectorsFormatForField(String field) {
                        return hnsw;
                    }
                };
            }
        };
    }

    public void setSettings(Settings settings) {
        if (settings.maxConn() != this.settings.maxConn() || settings.beamWidth() != this.settings.beamWidth()) {
            throw new IllegalArgumentException("maxConn and beamWidth are fixed when the index is built");
        }
        this.settings = settings;
    }

    @Override
    public String name() {
        return "Lucene " + org.apache.lucene.util.Version.LATEST + " HNSW maxConn=%d beamWidth=%d; candidates=%d (in process)"
                .formatted(settings.maxConn(), settings.beamWidth(), settings.candidates());
    }

    @Override
    public void add(List<StoredVector> rows) {
        try {
            for (StoredVector row : rows) {
                Document doc = new Document();
                doc.add(new StringField(ID, row.id(), Field.Store.YES));
                for (String service : row.services()) {
                    doc.add(new StringField(SERVICE, service, Field.Store.NO));
                }
                doc.add(new KnnFloatVectorField(VECTOR, row.vector(), VectorSimilarityFunction.DOT_PRODUCT));
                writer.addDocument(doc);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Merges down to one segment, so a query walks one graph. Each segment has its own graph, and an
     * index with many small segments searches each of them; that is the main thing to tune in Lucene.
     */
    @Override
    public void finishLoading() {
        long start = System.nanoTime();
        try {
            writer.forceMerge(1);
            writer.commit();
            reader = DirectoryReader.open(store);
            searcher = new IndexSearcher(reader);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        lastBuildMillis = (System.nanoTime() - start) / 1_000_000;
    }

    @Override
    public List<Neighbor> nearest(float[] query, int k, String service) {
        if (searcher == null) {
            throw new IllegalStateException("call finishLoading() first");
        }
        int n = Math.max(k, settings.candidates());
        Query filter = service == null ? null : new TermQuery(new Term(SERVICE, service));
        try {
            TopDocs top = searcher.search(new KnnFloatVectorQuery(VECTOR, query, n, filter), n);
            StoredFields fields = searcher.storedFields();
            List<Neighbor> result = new ArrayList<>(k);
            for (ScoreDoc hit : top.scoreDocs) {
                // Lucene scores DOT_PRODUCT as (1 + cosine) / 2 so scores stay positive; undo that
                result.add(new Neighbor(fields.document(hit.doc).get(ID), 2.0 * hit.score - 1.0));
            }
            result.sort(Comparator.comparingDouble(Neighbor::score).reversed());
            return result.size() > k ? List.copyOf(result.subList(0, k)) : result;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public long lastBuildMillis() {
        return lastBuildMillis;
    }

    /** Bytes on disk for the whole index (vectors, graph and the other fields). */
    public long sizeOnDisk() {
        try (Stream<Path> files = Files.list(directory)) {
            return files.mapToLong(p -> p.toFile().length()).sum();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        try {
            if (reader != null) {
                reader.close();
            }
            writer.close();
            store.close();
            try (Stream<Path> files = Files.list(directory)) {
                for (Path p : files.toList()) {
                    Files.deleteIfExists(p);
                }
            }
            Files.deleteIfExists(directory);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
