package gama.studios.nfrc.nativebridge;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class PersistentSpatialIndexSmokeTest {
    private PersistentSpatialIndexSmokeTest() {}

    public static void main(String[] args) throws Exception {
        NativeBridge.initialize(org.slf4j.LoggerFactory.getLogger("NFRC-PersistentSpatialIndexSmoke"));
        if (!NativeBridge.isAvailable()) throw new AssertionError("Native library unavailable");

        double[] entities = {
                0, 0, 0, 2, 2, 2,
                8, 8, 8, 10, 10, 10,
                -4, -4, -4, -2, -2, -2
        };
        double[] queries = {
                1, 1, 1, 3, 3, 3,
                7, 7, 7, 9, 9, 9
        };
        long[] expected = new SpatialIndexSnapshot(entities).queryJava(queries);
        PersistentSpatialIndex index = new PersistentSpatialIndex(entities);
        try {
            assertPairs(expected, index.query(queries), "initial snapshot");
            concurrentQueries(index, queries, expected);

            double[] replacement = {100, 100, 100, 102, 102, 102};
            index.replaceSnapshot(replacement);
            if (index.query(queries).length != 0) throw new AssertionError("Replacement snapshot was not published");
            assertPairs(new SpatialIndexSnapshot(replacement).queryJava(replacement),
                    index.query(replacement), "replacement snapshot");

            boolean invalidRejected = false;
            try { index.replaceSnapshot(new double[] {Double.NaN, 0, 0, 1, 1, 1}); }
            catch (IllegalArgumentException expectedFailure) { invalidRejected = true; }
            if (!invalidRejected) throw new AssertionError("Invalid replacement was accepted");
            assertPairs(new SpatialIndexSnapshot(replacement).queryJava(replacement),
                    index.query(replacement), "snapshot after rejected replacement");
        } finally {
            index.close();
            index.close();
        }

        if (!index.isClosed()) throw new AssertionError("close() did not close the index");
        boolean closedRejected = false;
        try { index.query(queries); }
        catch (IllegalStateException expectedFailure) { closedRejected = true; }
        if (!closedRejected) throw new AssertionError("Query after close was accepted");

        // Verify that a stale opaque handle is rejected by Rust rather than dereferenced.
        Method nativeCreate = PersistentSpatialIndex.class.getDeclaredMethod("nativeCreate", double[].class);
        Method nativeQuery = PersistentSpatialIndex.class.getDeclaredMethod("nativeQuery", long.class, double[].class);
        Method nativeDestroy = PersistentSpatialIndex.class.getDeclaredMethod("nativeDestroy", long.class);
        nativeCreate.setAccessible(true);
        nativeQuery.setAccessible(true);
        nativeDestroy.setAccessible(true);
        long stale = (long) nativeCreate.invoke(null, (Object) entities);
        nativeDestroy.invoke(null, stale);
        boolean staleRejected = false;
        try { nativeQuery.invoke(null, stale, queries); }
        catch (java.lang.reflect.InvocationTargetException expectedFailure) {
            staleRejected = expectedFailure.getCause() instanceof IllegalStateException;
        }
        if (!staleRejected) throw new AssertionError("Stale native handle was not rejected safely");

        System.out.println("NFRC_PERSISTENT_SPATIAL_INDEX_SMOKE concurrentQueries=true replacement=true "
                + "invalidReplacementPreserved=true closeIdempotent=true staleHandleRejected=true");
        benchmarkWorkloads();
    }

    private static void benchmarkWorkloads() {
        java.util.Random random = new java.util.Random(0x4e465243L);
        benchmark("sparse", boxes(random, 12_000, 2048.0, 3.0),
                boxes(random, 384, 256.0, 48.0));
        benchmark("dense", boxes(random, 12_000, 96.0, 12.0),
                boxes(random, 384, 32.0, 48.0));
    }

    private static void benchmark(String label, double[] entities, double[] queries) {
        SpatialIndexSnapshot rebuildSnapshot = new SpatialIndexSnapshot(entities);
        long[] expected = rebuildSnapshot.queryJava(queries);
        long buildStart = System.nanoTime();
        PersistentSpatialIndex persistent = new PersistentSpatialIndex(entities);
        long buildNanos = System.nanoTime() - buildStart;
        try {
            assertPairs(expected, persistent.query(queries), label + " persistent result");
            for (int i = 0; i < 2; i++) {
                persistent.query(queries);
                rebuildSnapshot.queryNativeExperimental(queries);
            }
            int iterations = 5;
            long persistentStart = System.nanoTime();
            long persistentChecksum = 0;
            for (int i = 0; i < iterations; i++) {
                persistentChecksum += persistent.query(queries).length;
            }
            long persistentNanos = System.nanoTime() - persistentStart;
            long rebuildStart = System.nanoTime();
            long rebuildChecksum = 0;
            for (int i = 0; i < iterations; i++) {
                rebuildChecksum += rebuildSnapshot.queryNativeExperimental(queries).length;
            }
            long rebuildNanos = System.nanoTime() - rebuildStart;
            if (persistentChecksum != rebuildChecksum
                    || persistentChecksum != (long) expected.length * iterations) {
                throw new AssertionError(label + " persistent/rebuild checksum mismatch");
            }
            System.out.printf(java.util.Locale.ROOT,
                    "NFRC_PERSISTENT_SPATIAL_INDEX_BENCHMARK workload=%s entities=%d queries=%d pairs=%d "
                            + "build_ms=%.3f persistent_query_ms=%.3f rebuild_jni_ms=%.3f rebuild_over_persistent=%.3f%n",
                    label, entities.length / 6, queries.length / 6, expected.length,
                    buildNanos / 1_000_000.0, persistentNanos / 1_000_000.0,
                    rebuildNanos / 1_000_000.0, (double) rebuildNanos / persistentNanos);
        } finally {
            persistent.close();
        }
    }

    private static double[] boxes(java.util.Random random, int count, double extent, double size) {
        double[] result = new double[count * 6];
        for (int i = 0; i < count; i++) {
            int o = i * 6;
            double x = random.nextDouble() * extent * 2 - extent;
            double y = random.nextDouble() * extent * 2 - extent;
            double z = random.nextDouble() * extent * 2 - extent;
            result[o] = x; result[o + 1] = y; result[o + 2] = z;
            result[o + 3] = x + size; result[o + 4] = y + size; result[o + 5] = z + size;
        }
        return result;
    }

    private static void concurrentQueries(PersistentSpatialIndex index, double[] queries, long[] expected)
            throws Exception {
        int workers = 8;
        int iterations = 150;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?>[] futures = new Future<?>[workers];
            for (int w = 0; w < workers; w++) {
                futures[w] = pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        assertPairs(expected, index.query(queries), "parallel query");
                    }
                    return null;
                });
            }
            start.countDown();
            for (Future<?> future : futures) future.get();
        } finally {
            pool.shutdownNow();
        }
    }

    private static void assertPairs(long[] expected, long[] actual, String phase) {
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError(phase + " mismatch: expected=" + expected.length + " actual=" + actual.length);
        }
    }
}
