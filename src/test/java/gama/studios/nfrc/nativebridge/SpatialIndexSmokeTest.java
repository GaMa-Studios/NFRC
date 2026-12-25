package gama.studios.nfrc.nativebridge;

import java.util.Arrays;
import java.util.Random;

public final class SpatialIndexSmokeTest {
    private SpatialIndexSmokeTest() {}

    public static void main(String[] args) {
        NativeBridge.initialize(org.slf4j.LoggerFactory.getLogger("NFRC-SpatialIndexSmoke"));
        if (!NativeBridge.isAvailable()) throw new AssertionError("Native library unavailable");

        Random random = new Random(0x4e465243L);
        double[] entities = boxes(random, 12_000, 2048.0, 3.0);
        double[] queries = boxes(random, 384, 256.0, 48.0);
        SpatialIndexSnapshot snapshot = new SpatialIndexSnapshot(entities);

        long[] expected = snapshot.queryJava(queries);
        long[] actual = snapshot.queryNativeExperimental(queries);
        if (!Arrays.equals(expected, actual)) {
            int mismatch = firstMismatch(expected, actual);
            throw new AssertionError("Spatial index differential mismatch at pair " + mismatch
                    + "; java=" + expected.length + " rust=" + actual.length);
        }

        // Defensive-copy check: mutating the source array must not alter the snapshot.
        double[] original = entities.clone();
        Arrays.fill(entities, Double.NaN);
        if (!Arrays.equals(expected, snapshot.queryNativeExperimental(queries))) {
            throw new AssertionError("Snapshot changed after caller mutated its source array");
        }

        // Empty snapshot and empty query batch are valid and return no pairs.
        if (new SpatialIndexSnapshot(new double[0]).queryNativeExperimental(new double[0]).length != 0) {
            throw new AssertionError("Empty snapshot/query should return no pairs");
        }

        // Oversized entity and query exercise the safe full-scan fallback.
        double[] largeEntity = {-10_000,-10_000,-10_000,10_000,10_000,10_000};
        double[] largeQuery = {-20_000,-20_000,-20_000,20_000,20_000,20_000};
        if (!Arrays.equals(new SpatialIndexSnapshot(largeEntity).queryJava(largeQuery),
                new SpatialIndexSnapshot(largeEntity).queryNativeExperimental(largeQuery))) {
            throw new AssertionError("Oversized AABB fallback mismatch");
        }

        System.out.printf("NFRC_SPATIAL_INDEX_SMOKE entities=%d queries=%d pairs=%d defensiveCopy=true oversized=true%n",
                original.length / 6, queries.length / 6, actual.length);
        benchmark(snapshot, queries);
    }

    private static void benchmark(SpatialIndexSnapshot snapshot, double[] queries) {
        for (int i=0;i<3;i++) {
            snapshot.queryJava(queries);
            snapshot.queryNativeExperimental(queries);
        }
        int iterations=8;
        long javaStart=System.nanoTime();
        long javaChecksum=0;
        for(int i=0;i<iterations;i++) javaChecksum+=snapshot.queryJava(queries).length;
        long javaElapsed=System.nanoTime()-javaStart;
        long nativeStart=System.nanoTime();
        long nativeChecksum=0;
        for(int i=0;i<iterations;i++) nativeChecksum+=snapshot.queryNativeExperimental(queries).length;
        long nativeElapsed=System.nanoTime()-nativeStart;
        if(javaChecksum!=nativeChecksum) throw new AssertionError("Benchmark checksum mismatch");
        System.out.printf(java.util.Locale.ROOT,
                "NFRC_SPATIAL_INDEX_BENCHMARK entities=%d queries=%d pairs=%d java_ns_op=%.1f rust_jni_ns_op=%.1f java_over_native=%.3f%n",
                snapshot.size(),queries.length/6,javaChecksum/iterations,
                (double)javaElapsed/iterations,(double)nativeElapsed/iterations,
                (double)javaElapsed/nativeElapsed);
    }

    private static double[] boxes(Random random,int count,double extent,double size) {
        double[] result=new double[count*6];
        for(int i=0;i<count;i++) {
            int o=i*6;
            double x=random.nextDouble()*extent*2-extent;
            double y=random.nextDouble()*extent*2-extent;
            double z=random.nextDouble()*extent*2-extent;
            result[o]=x;result[o+1]=y;result[o+2]=z;
            result[o+3]=x+size;result[o+4]=y+size;result[o+5]=z+size;
        }
        return result;
    }

    private static int firstMismatch(long[] a,long[] b) {
        int n=Math.min(a.length,b.length);
        for(int i=0;i<n;i++) if(a[i]!=b[i]) return i;
        return n;
    }
}
