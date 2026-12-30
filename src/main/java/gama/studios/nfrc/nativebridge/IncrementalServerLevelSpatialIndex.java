package gama.studios.nfrc.nativebridge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

/**
 * Server-thread adapter that incrementally mirrors a ServerLevel into the mutable Rust index.
 * UUIDs are the durable Java identity; monotonically allocated native keys never reuse runtime IDs.
 */
public final class IncrementalServerLevelSpatialIndex implements AutoCloseable {
    public record Candidate(int queryIndex, long stableKey, int entityId, UUID entityUuid) {}

    private record Tracked(long key, int entityId, UUID uuid, double minX, double minY,
                           double minZ, double maxX, double maxY, double maxZ) {
        boolean sameBounds(AABB box) {
            return Double.doubleToLongBits(minX) == Double.doubleToLongBits(box.minX)
                    && Double.doubleToLongBits(minY) == Double.doubleToLongBits(box.minY)
                    && Double.doubleToLongBits(minZ) == Double.doubleToLongBits(box.minZ)
                    && Double.doubleToLongBits(maxX) == Double.doubleToLongBits(box.maxX)
                    && Double.doubleToLongBits(maxY) == Double.doubleToLongBits(box.maxY)
                    && Double.doubleToLongBits(maxZ) == Double.doubleToLongBits(box.maxZ);
        }
    }

    private final ServerLevel level;
    private final IncrementalSpatialIndex nativeIndex;
    private Map<UUID, Tracked> tracked = new HashMap<>();
    private Map<Long, Tracked> trackedByKey = new HashMap<>();
    private long nextKey = 1;
    private long generation;
    private boolean closed;

    public IncrementalServerLevelSpatialIndex(ServerLevel level) {
        this.level = Objects.requireNonNull(level, "level");
        requireServerThread();
        nativeIndex = new IncrementalSpatialIndex();
        refresh();
    }

