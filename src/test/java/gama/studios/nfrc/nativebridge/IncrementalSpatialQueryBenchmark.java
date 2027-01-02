package gama.studios.nfrc.nativebridge;

import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/**
 * Representative query benchmark for the incremental Rust grid and a Java
 * brute-force reference. Includes sparse, clustered and dense entity layouts
 * with multiple query volumes. This remains a component benchmark, not a
 * live ServerLevel/TPS benchmark.
 */
public final class IncrementalSpatialQueryBenchmark {
    private static final int[] ENTITY_COUNTS = {5_000, 20_000, 50_000};
    private static final int[] QUERY_COUNTS = {1, 8};
    private static final int[] QUERY_WIDTHS = {8, 32, 128};
    private static final Layout[] LAYOUTS = Layout.values();
    private static final int SAMPLES = 5;
    private static final int TARGET_COMPARISONS = 250_000;

    private IncrementalSpatialQueryBenchmark() {}

    public static void main(String[] args) {
        NativeBridge.initialize(org.slf4j.LoggerFactory.getLogger("NFRC-RepresentativeSpatialQueryBenchmark"));
        if (!NativeBridge.isAvailable()) {
            throw new IllegalStateException("Representative query benchmark requires the native library");
        }
        System.out.println("NFRC_REPRESENTATIVE_QUERY_BENCHMARK version=2 jvm="
                + System.getProperty("java.version") + " os=" + System.getProperty("os.name"));
        System.out.println("Columns: layout, entities, queries, query_width, iterations/sample, "
                + "java_ns/query, rust_jni_ns/query, java_over_native, exact_pairs, pairs/query");

        for (Layout layout : LAYOUTS) {
            for (int entityCount : ENTITY_COUNTS) {
                Snapshot snapshot = createSnapshot(entityCount, layout, 0x4e465243L + entityCount * 17L + layout.ordinal());
                try (IncrementalSpatialIndex index = new IncrementalSpatialIndex()) {
                    index.upsert(snapshot.keys, snapshot.bounds);
                    for (int width : QUERY_WIDTHS) {
                        for (int queryCount : QUERY_COUNTS) {
                            double[] queries = createQueries(queryCount, width, layout,
                                    0x5155455259L + entityCount * 31L + queryCount * 7L + width);
                            long[] expectedBuffer = new long[entityCount * queryCount * 2];
                            int expectedPairCount = bruteForce(snapshot.keys, snapshot.bounds, queries, expectedBuffer);
                            long[] expected = Arrays.copyOf(expectedBuffer, expectedPairCount * 2);
                            long[] actual = index.query(queries);
                            if (!Arrays.equals(expected, actual)) {
                                throw new AssertionError("Differential mismatch layout=" + layout
                                        + " entities=" + entityCount + " queries=" + queryCount
                                        + " width=" + width + " expectedPairs=" + expected.length / 2
                                        + " actualPairs=" + actual.length / 2);
                            }
                            int iterations = Math.max(3, Math.min(50,
                                    TARGET_COMPARISONS / Math.max(1, entityCount * queryCount)));
                            long[] javaOutput = new long[entityCount * queryCount * 2];
                            for (int i = 0; i < 3; i++) {
                                bruteForce(snapshot.keys, snapshot.bounds, queries, javaOutput);
                                index.query(queries);
                            }
                            double[] javaSamples = new double[SAMPLES];
                            double[] nativeSamples = new double[SAMPLES];
                            long checksum = 0;
                            for (int sample = 0; sample < SAMPLES; sample++) {
                                Measurement javaMeasurement;
                                Measurement nativeMeasurement;
                                if ((sample & 1) == 0) {
                                    javaMeasurement = runJava(snapshot, queries, javaOutput, iterations);
                                    nativeMeasurement = runNative(index, queries, iterations);
                                } else {
                                    nativeMeasurement = runNative(index, queries, iterations);
                                    javaMeasurement = runJava(snapshot, queries, javaOutput, iterations);
                                }
                                if (javaMeasurement.checksum != nativeMeasurement.checksum) {
                                    throw new AssertionError("Timed checksum mismatch layout=" + layout
                                            + " entities=" + entityCount + " queries=" + queryCount
                                            + " width=" + width);
                                }
                                javaSamples[sample] = javaMeasurement.nanosecondsPerBatch;
                                nativeSamples[sample] = nativeMeasurement.nanosecondsPerBatch;
                                checksum ^= javaMeasurement.checksum;
                            }
                            double javaPerQuery = median(javaSamples) / queryCount;
                            double nativePerQuery = median(nativeSamples) / queryCount;
                            System.out.printf(Locale.ROOT,
                                    "NFRC_REPRESENTATIVE_QUERY_RESULT layout=%s entities=%d queries=%d width=%d "
                                            + "iterations=%d java_ns_query=%.1f rust_jni_ns_query=%.1f "
                                            + "java_over_native=%.3f exact_pairs=%d pairs_per_query=%.2f checksum=%d%n",
                                    layout.name().toLowerCase(Locale.ROOT), entityCount, queryCount, width,
                                    iterations, javaPerQuery, nativePerQuery, javaPerQuery / nativePerQuery,
                                    expectedPairCount, (double) expectedPairCount / queryCount, checksum);
                        }
                    }
                }
            }
        }
    }

