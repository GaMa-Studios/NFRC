package gama.studios.nfrc.nativebridge;

import java.util.Objects;

/**
 * Batch geometry bridge. Inputs are immutable numeric snapshots, never Minecraft objects.
 * Callers remain responsible for applying results on the owning server thread.
 */
public final class NativeGeometry {
    private NativeGeometry() {}

    /**
     * Tests packed AABBs against one query AABB using the Java implementation.
     * The JNI implementation remains experimental until it demonstrates a repeatable end-to-end win.
     * Each box is [minX,minY,minZ,maxX,maxY,maxZ].
     *
     * @return number of intersections; output[0..boxCount) receives the per-box result.
     */
    public static int countAabbIntersections(double[] boxes, double[] query, boolean[] output) {
        validateArrayShapes(boxes, query, output);
        validateCoordinates(boxes, query);
        return javaKernel(boxes, query, output);
    }

    /** Java reference implementation used for differential tests and benchmarks. */
    static int countAabbIntersectionsJavaReference(double[] boxes, double[] query, boolean[] output) {
        validateArrayShapes(boxes, query, output);
        validateCoordinates(boxes, query);
        return javaKernel(boxes, query, output);
    }

    /** End-to-end native path, including JNI array transfer and native-side allocations. */
    static int countAabbIntersectionsNativeExperimental(double[] boxes, double[] query, boolean[] output) {
        validateArrayShapes(boxes, query, output);
        if (!NativeBridge.isAvailable()) throw new IllegalStateException("Native bridge is unavailable");
        return nativeAabbIntersections(boxes, query, output);
    }

    private static void validateArrayShapes(double[] boxes, double[] query, boolean[] output) {
        Objects.requireNonNull(boxes, "boxes");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(output, "output");
        if (boxes.length % 6 != 0) throw new IllegalArgumentException("boxes length must be divisible by six");
        if (query.length != 6) throw new IllegalArgumentException("query must contain six coordinates");
        if (output.length < boxes.length / 6) throw new IllegalArgumentException("output array is too small");
    }

    private static void validateCoordinates(double[] boxes, double[] query) {
        validateBox(query, 0);
        for (int i = 0; i < boxes.length / 6; i++) validateBox(boxes, i * 6);
    }

    private static int javaKernel(double[] boxes, double[] query, boolean[] output) {
        int intersections = 0;
        for (int i = 0; i < boxes.length / 6; i++) {
            int offset = i * 6;
            boolean hit = boxes[offset + 3] > query[0] && boxes[offset] < query[3]
                    && boxes[offset + 4] > query[1] && boxes[offset + 1] < query[4]
                    && boxes[offset + 5] > query[2] && boxes[offset + 2] < query[5];
            output[i] = hit;
            if (hit) intersections++;
        }
        return intersections;
    }

    private static void validateBox(double[] values, int offset) {
        for (int i = 0; i < 6; i++) {
            if (!Double.isFinite(values[offset + i])) throw new IllegalArgumentException("AABB coordinates must be finite");
        }
        if (values[offset] > values[offset + 3]
                || values[offset + 1] > values[offset + 4]
                || values[offset + 2] > values[offset + 5]) {
            throw new IllegalArgumentException("AABB minimum coordinates must not exceed maximum coordinates");
        }
    }

    private static native int nativeAabbIntersections(double[] boxes, double[] query, boolean[] output);
}
