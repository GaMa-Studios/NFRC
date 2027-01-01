package gama.studios.nfrc.nativebridge;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class IncrementalSpatialIndexSmokeTest {
    private IncrementalSpatialIndexSmokeTest() {}
    public static void main(String[] args) throws Exception {
        NativeBridge.initialize(org.slf4j.LoggerFactory.getLogger("NFRC-IncrementalSpatialIndexSmoke"));
        if (!NativeBridge.isAvailable()) throw new AssertionError("Native library unavailable");
        IncrementalSpatialIndex index = new IncrementalSpatialIndex();
        try {
            index.upsert(new long[]{91, 7}, new double[]{
                    0,0,0,2,2,2, 32,32,32,34,34,34
            });
            assertPairs(new long[]{0,91}, index.query(new double[]{1,1,1,3,3,3}), "initial insert");
            index.upsert(new long[]{91}, new double[]{64,64,64,66,66,66});
            assertPairs(new long[0], index.query(new double[]{1,1,1,3,3,3}), "move removes old cells");
            assertPairs(new long[]{0,91}, index.query(new double[]{63,63,63,67,67,67}), "move inserts new cells");
            if (index.remove(new long[]{91,404,7}) != 2) throw new AssertionError("Incorrect remove count");
            assertPairs(new long[0], index.query(new double[]{63,63,63,67,67,67}), "remove");

            index.upsert(new long[]{42,42}, new double[]{
                    0,0,0,1,1,1, 48,48,48,49,49,49
            });
            assertPairs(new long[]{0,42}, index.query(new double[]{47,47,47,50,50,50}), "duplicate last wins");
            boolean invalidRejected=false;
            try { index.upsert(new long[]{42,43}, new double[]{
                    100,100,100,101,101,101, Double.NaN,0,0,1,1,1
            }); } catch (IllegalArgumentException expected) { invalidRejected=true; }
            if (!invalidRejected) throw new AssertionError("Invalid upsert accepted");
            assertPairs(new long[]{0,42}, index.query(new double[]{47,47,47,50,50,50}), "invalid batch atomicity");

            if (index.apply(new long[]{55}, new double[]{80,80,80,82,82,82}, new long[]{42}) != 1) {
                throw new AssertionError("Atomic apply did not remove the requested key");
            }
            assertPairs(new long[0], index.query(new double[]{47,47,47,50,50,50}), "atomic apply removal");
            assertPairs(new long[]{0,55}, index.query(new double[]{79,79,79,83,83,83}), "atomic apply upsert");

            concurrentQueries(index);
            if (index.remove(new long[0]) != 0) throw new AssertionError("Empty remove changed count");
            index.upsert(new long[0], new double[0]);
            if (index.query(new double[0]).length != 0) throw new AssertionError("Empty query was not empty");
        } finally { index.close(); }
        index.close();
        boolean closedRejected=false;
        try { index.query(new double[0]); } catch (IllegalStateException expected) { closedRejected=true; }
        if (!closedRejected) throw new AssertionError("Closed index accepted query");
        System.out.println("NFRC_INCREMENTAL_SPATIAL_INDEX_SMOKE move=true remove=true stableKeys=true "
                + "duplicateLastWins=true invalidBatchAtomic=true atomicApply=true concurrentQueries=true emptyBatches=true close=true");
    }
    private static void concurrentQueries(IncrementalSpatialIndex index) throws Exception {
        int workers=8, iterations=100;
        ExecutorService pool=Executors.newFixedThreadPool(workers);
        CountDownLatch start=new CountDownLatch(1);
        try {
            Future<?>[] futures=new Future<?>[workers];
            for (int i=0;i<workers;i++) futures[i]=pool.submit(() -> {
                start.await();
                for (int n=0;n<iterations;n++)
                    assertPairs(new long[]{0,42}, index.query(new double[]{47,47,47,50,50,50}), "concurrent");
                return null;
            });
            start.countDown();
            for (Future<?> f:futures) f.get();
        } finally { pool.shutdownNow(); }
    }
    private static void assertPairs(long[] expected,long[] actual,String phase) {
        if (!Arrays.equals(expected,actual))
            throw new AssertionError(phase+" mismatch expected="+Arrays.toString(expected)+" actual="+Arrays.toString(actual));
    }
}