    private static Measurement runJava(Snapshot snapshot, double[] queries, long[] output, int iterations) {
        long checksum = 0;
        long start = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            int pairs = bruteForce(snapshot.keys, snapshot.bounds, queries, output);
            checksum += pairs;
            if (pairs > 0) checksum += output[(pairs - 1) * 2 + 1];
        }
        return new Measurement((double) (System.nanoTime() - start) / iterations, checksum);
    }

    private static Measurement runNative(IncrementalSpatialIndex index, double[] queries, int iterations) {
        long checksum = 0;
        long start = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            long[] pairs = index.query(queries);
            checksum += pairs.length / 2;
            if (pairs.length > 0) checksum += pairs[pairs.length - 1];
        }
        return new Measurement((double) (System.nanoTime() - start) / iterations, checksum);
    }

    /** Writes exact (queryIndex, stableKey) pairs in the native API's sorted order. */
    private static int bruteForce(long[] keys, double[] bounds, double[] queries, long[] output) {
        int pairs = 0;
        for (int q = 0; q < queries.length / 6; q++) {
            int qo = q * 6;
            for (int entity = 0; entity < keys.length; entity++) {
                int eo = entity * 6;
                if (bounds[eo + 3] > queries[qo] && bounds[eo] < queries[qo + 3]
                        && bounds[eo + 4] > queries[qo + 1] && bounds[eo + 1] < queries[qo + 4]
                        && bounds[eo + 5] > queries[qo + 2] && bounds[eo + 2] < queries[qo + 5]) {
                    int out = pairs++ * 2;
                    output[out] = q;
                    output[out + 1] = keys[entity];
                }
            }
        }
        return pairs;
    }

    private static Snapshot createSnapshot(int count, Layout layout, long seed) {
        Random random = new Random(seed);
        long[] keys = new long[count];
        double[] bounds = new double[count * 6];
        for (int i = 0; i < count; i++) {
            keys[i] = i + 1L;
            double x, y, z;
            if (layout == Layout.CLUSTERED) {
                int cluster = i % 16;
                x = (cluster % 4 - 1.5) * 128.0 + random.nextDouble() * 96.0 - 48.0;
                y = random.nextDouble() * 96.0 - 32.0;
                z = (cluster / 4 - 1.5) * 128.0 + random.nextDouble() * 96.0 - 48.0;
            } else if (layout == Layout.DENSE) {
                x = random.nextDouble() * 512.0 - 256.0;
                y = random.nextDouble() * 256.0 - 64.0;
                z = random.nextDouble() * 512.0 - 256.0;
            } else {
                x = random.nextDouble() * 8192.0 - 4096.0;
                y = random.nextDouble() * 512.0 - 64.0;
                z = random.nextDouble() * 8192.0 - 4096.0;
            }
            int offset = i * 6;
            bounds[offset] = x; bounds[offset + 1] = y; bounds[offset + 2] = z;
            bounds[offset + 3] = x + 0.6 + random.nextDouble() * 2.0;
            bounds[offset + 4] = y + 0.6 + random.nextDouble() * 2.0;
            bounds[offset + 5] = z + 0.6 + random.nextDouble() * 2.0;
        }
        return new Snapshot(keys, bounds);
    }

    private static double[] createQueries(int count, int width, Layout layout, long seed) {
        Random random = new Random(seed);
        double[] queries = new double[count * 6];
        for (int i = 0; i < count; i++) {
            double x, y, z;
            if (layout == Layout.CLUSTERED) {
                int cluster = i % 16;
                x = (cluster % 4 - 1.5) * 128.0 + random.nextDouble() * 24.0 - 12.0;
                y = 16.0 + random.nextDouble() * 24.0 - 12.0;
                z = (cluster / 4 - 1.5) * 128.0 + random.nextDouble() * 24.0 - 12.0;
            } else if (layout == Layout.DENSE) {
                x = random.nextDouble() * 384.0 - 192.0;
                y = random.nextDouble() * 192.0 - 32.0;
                z = random.nextDouble() * 384.0 - 192.0;
            } else {
                x = random.nextDouble() * 8192.0 - 4096.0;
                y = random.nextDouble() * 512.0 - 64.0;
                z = random.nextDouble() * 8192.0 - 4096.0;
            }
            int offset = i * 6;
            double half = width / 2.0;
            queries[offset] = x - half; queries[offset + 1] = y - half; queries[offset + 2] = z - half;
            queries[offset + 3] = x + half; queries[offset + 4] = y + half; queries[offset + 5] = z + half;
        }
        return queries;
    }

    private static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    private enum Layout { SPARSE, CLUSTERED, DENSE }
    private record Snapshot(long[] keys, double[] bounds) {}
    private record Measurement(double nanosecondsPerBatch, long checksum) {}
}