    /** Scans the loaded entity set, but sends only changed bounds and removed keys to Rust. */
    public void refresh() {
        requireServerThread();
        ensureOpen();

        Map<UUID, Tracked> next = new HashMap<>();
        List<Long> upsertKeys = new ArrayList<>();
        List<Double> packedBounds = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();

        for (Entity entity : level.getAllEntities()) {
            if (entity == null || entity.isRemoved() || entity.level() != level) continue;
            UUID uuid = entity.getUUID();
            if (!seen.add(uuid)) throw new IllegalStateException("Duplicate entity UUID in ServerLevel: " + uuid);
            AABB box = entity.getBoundingBox();
            Tracked previous = tracked.get(uuid);
            long key;
            if (previous == null) {
                key = allocateKey();
            } else {
                key = previous.key();
            }
            Tracked current = new Tracked(key, entity.getId(), uuid,
                    box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
            next.put(uuid, current);
            if (previous == null || !previous.sameBounds(box)) {
                upsertKeys.add(key);
                packedBounds.add(box.minX);
                packedBounds.add(box.minY);
                packedBounds.add(box.minZ);
                packedBounds.add(box.maxX);
                packedBounds.add(box.maxY);
                packedBounds.add(box.maxZ);
            }
        }

        long[] keys = new long[upsertKeys.size()];
        double[] bounds = new double[packedBounds.size()];
        for (int i = 0; i < keys.length; i++) keys[i] = upsertKeys.get(i);
        for (int i = 0; i < bounds.length; i++) bounds[i] = packedBounds.get(i);
        long[] removed = tracked.values().stream()
                .filter(old -> !next.containsKey(old.uuid()))
                .mapToLong(Tracked::key).toArray();

        // Each native batch is atomic. Repeating an upsert/removal after a later failure is safe.
        if (keys.length != 0) nativeIndex.upsert(keys, bounds);
        if (removed.length != 0) nativeIndex.remove(removed);
        tracked = next;
        Map<Long, Tracked> nextByKey = new HashMap<>();
        for (Tracked value : next.values()) nextByKey.put(value.key(), value);
        trackedByKey = nextByKey;
        generation++;
    }

    /** Applies one post-tick entity update without scanning the rest of the world. */
    public void updateEntity(Entity entity) {
        Objects.requireNonNull(entity, "entity");
        requireServerThread();
        ensureOpen();
        UUID uuid = entity.getUUID();
        Tracked previous = tracked.get(uuid);
        if (entity.isRemoved() || entity.level() != level) {
            if (previous != null) {
                nativeIndex.remove(new long[] { previous.key() });
                Map<UUID, Tracked> next = new HashMap<>(tracked);
                next.remove(uuid);
                tracked = next;
                Map<Long, Tracked> nextByKey = new HashMap<>(trackedByKey);
                nextByKey.remove(previous.key());
                trackedByKey = nextByKey;
                generation++;
            }
            return;
        }
        AABB box = entity.getBoundingBox();
        if (previous != null && previous.sameBounds(box) && previous.entityId() == entity.getId()) return;
        long key = previous == null ? allocateKey() : previous.key();
        nativeIndex.upsert(new long[] { key }, new double[] {
                box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ
        });
        Map<UUID, Tracked> next = new HashMap<>(tracked);
        next.put(uuid, new Tracked(key, entity.getId(), uuid,
                box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ));
        tracked = next;
        Map<Long, Tracked> nextByKey = new HashMap<>(trackedByKey);
        nextByKey.put(key, next.get(uuid));
        trackedByKey = nextByKey;
        generation++;
    }

    private long allocateKey() {
        if (nextKey <= 0 || nextKey == Long.MAX_VALUE) {
            throw new IllegalStateException("Incremental spatial stable-key space exhausted");
        }
        return nextKey++;
    }

    public List<Candidate> query(List<AABB> queries) {
        Objects.requireNonNull(queries, "queries");
        requireServerThread();
        ensureOpen();
        double[] packed = new double[queries.size() * 6];
        for (int i = 0; i < queries.size(); i++) {
            AABB box = Objects.requireNonNull(queries.get(i), "query[" + i + "]");
            int o = i * 6;
            packed[o] = box.minX; packed[o + 1] = box.minY; packed[o + 2] = box.minZ;
            packed[o + 3] = box.maxX; packed[o + 4] = box.maxY; packed[o + 5] = box.maxZ;
        }
        long[] pairs = nativeIndex.query(packed);
        if ((pairs.length & 1) != 0) {
            throw new IllegalStateException("Native spatial query returned a malformed pair array");
        }
        List<Candidate> result = new ArrayList<>(pairs.length / 2);
        for (int i = 0; i < pairs.length; i += 2) {
            int queryIndex = Math.toIntExact(pairs[i]);
            if (queryIndex < 0 || queryIndex >= queries.size()) {
                throw new IllegalStateException("Native spatial query returned an invalid query index");
            }
            long key = pairs[i + 1];
            Tracked match = trackedByKey.get(key);
            if (match == null) throw new IllegalStateException("Native index returned unknown stable key " + key);
            result.add(new Candidate(queryIndex, key, match.entityId(), match.uuid()));
        }
        return List.copyOf(result);
    }

    public int entityCount() { requireServerThread(); ensureOpen(); return tracked.size(); }
    public long generation() { requireServerThread(); ensureOpen(); return generation; }
    boolean containsEntity(UUID uuid) { requireServerThread(); ensureOpen(); return tracked.containsKey(uuid); }

    private void requireServerThread() {
        if (!level.getServer().isSameThread()) {
            throw new IllegalStateException("Incremental ServerLevel spatial index must be accessed on the server thread");
        }
    }
    private void ensureOpen() { if (closed) throw new IllegalStateException("Incremental spatial index is closed"); }

    @Override public void close() {
        requireServerThread();
        if (closed) return;
        nativeIndex.close();
        tracked.clear();
        trackedByKey.clear();
        closed = true;
    }
}
