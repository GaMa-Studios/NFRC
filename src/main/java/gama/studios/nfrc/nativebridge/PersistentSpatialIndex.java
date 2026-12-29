package gama.studios.nfrc.nativebridge;

import java.util.Objects;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Explicitly owned native spatial index. The native side stores immutable snapshots;
 * close() is deterministic and idempotent. Concurrent queries are permitted.
 */
public final class PersistentSpatialIndex implements AutoCloseable {
    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock();
    private long handle;

    public PersistentSpatialIndex(double[] packedBounds) {
        Objects.requireNonNull(packedBounds, "packedBounds");
        validate(packedBounds, "packedBounds");
        if (!NativeBridge.isAvailable()) {
            throw new IllegalStateException("NFRC native bridge is unavailable");
        }
        long created = nativeCreate(packedBounds.clone());
        if (created == 0) throw new IllegalStateException("Native spatial index creation failed");
        handle = created;
    }

    public long[] query(double[] packedQueries) {
        Objects.requireNonNull(packedQueries, "packedQueries");
        validate(packedQueries, "packedQueries");
        lifecycle.readLock().lock();
        try {
            ensureOpen();
            return nativeQuery(handle, packedQueries);
        } finally {
            lifecycle.readLock().unlock();
        }
    }

    /** Replaces the complete snapshot in one JNI call; failed builds leave it unchanged. */
    public void replaceSnapshot(double[] packedBounds) {
        Objects.requireNonNull(packedBounds, "packedBounds");
        validate(packedBounds, "packedBounds");
        lifecycle.writeLock().lock();
        try {
            ensureOpen();
            if (!nativeReplace(handle, packedBounds.clone())) {
                throw new IllegalStateException("Native spatial index replacement failed");
            }
        } finally {
            lifecycle.writeLock().unlock();
        }
    }

    public boolean isClosed() {
        lifecycle.readLock().lock();
        try { return handle == 0; }
        finally { lifecycle.readLock().unlock(); }
    }

    @Override
    public void close() {
        lifecycle.writeLock().lock();
        try {
            if (handle == 0) return;
            long closing = handle;
            if (!nativeDestroy(closing)) {
                throw new IllegalStateException("Native spatial index handle was not registered");
            }
            handle = 0;
        } finally {
            lifecycle.writeLock().unlock();
        }
    }

    private void ensureOpen() {
        if (handle == 0) throw new IllegalStateException("Spatial index is closed");
    }

    private static void validate(double[] values, String name) {
        if (values.length % 6 != 0) {
            throw new IllegalArgumentException(name + " length must be divisible by six");
        }
        for (int i = 0; i < values.length; i += 6) {
            for (int j = 0; j < 6; j++) {
                if (!Double.isFinite(values[i + j])) {
                    throw new IllegalArgumentException(name + " coordinates must be finite");
                }
            }
            if (values[i] > values[i + 3] || values[i + 1] > values[i + 4]
                    || values[i + 2] > values[i + 5]) {
                throw new IllegalArgumentException(name + " contains inverted AABB bounds");
            }
        }
    }

    private static native long nativeCreate(double[] packedBounds);
    private static native boolean nativeReplace(long handle, double[] packedBounds);
    private static native long[] nativeQuery(long handle, double[] packedQueries);
    private static native boolean nativeDestroy(long handle);
}
