package io.github.javatoailab.incidentpilot.vectorstore;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Made-up embeddings with the shape real ones have: they come in clusters (many incidents about the
 * same few problems), not spread evenly over the sphere. Real corpora are what you should measure on;
 * this is what lets a laptop test a hundred thousand rows without embedding a hundred thousand texts.
 *
 * <p>Each row also gets a service. Service popularity is skewed the way pages are: a handful of
 * services own most of the rows and a long tail own very few. The service is assigned independently of
 * the cluster, which is the hard case for filtering: the rows a filter keeps are not near each other.
 */
public final class SyntheticCorpus {

    public record Corpus(List<StoredVector> rows, List<float[]> queries, List<String> services, double[] serviceShare) {
    }

    private SyntheticCorpus() {
    }

    /**
     * @param rows     how many stored vectors
     * @param queries  how many query vectors, drawn from the same clusters but not stored
     * @param dims     dimensions per vector
     * @param clusters how many topics the rows gather around
     * @param services how many services, with popularity falling off as 1/rank
     */
    public static Corpus generate(int rows, int queries, int dims, int clusters, int services, long seed) {
        Random random = new Random(seed);
        float[][] centres = new float[clusters][];
        for (int c = 0; c < clusters; c++) {
            centres[c] = Vectors.normalize(gaussian(random, dims, 1.0));
        }
        double[] weight = new double[services];
        double total = 0;
        for (int s = 0; s < services; s++) {
            weight[s] = 1.0 / (s + 1);
            total += weight[s];
        }
        double[] share = new double[services];
        double[] cumulative = new double[services];
        double running = 0;
        for (int s = 0; s < services; s++) {
            share[s] = weight[s] / total;
            running += share[s];
            cumulative[s] = running;
        }
        List<String> names = new ArrayList<>(services);
        for (int s = 0; s < services; s++) {
            names.add("svc-%02d".formatted(s));
        }
        List<StoredVector> stored = new ArrayList<>(rows);
        for (int i = 0; i < rows; i++) {
            float[] v = point(random, centres[random.nextInt(clusters)], dims);
            double u = random.nextDouble();
            int s = 0;
            while (s < services - 1 && u > cumulative[s]) {
                s++;
            }
            stored.add(new StoredVector("row-" + i, List.of(names.get(s)), v));
        }
        List<float[]> qs = new ArrayList<>(queries);
        for (int i = 0; i < queries; i++) {
            qs.add(point(random, centres[random.nextInt(clusters)], dims));
        }
        return new Corpus(stored, qs, names, share);
    }

    /** A centre plus noise about as large as the centre itself, so clusters overlap the way topics do. */
    private static float[] point(Random random, float[] centre, int dims) {
        float[] noise = gaussian(random, dims, 1.0 / Math.sqrt(dims));
        float[] v = new float[dims];
        for (int d = 0; d < dims; d++) {
            v[d] = centre[d] + noise[d];
        }
        return Vectors.normalize(v);
    }

    private static float[] gaussian(Random random, int dims, double sigma) {
        float[] v = new float[dims];
        for (int d = 0; d < dims; d++) {
            v[d] = (float) (random.nextGaussian() * sigma);
        }
        return v;
    }
}
