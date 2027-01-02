package gama.studios.nfrc.nativebridge;

import java.util.Objects;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Mutable native spatial index keyed by stable Java-assigned entity handles.
 * All lifecycle and query operations are serialized against close; callers must
 * confine world-derived updates to the owning server thread.
 */
public final class IncrementalSpatialIndex implements AutoCloseable {
    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock();
    private long handle;

    public IncrementalSpatialIndex() {
        if (!NativeBridge.isAvailable()) throw new IllegalStateException("NFRC native bridge is unavailable");
        handle = nativeCreate();
        if (handle <= 0) throw new IllegalStateException("Native incremental index creation failed");
    }

    public void upsert(long[] keys, double[] packedBounds) {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(packedBounds, "packedBounds");
        if (packedBounds.length != Math.multiplyExact(keys.length, 6)) {
            throw new IllegalArgumentException("One packed AABB is required per key");
        }
        validate(packedBounds);
        lifecycle.readLock().lock();
        try { ensureOpen(); nativeUpsert(handle, keys.clone(), packedBounds.clone()); }
        finally { lifecycle.readLock().unlock(); }
    }

    /** Applies upserts and removals under one native write lock and one JNI crossing. */
    public int apply(long[] upsertKeys, double[] packedBounds, long[] removeKeys) {
        Objects.requireNonNull(upsertKeys, "upsertKeys");
        Objects.requireNonNull(packedBounds, "packedBounds");
        Objects.requireNonNull(removeKeys, "removeKeys");
        if (packedBounds.length != Math.multiplyExact(upsertKeys.length, 6)) {
            throw new IllegalArgumentException("One packed AABB is required per upsert key");
        }
        validate(packedBounds);
        lifecycle.readLock().lock();
        try {
            ensureOpen();
            if (upsertKeys.length == 0 && removeKeys.length == 0) return 0;
            return nativeApply(handle, upsertKeys.clone(), packedBounds.clone(), removeKeys.clone());
        } finally {
            lifecycle.readLock().unlock();
        }
    }

    public int remove(long[] keys) {
        Objects.requireNonNull(keys, "keys");
        lifecycle.readLock().lock();
        try { ensureOpen(); return nativeRemove(handle, keys.clone()); }
        finally { lifecycle.readLock().unlock(); }
    }

    /** Returns flattened pairs [queryIndex, stableKey, ...], sorted by query then key. */
    public long[] query(double[] packedQueries) {
        Objects.requireNonNull(packedQueries, "packedQueries");
        validate(packedQueries);
        lifecycle.readLock().lock();
        try { ensureOpen(); return nativeQuery(handle, packedQueries.clone()); }
        finally { lifecycle.readLock().unlock(); }
    }

    private static void validate(double[] data) {
        if (data.length % 6 != 0) throw new IllegalArgumentException("Packed AABB length must be divisible by six");
        for (int i=0;i<data.length;i+=6) {
            for (int j=0;j<6;j++) if (!Double.isFinite(data[i+j])) throw new IllegalArgumentException("AABB coordinates must be finite");
            if (data[i]>data[i+3] || data[i+1]>data[i+4] || data[i+2]>data[i+5])
                throw new IllegalArgumentException("AABB bounds are inverted");
        }
    }
    private void ensureOpen() { if (handle == 0) throw new IllegalStateException("Spatial index is closed"); }
    @Override public void close() {
        lifecycle.writeLock().lock();
        try { if (handle == 0) return; nativeDestroy(handle); handle=0; }
        finally { lifecycle.writeLock().unlock(); }
    }
    private static native long nativeCreate();
    private static native void nativeUpsert(long handle,long[] keys,double[] bounds);
    private static native int nativeRemove(long handle,long[] keys);
    private static native int nativeApply(long handle,long[] upsertKeys,double[] bounds,long[] removeKeys);
    private static native long[] nativeQuery(long handle,double[] queries);
    private static native void nativeDestroy(long handle);
}
