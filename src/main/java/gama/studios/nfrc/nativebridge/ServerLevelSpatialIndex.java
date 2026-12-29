package gama.studios.nfrc.nativebridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

/**
 * Server-thread-owned adapter between a loaded ServerLevel and the native broad-phase index.
 * Only packed numeric bounds cross JNI; entity identity remains in the Java snapshot.
 *
 * <p>The snapshot represents entities loaded at the last successful refresh. Call refresh()
 * at an explicit server-thread boundary after world changes before relying on it for current
 * candidates. This class does not change gameplay or schedule work itself.</p>
 */
public final class ServerLevelSpatialIndex implements AutoCloseable {
    public record Candidate(int queryIndex, int entityId, UUID entityUuid) {}

    private final ServerLevel level;
    private PersistentSpatialIndex nativeIndex;
    private int[] entityIds = new int[0];
    private UUID[] entityUuids = new UUID[0];
    private long generation;
    private boolean closed;

    public ServerLevelSpatialIndex(ServerLevel level) {
        this.level = Objects.requireNonNull(level, "level");
        refresh();
    }

    /** Replaces the complete index from the level's currently loaded, non-removed entities. */
    public void refresh() {
        requireServerThread();
        ensureOpen();

        List<Entity> entities = new ArrayList<>();
        for (Entity entity : level.getAllEntities()) {
            if (entity == null || entity.isRemoved() || entity.level() != level) continue;
            entities.add(entity);
        }

        double[] bounds = new double[entities.size() * 6];
        int[] nextIds = new int[entities.size()];
        UUID[] nextUuids = new UUID[entities.size()];
        for (int i = 0; i < entities.size(); i++) {
            Entity entity = entities.get(i);
            AABB box = entity.getBoundingBox();
            int offset = i * 6;
            bounds[offset] = box.minX;
            bounds[offset + 1] = box.minY;
            bounds[offset + 2] = box.minZ;
            bounds[offset + 3] = box.maxX;
            bounds[offset + 4] = box.maxY;
            bounds[offset + 5] = box.maxZ;
            nextIds[i] = entity.getId();
            nextUuids[i] = entity.getUUID();
        }

        if (nativeIndex == null) {
            nativeIndex = new PersistentSpatialIndex(bounds);
        } else {
            nativeIndex.replaceSnapshot(bounds);
        }
        entityIds = nextIds;
        entityUuids = nextUuids;
        generation++;
    }

    /** Returns broad-phase candidates mapped back to stable snapshot identities. */
    public List<Candidate> query(List<AABB> queries) {
        Objects.requireNonNull(queries, "queries");
        requireServerThread();
        ensureOpen();

        double[] packedQueries = new double[queries.size() * 6];
        for (int i = 0; i < queries.size(); i++) {
            AABB box = Objects.requireNonNull(queries.get(i), "query[" + i + "]");
            int offset = i * 6;
            packedQueries[offset] = box.minX;
            packedQueries[offset + 1] = box.minY;
            packedQueries[offset + 2] = box.minZ;
            packedQueries[offset + 3] = box.maxX;
            packedQueries[offset + 4] = box.maxY;
            packedQueries[offset + 5] = box.maxZ;
        }

        long[] pairs = nativeIndex.query(packedQueries);
        List<Candidate> result = new ArrayList<>(pairs.length);
        for (long pair : pairs) {
            int queryIndex = (int) (pair >>> 32);
            long snapshotIndex = pair & 0xffff_ffffL;
            if (snapshotIndex >= entityIds.length) {
                throw new IllegalStateException("Native spatial index returned an invalid snapshot index");
            }
            int index = (int) snapshotIndex;
            result.add(new Candidate(queryIndex, entityIds[index], entityUuids[index]));
        }
        return List.copyOf(result);
    }

    /**
     * Resolves a broad-phase candidate only if the current entity with that runtime ID
     * still has the UUID captured in the candidate snapshot.
     *
     * <p>Runtime entity IDs are reusable. UUID validation prevents a stale candidate from
     * resolving to a different entity after the original entity has been removed.</p>
     */
    public Entity resolveCandidate(Candidate candidate) {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(candidate.entityUuid(), "candidate.entityUuid");
        requireServerThread();
        ensureOpen();

        Entity entity = level.getEntity(candidate.entityId());
        if (entity == null || entity.isRemoved() || entity.level() != level
                || !candidate.entityUuid().equals(entity.getUUID())) {
            return null;
        }
        return entity;
    }

    public long generation() {
        requireServerThread();
        ensureOpen();
        return generation;
    }

    public int entityCount() {
        requireServerThread();
        ensureOpen();
        return entityIds.length;
    }

    /** Checks the current Java identity snapshot without exposing mutable backing arrays. */
    boolean containsEntity(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        requireServerThread();
        ensureOpen();
        for (UUID entityUuid : entityUuids) {
            if (uuid.equals(entityUuid)) return true;
        }
        return false;
    }

    private void requireServerThread() {
        if (!level.getServer().isSameThread()) {
            throw new IllegalStateException("ServerLevel spatial snapshots must be accessed on the server thread");
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("ServerLevel spatial index is closed");
    }

    @Override
    public void close() {
        requireServerThread();
        if (closed) return;
        if (nativeIndex != null) nativeIndex.close();
        nativeIndex = null;
        entityIds = new int[0];
        entityUuids = new UUID[0];
        closed = true;
    }
}
