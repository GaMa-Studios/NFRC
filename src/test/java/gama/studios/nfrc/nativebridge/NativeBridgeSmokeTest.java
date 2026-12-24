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
        int count = NativeGeometry.countAabbIntersections(boxes, query, output);
        if (count != 1 || !output[0] || output[1] || output[2]) {
            throw new AssertionError("Batch AABB result mismatch: count=" + count
                    + ", output=" + java.util.Arrays.toString(output));
        }
        System.out.println("NFRC batch geometry bridge passed; intersections=" + count);
    }
}

