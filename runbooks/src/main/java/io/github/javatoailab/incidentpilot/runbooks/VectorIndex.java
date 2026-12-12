package io.github.javatoailab.incidentpilot.runbooks;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Chunks and their embedding vectors, searched by cosine similarity.
 *
 * <p>Like a database index, this is derived data: it can always be rebuilt from the runbooks and the
 * embedding model, and it is only valid for that exact pair. The manifest records both, and
 * {@link #load} refuses an index built in a different {@link EmbeddingSpace} or from different
 * runbooks, the way a database refuses to use an index built under another collation.
 *
 * <p>The search itself is an exact scan: every query is compared with every vector. That is the
 * "full table scan" of vector search. It is the right choice for a few hundred chunks and the wrong
 * one for millions; approximate indexes such as HNSW trade a little accuracy for not looking at
 * everything.
 */
public final class VectorIndex implements Searcher {

    /** What the index was built from. Saved with it and checked on load. */
    public record Manifest(EmbeddingSpace space, Chunking chunking, String corpusHash, int chunks) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MAGIC = "incident-pilot-vector-index/1";

    private final Manifest manifest;
    private final List<Chunk> chunks;
    private final float[][] vectors;
    private final Embedder embedder;

    private VectorIndex(Manifest manifest, List<Chunk> chunks, float[][] vectors, Embedder embedder) {
        this.manifest = manifest;
        this.chunks = List.copyOf(chunks);
        this.vectors = vectors;
        this.embedder = embedder;
    }

    /** Embeds every chunk. This is the expensive step: one model call per batch of chunks. */
    public static VectorIndex build(List<Chunk> chunks, Chunking chunking, Embedder embedder) {
        List<float[]> embedded = embedder.embedDocuments(chunks.stream().map(Chunk::text).toList());
        if (embedded.size() != chunks.size()) {
            throw new IllegalStateException("embedder returned " + embedded.size() + " vectors for " + chunks.size() + " chunks");
        }
        int dims = embedder.space().dimensions();
        float[][] vectors = new float[chunks.size()][];
        for (int i = 0; i < chunks.size(); i++) {
            float[] v = embedded.get(i);
            if (v.length != dims) {
                throw new IllegalStateException("vector " + i + " has " + v.length + " dimensions, expected " + dims);
            }
            vectors[i] = normalize(v);
        }
        return new VectorIndex(new Manifest(embedder.space(), chunking, corpusHash(chunks), chunks.size()),
                chunks, vectors, embedder);
    }

    public Manifest manifest() {
        return manifest;
    }

    @Override
    public String name() {
        return "embedding: " + manifest.space().describe() + ", " + manifest.chunking().name().toLowerCase().replace('_', ' ');
    }

    @Override
    public List<Hit> search(String query, int k) {
        float[] q = normalize(embedder.embedQuery(query));
        if (q.length != manifest.space().dimensions()) {
            throw new IllegalStateException("query vector has " + q.length + " dimensions, index has " + manifest.space().dimensions());
        }
        return nearest(q, k);
    }

    /** Exact k-nearest neighbours by cosine similarity (a dot product, since every vector is normalized). */
    public List<Hit> nearest(float[] normalizedQuery, int k) {
        PriorityQueue<Hit> top = new PriorityQueue<>(Comparator.comparingDouble(Hit::score));
        for (int i = 0; i < vectors.length; i++) {
            double score = dot(normalizedQuery, vectors[i]);
            if (top.size() < k) {
                top.add(new Hit(chunks.get(i), score));
            } else if (score > top.peek().score()) {
                top.poll();
                top.add(new Hit(chunks.get(i), score));
            }
        }
        List<Hit> hits = new ArrayList<>(top);
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        return hits;
    }

    // ------------------------------------------------------------------ persistence

    /** Writes the manifest, the chunks and the vectors to one file. */
    public void save(Path file) {
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(file))) {
            out.writeUTF(MAGIC);
            byte[] manifestJson = JSON.writeValueAsBytes(manifest);
            out.writeInt(manifestJson.length);
            out.write(manifestJson);
            byte[] chunksJson = JSON.writeValueAsBytes(chunks);
            out.writeInt(chunksJson.length);
            out.write(chunksJson);
            for (float[] v : vectors) {
                for (float f : v) {
                    out.writeFloat(f);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Loads a saved index for use with {@code embedder}, or explains why it can't be used.
     *
     * @param expectedChunks the chunks the index should have been built from; a different corpus means
     *                       the index is stale and must be rebuilt
     */
    public static VectorIndex load(Path file, Embedder embedder, List<Chunk> expectedChunks) {
        try (DataInputStream in = new DataInputStream(Files.newInputStream(file))) {
            if (!MAGIC.equals(in.readUTF())) {
                throw new IndexMismatchException(file + " is not a vector index");
            }
            Manifest manifest = JSON.readValue(in.readNBytes(in.readInt()), Manifest.class);
            if (!manifest.space().equals(embedder.space())) {
                throw new IndexMismatchException("index was built with " + manifest.space().describe()
                        + " but the embedder is " + embedder.space().describe()
                        + "; vectors from different spaces can't be compared, so the index must be rebuilt");
            }
            if (!manifest.corpusHash().equals(corpusHash(expectedChunks))) {
                throw new IndexMismatchException("index was built from different runbooks (corpus "
                        + manifest.corpusHash() + ", now " + corpusHash(expectedChunks) + "); rebuild it");
            }
            List<Chunk> chunks = List.of(JSON.readValue(in.readNBytes(in.readInt()), Chunk[].class));
            float[][] vectors = new float[chunks.size()][manifest.space().dimensions()];
            for (float[] v : vectors) {
                for (int d = 0; d < v.length; d++) {
                    v[d] = in.readFloat();
                }
            }
            return new VectorIndex(manifest, chunks, vectors, embedder);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A fingerprint of exactly what was embedded: chunk ids and texts, in order. */
    public static String corpusHash(List<Chunk> chunks) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (Chunk chunk : chunks) {
                sha.update(chunk.id().getBytes(StandardCharsets.UTF_8));
                sha.update((byte) 0);
                sha.update(chunk.text().getBytes(StandardCharsets.UTF_8));
                sha.update((byte) 0);
            }
            return HexFormat.of().formatHex(sha.digest()).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ vector maths

    static float[] normalize(float[] v) {
        double norm = 0;
        for (float f : v) {
            norm += (double) f * f;
        }
        norm = Math.sqrt(norm);
        if (norm == 0) {
            throw new IllegalArgumentException("zero vector");
        }
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = (float) (v[i] / norm);
        }
        return out;
    }

    static double dot(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += a[i] * b[i];
        }
        return sum;
    }

    public int size() {
        return chunks.size();
    }
}
