package gama.studios.nfrc.nativebridge;

import java.util.Arrays;
import java.util.Random;

/**
 * End-to-end JNI benchmark for the incremental uniform-grid AABB query against
 * a Java brute-force reference over the same immutable entity snapshot.
 *
 * This is a component benchmark, not a live Minecraft ServerLevel benchmark.
 */
public final class IncrementalSpatialQueryBenchmark {
    private static final int[] ENTITY_COUNTS = {5_000, 20_000, 50_000};
    private static final int[] QUERY_COUNTS = {1, 8, 32};
    private static final int SAMPLES = 7;
    private static final int TARGET_COMPARISONS = 500_000;

    private IncrementalSpatialQueryBenchmark() {}

    public static void main(String[] args) {
        NativeBridge.initialize(org.slf4j.LoggerFactory.getLogger("NFRC-IncrementalSpatialQueryBenchmark"));
        if (!NativeBridge.isAvailable()) {
            throw new IllegalStateException("Incremental query benchmark requires the native library");
        }

        System.out.println("NFRC_INCREMENTAL_QUERY_BENCHMARK version=1 jvm="
                + System.getProperty("java.version") + " os=" + System.getProperty("os.name"));
        System.out.println("Columns: entities, queries, iterations/sample, java_bruteforce_ns/batch, "
                + "rust_jni_grid_ns/batch, java_over_native, exact_pairs");

        for (int entityCount : ENTITY_COUNTS) {
            Snapshot snapshot = createSnapshot(entityCount, 0x4e465243L + entityCount);
            try (IncrementalSpatialIndex index = new IncrementalSpatialIndex()) {
                index.upsert(snapshot.keys, snapshot.bounds);
                for (int queryCount : QUERY_COUNTS) {
                    double[] queries = createQueries(queryCount, 0x5155455259L + entityCount * 31L + queryCount);
                    long[] expectedBuffer = new long[entityCount * queryCount * 2];
                    int expectedPairCount = bruteForce(snapshot.keys, snapshot.bounds, queries, expectedBuffer);
                    long[] expected = Arrays.copyOf(expectedBuffer, expectedPairCount * 2);
                    long[] actual = index.query(queries);
                    if (!Arrays.equals(expected, actual)) {
                        throw new AssertionError("Differential mismatch entities=" + entityCount
                                + " queries=" + queryCount + " expectedPairs=" + expected.length / 2
                                + " actualPairs=" + actual.length / 2);
                    }

                    int iterations = Math.max(5, Math.min(1_000,
                            TARGET_COMPARISONS / Math.max(1, entityCount * queryCount)));
                    long[] javaOutput = new long[entityCount * queryCount * 2];
                    for (int i = 0; i < 8; i++) {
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
                            throw new AssertionError("Timed checksum mismatch entities=" + entityCount
                                    + " queries=" + queryCount);
                        }
                        javaSamples[sample] = javaMeasurement.nanosecondsPerBatch;
                        nativeSamples[sample] = nativeMeasurement.nanosecondsPerBatch;
                        checksum ^= javaMeasurement.checksum;
                    }

                    double javaMedian = median(javaSamples);
                    double nativeMedian = median(nativeSamples);
                    System.out.printf(java.util.Locale.ROOT,
                            "NFRC_INCREMENTAL_QUERY_RESULT entities=%d queries=%d iterations=%d "
                                    + "java_bruteforce_ns_batch=%.1f rust_jni_grid_ns_batch=%.1f "
                                    + "java_over_native=%.3f exact_pairs=%d checksum=%d%n",
                            entityCount, queryCount, iterations, javaMedian, nativeMedian,
                            javaMedian / nativeMedian, expected.length / 2, checksum);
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

    /** Writes exact (queryIndex, stableKey) pairs in the same sorted order as the native API. */
    private static int bruteForce(long[] keys, double[] bounds, double[] queries, long[] output) {
        int pairs = 0;
        for (int q = 0; q < queries.length / 6; q++) {
            int qo = q * 6;
            for (int entity = 0; entity < keys.length; entity++) {
                int eo = entity * 6;
                if (bounds[eo + 3] > queries[qo]
                        && bounds[eo] < queries[qo + 3]
                        && bounds[eo + 4] > queries[qo + 1]
                        && bounds[eo + 1] < queries[qo + 4]
                        && bounds[eo + 5] > queries[qo + 2]
                        && bounds[eo + 2] < queries[qo + 5]) {
                    int out = pairs++ * 2;
                    output[out] = q;
                    output[out + 1] = keys[entity];
                }
            }
        }
        return pairs;
    }

    private static Snapshot createSnapshot(int count, long seed) {
        Random random = new Random(seed);
        long[] keys = new long[count];
        double[] bounds = new double[count * 6];
        for (int i = 0; i < count; i++) {
            keys[i] = i + 1L;
            int offset = i * 6;
            double x = random.nextDouble() * 8192.0 - 4096.0;
            double y = random.nextDouble() * 512.0 - 64.0;
            double z = random.nextDouble() * 8192.0 - 4096.0;
            bounds[offset] = x;
            bounds[offset + 1] = y;
            bounds[offset + 2] = z;
            bounds[offset + 3] = x + 0.6 + random.nextDouble() * 2.0;
            bounds[offset + 4] = y + 0.6 + random.nextDouble() * 2.0;
            bounds[offset + 5] = z + 0.6 + random.nextDouble() * 2.0;
        }
        return new Snapshot(keys, bounds);
    }

    private static double[] createQueries(int count, long seed) {
        Random random = new Random(seed);
        double[] queries = new double[count * 6];
        for (int i = 0; i < count; i++) {
            int offset = i * 6;
            double x = random.nextDouble() * 8192.0 - 4096.0;
            double y = random.nextDouble() * 512.0 - 64.0;
            double z = random.nextDouble() * 8192.0 - 4096.0;
            queries[offset] = x;
            queries[offset + 1] = y;
            queries[offset + 2] = z;
            queries[offset + 3] = x + 32.0;
            queries[offset + 4] = y + 32.0;
            queries[offset + 5] = z + 32.0;
        }
        return queries;
    }

    private static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    private record Snapshot(long[] keys, double[] bounds) {}
    private record Measurement(double nanosecondsPerBatch, long checksum) {}
}
