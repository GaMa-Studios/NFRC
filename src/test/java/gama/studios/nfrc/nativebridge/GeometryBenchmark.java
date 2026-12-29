package gama.studios.nfrc.nativebridge;

import java.util.Arrays;
import java.util.Random;

/**
 * Dependency-free microbenchmark. Reports measurements but deliberately has no
 * pass/fail performance threshold: CI hardware is not a stable benchmark host.
 */
public final class GeometryBenchmark {
    private static final int[] BATCH_SIZES = {1, 8, 32, 128, 512, 2048, 8192, 32768};
    private static final int SAMPLES = 5;
    private static final int TARGET_BOX_CHECKS_PER_SAMPLE = 250_000;

    private GeometryBenchmark() {}

    public static void main(String[] args) {
        NativeBridge.initialize(org.slf4j.LoggerFactory.getLogger("NFRC-GeometryBenchmark"));
        if (!NativeBridge.isAvailable()) {
            throw new IllegalStateException("Geometry benchmark requires the native library");
        }

        System.out.println("NFRC_GEOMETRY_BENCHMARK version=1 jvm="
                + System.getProperty("java.version") + " os=" + System.getProperty("os.name"));
        System.out.println("Columns: batch_size, iterations/sample, java_ns/op, native_jni_ns/op, java_over_native");

        for (int batchSize : BATCH_SIZES) {
            double[] boxes = createBoxes(batchSize, 0x4e465243L + batchSize);
            double[] query = {-16.0, -16.0, -16.0, 16.0, 16.0, 16.0};
            boolean[] javaOutput = new boolean[batchSize];
            boolean[] nativeOutput = new boolean[batchSize];

            int javaCount = NativeGeometry.countAabbIntersectionsJavaReference(boxes, query, javaOutput);
            int nativeCount = NativeGeometry.countAabbIntersectionsNativeExperimental(boxes, query, nativeOutput);
            if (javaCount != nativeCount || !Arrays.equals(javaOutput, nativeOutput)) {
                throw new AssertionError("Differential mismatch before benchmark at batch size " + batchSize);
            }

            int iterations = Math.max(200, TARGET_BOX_CHECKS_PER_SAMPLE / batchSize);
            int warmupIterations = Math.max(1_000, Math.min(10_000, 10_000_000 / batchSize));
            run(boxes, query, javaOutput, warmupIterations, false);
            run(boxes, query, nativeOutput, warmupIterations, true);

            double[] javaSamples = new double[SAMPLES];
            double[] nativeSamples = new double[SAMPLES];
            long checksum = 0;
            for (int sample = 0; sample < SAMPLES; sample++) {
                Measurement javaMeasurement;
                Measurement nativeMeasurement;
                if ((sample & 1) == 0) {
                    javaMeasurement = run(boxes, query, javaOutput, iterations, false);
                    nativeMeasurement = run(boxes, query, nativeOutput, iterations, true);
                } else {
                    nativeMeasurement = run(boxes, query, nativeOutput, iterations, true);
                    javaMeasurement = run(boxes, query, javaOutput, iterations, false);
                }
                if (javaMeasurement.checksum != nativeMeasurement.checksum) {
                    throw new AssertionError("Benchmark checksum mismatch at batch size " + batchSize);
                }
                javaSamples[sample] = javaMeasurement.nanosecondsPerOperation;
                nativeSamples[sample] = nativeMeasurement.nanosecondsPerOperation;
                checksum ^= javaMeasurement.checksum;
            }

            double javaMedian = median(javaSamples);
            double nativeMedian = median(nativeSamples);
            System.out.printf(java.util.Locale.ROOT,
                    "NFRC_GEOMETRY_RESULT batch=%d iterations=%d java_ns_op=%.1f native_jni_ns_op=%.1f java_over_native=%.3f checksum=%d%n",
                    batchSize, iterations, javaMedian, nativeMedian, javaMedian / nativeMedian, checksum);
        }
    }

    private static Measurement run(double[] boxes, double[] query, boolean[] output, int iterations, boolean nativePath) {
        long checksum = 0;
        long start = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            int count = nativePath
                    ? NativeGeometry.countAabbIntersectionsNativeExperimental(boxes, query, output)
                    : NativeGeometry.countAabbIntersectionsJavaReference(boxes, query, output);
            checksum += count;
        }
        long elapsed = System.nanoTime() - start;
        return new Measurement((double) elapsed / iterations, checksum);
    }

    private static double[] createBoxes(int count, long seed) {
        Random random = new Random(seed);
        double[] boxes = new double[count * 6];
        for (int i = 0; i < count; i++) {
            int offset = i * 6;
            double range = i % 3 == 0 ? 16.0 : 64.0;
            double x = random.nextDouble() * range * 2.0 - range;
            double y = random.nextDouble() * range * 2.0 - range;
            double z = random.nextDouble() * range * 2.0 - range;
            boxes[offset] = x;
            boxes[offset + 1] = y;
            boxes[offset + 2] = z;
            boxes[offset + 3] = x + 0.1 + random.nextDouble() * 4.0;
            boxes[offset + 4] = y + 0.1 + random.nextDouble() * 4.0;
            boxes[offset + 5] = z + 0.1 + random.nextDouble() * 4.0;
        }
        return boxes;
    }

    private static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    private record Measurement(double nanosecondsPerOperation, long checksum) {}
}
