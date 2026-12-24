package gama.studios.nfrc.nativebridge;

import org.slf4j.LoggerFactory;

/**
 * Process-level smoke test for the JNI bridge.
 *
 * Run in a fresh JVM because the native library path and loaded-library state
 * are fixed for the lifetime of a class loader/JVM.
 */
public final class NativeBridgeSmokeTest {
    private NativeBridgeSmokeTest() {
    }

    public static void main(String[] args) {
        boolean expectedAvailable = Boolean.getBoolean("nfrc.test.expect-native");

        NativeBridge.initialize(LoggerFactory.getLogger("NFRC-JNI-SmokeTest"));

        boolean actualAvailable = NativeBridge.isAvailable();
        if (actualAvailable != expectedAvailable) {
            throw new AssertionError(
                    "Expected native availability to be " + expectedAvailable
                            + " but was " + actualAvailable
            );
        }

        testBatchGeometryBridge();
        testDifferentialGeometry();
        System.out.println("NFRC JNI smoke test passed; native available=" + actualAvailable);
    }

    private static void testBatchGeometryBridge() {
        double[] query = {0, 0, 0, 1, 1, 1};
        double[] boxes = {
                0.25, 0.25, 0.25, 0.75, 0.75, 0.75,
                1.00, 0.00, 0.00, 2.00, 1.00, 1.00,
                -2.0, -2.0, -2.0, -1.0, -1.0, -1.0
        };
        boolean[] output = new boolean[3];
        int count = executeGeometryPath(boxes, query, output);
        if (count != 1 || !output[0] || output[1] || output[2]) {
            throw new AssertionError("Batch AABB result mismatch: count=" + count
                    + ", output=" + java.util.Arrays.toString(output));
        }
        System.out.println("NFRC batch geometry bridge passed; intersections=" + count);
    }

    private static void testDifferentialGeometry() {
        java.util.Random random = new java.util.Random(0x4e465243L);
        int count = 4096;
        double[] boxes = new double[count * 6];
        double[] query = {-20.0, -20.0, -20.0, 20.0, 20.0, 20.0};
        for (int i = 0; i < count; i++) {
            int offset = i * 6;
            double x = random.nextDouble() * 100.0 - 50.0;
            double y = random.nextDouble() * 100.0 - 50.0;
            double z = random.nextDouble() * 100.0 - 50.0;
            boxes[offset] = x;
            boxes[offset + 1] = y;
            boxes[offset + 2] = z;
            boxes[offset + 3] = x + random.nextDouble() * 5.0;
            boxes[offset + 4] = y + random.nextDouble() * 5.0;
            boxes[offset + 5] = z + random.nextDouble() * 5.0;
        }

        boolean[] reference = new boolean[count + 1];
        boolean[] actual = new boolean[count + 1];
        reference[count] = true;
        actual[count] = true;
        int expected = NativeGeometry.countAabbIntersectionsJavaReference(boxes, query, reference);
        int observed = executeGeometryPath(boxes, query, actual);
        if (expected != observed || !java.util.Arrays.equals(reference, actual)) {
            throw new AssertionError("Randomized Java/native geometry differential mismatch");
        }
        if (!actual[count]) throw new AssertionError("Geometry bridge modified output beyond the batch prefix");

        double[] touching = {1, 0, 0, 2, 1, 1};
        boolean[] touchingResult = new boolean[1];
        if (executeGeometryPath(touching, new double[]{0, 0, 0, 1, 1, 1}, touchingResult) != 0
                || touchingResult[0]) {
            throw new AssertionError("AABBs touching only at a face must not intersect");
        }

        boolean rejected = false;
        try {
            NativeGeometry.countAabbIntersections(new double[]{Double.NaN, 0, 0, 1, 1, 1}, query, new boolean[1]);
        } catch (IllegalArgumentException expectedException) {
            rejected = true;
        }
        if (!rejected) throw new AssertionError("Non-finite AABB coordinates were accepted");
        System.out.println("NFRC geometry differential test passed; boxes=" + count + " intersections=" + observed);
    }
    private static int executeGeometryPath(double[] boxes, double[] query, boolean[] output) {
        return NativeBridge.isAvailable()
                ? NativeGeometry.countAabbIntersectionsNativeExperimental(boxes, query, output)
                : NativeGeometry.countAabbIntersections(boxes, query, output);
    }

}

