package gama.studios.nfrc.nativebridge;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.HashSet;
import net.minecraft.world.level.LevelAccessor;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.slf4j.Logger;

/**
 * Owns one persistent native spatial index per loaded ServerLevel.
 *
 * <p>Level load/unload events define native resource lifetime. Entity and chunk lifecycle
 * notifications mark affected levels dirty; one full snapshot refresh is coalesced at the end
 * of the tick only when a level is dirty. This is not a full per-tick world scan.</p>
 */
public final class ServerLevelSpatialIndexManager {
    private record Entry(net.minecraft.server.level.ServerLevel level, ServerLevelSpatialIndex index, IncrementalServerLevelSpatialIndex incremental) {}

    private final Map<ResourceKey<Level>, Entry> indexes = new HashMap<>();
    private final Set<net.minecraft.server.level.ServerLevel> dirtyLevels = new HashSet<>();
    private final Map<net.minecraft.server.level.ServerLevel, Map<java.util.UUID, net.minecraft.world.entity.Entity>> pendingEntityUpdates = new HashMap<>();
    private final Logger logger;
    private final boolean enabled;
    private int levelUnloadClosed;

    public ServerLevelSpatialIndexManager(Logger logger, boolean enabled) {
        this.logger = logger;
        this.enabled = enabled;
    }

    public void onLevelLoad(LevelEvent.Load event) {
        if (!enabled) return;
        if (!(event.getLevel() instanceof net.minecraft.server.level.ServerLevel level)) return;
        requireServerThread(level);

        if (!NativeBridge.isAvailable()) {
            logger.debug("Skipping native spatial index for {} because native execution is unavailable", level.dimension().location());
            return;
        }

        ResourceKey<Level> key = level.dimension();
        Entry current = indexes.get(key);
        if (current != null && current.level() == level) return;
        if (current != null) {
            current.index().close();
            current.incremental().close();
            dirtyLevels.remove(current.level());
            pendingEntityUpdates.remove(current.level());
            indexes.remove(key);
        }

        ServerLevelSpatialIndex index = new ServerLevelSpatialIndex(level);
        IncrementalServerLevelSpatialIndex incremental;
        try {
            incremental = new IncrementalServerLevelSpatialIndex(level);
        } catch (RuntimeException failure) {
            try {
                index.close();
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
        indexes.put(key, new Entry(level, index, incremental));
        logger.debug("Created native spatial index for {}", key.location());
    }


    /** Lifecycle callbacks only mark levels dirty; they never enumerate chunks or entities. */
    public void onEntityJoin(EntityJoinLevelEvent event) { markDirty(event.getLevel()); }
    public void onEntityLeave(EntityLeaveLevelEvent event) { markDirty(event.getLevel()); }

    /** Coalesces entity post-tick changes; JNI is called once per level at the server tick boundary. */
    public void onEntityTick(EntityTickEvent.Post event) {
        if (!enabled || !(event.getEntity().level() instanceof net.minecraft.server.level.ServerLevel level)) return;
        Entry entry = indexes.get(level.dimension());
        if (entry != null && entry.level() == level
                && entry.incremental().needsUpdate(event.getEntity())) {
            pendingEntityUpdates.computeIfAbsent(level, ignored -> new HashMap<>())
                    .put(event.getEntity().getUUID(), event.getEntity());
        }
    }

    /** Flushes one level's coalesced entity updates; intended for the end-of-tick boundary. */
    public void flushEntityUpdates(net.minecraft.server.level.ServerLevel level) {
        requireServerThread(level);
        Map<java.util.UUID, net.minecraft.world.entity.Entity> pending = pendingEntityUpdates.get(level);
        if (pending == null || pending.isEmpty()) return;
        Entry entry = indexes.get(level.dimension());
        if (entry == null || entry.level() != level) {
            pendingEntityUpdates.remove(level);
            return;
        }
        entry.incremental().updateEntities(pending.values());
        pendingEntityUpdates.remove(level);
    }
    public void onChunkLoad(ChunkEvent.Load event) { markDirty(event.getLevel()); }
    public void onChunkUnload(ChunkEvent.Unload event) { markDirty(event.getLevel()); }

    private void markDirty(LevelAccessor accessor) {
        if (!enabled || !(accessor instanceof net.minecraft.server.level.ServerLevel level)) return;
        requireServerThread(level);
        Entry entry = indexes.get(level.dimension());
        if (entry != null && entry.level() == level) dirtyLevels.add(level);
    }

    /** Coalesces lifecycle notifications into one end-of-tick snapshot refresh per level. */
    public void onServerTickPost(ServerTickEvent.Post event) {
        if (!enabled) return;
        requireServerThread(event.getServer());
        RuntimeException failure = null;
        for (net.minecraft.server.level.ServerLevel level : new HashSet<>(pendingEntityUpdates.keySet())) {
            try { flushEntityUpdates(level); }
            catch (RuntimeException exception) {
                if (failure == null) failure = exception; else failure.addSuppressed(exception);
            }
        }
        if (dirtyLevels.isEmpty()) {
            if (failure != null) throw failure;
            return;
        }
        Set<net.minecraft.server.level.ServerLevel> pending = new HashSet<>(dirtyLevels);
        dirtyLevels.clear();
        for (net.minecraft.server.level.ServerLevel level : pending) {
            Entry entry = indexes.get(level.dimension());
            if (entry == null || entry.level() != level) continue;
            try {
                entry.index().refresh();
                entry.incremental().refresh();
            } catch (RuntimeException exception) {
                // Keep the previous valid snapshot and retry on the next tick.
                dirtyLevels.add(level);
                if (failure == null) failure = exception;
                else failure.addSuppressed(exception);
            }
        }
        if (failure != null) logger.warn("One or more spatial snapshots could not be refreshed; retrying next tick", failure);
    }

    public void onLevelUnload(LevelEvent.Unload event) {
        if (!enabled) return;
        if (!(event.getLevel() instanceof net.minecraft.server.level.ServerLevel level)) return;
        requireServerThread(level);

        ResourceKey<Level> key = level.dimension();
        Entry current = indexes.get(key);
        if (current == null || current.level() != level) return;

        current.index().close();
        current.incremental().close();
        dirtyLevels.remove(level);
        pendingEntityUpdates.remove(level);
        indexes.remove(key);
        levelUnloadClosed++;
        logger.debug("Closed native spatial index for {}", key.location());
    }

    public void onServerStopped(ServerStoppedEvent event) {
        if (!enabled) return;
        int fallbackClosed = closeAll(event.getServer());
        int remaining = levelCount(event.getServer());
        logger.info("[NFRC-SPATIAL-MANAGER-SHUTDOWN] levelUnloadClosed={} fallbackClosed={} remaining={}",
                levelUnloadClosed, fallbackClosed, remaining);
        if (remaining != 0) {
            throw new IllegalStateException("Native spatial indexes remain after server shutdown cleanup: " + remaining);
        }
    }

    public Optional<IncrementalServerLevelSpatialIndex> incrementalIndexFor(net.minecraft.server.level.ServerLevel level) {
        requireServerThread(level);
        Entry entry = indexes.get(level.dimension());
        if (entry == null || entry.level() != level) return Optional.empty();
        return Optional.of(entry.incremental());
    }

    public Optional<ServerLevelSpatialIndex> indexFor(net.minecraft.server.level.ServerLevel level) {
        requireServerThread(level);
        Entry entry = indexes.get(level.dimension());
        if (entry == null || entry.level() != level) return Optional.empty();
        return Optional.of(entry.index());
    }

    boolean hasPendingRefresh(net.minecraft.server.level.ServerLevel level) {
        requireServerThread(level);
        return dirtyLevels.contains(level);
    }

    public int levelCount(MinecraftServer server) {
        requireServerThread(server);
        int count = 0;
        for (Entry entry : indexes.values()) {
            if (entry.level().getServer() == server) count++;
        }
        return count;
    }

    /** Closes all indexes owned by this server, retaining entries whose native close failed. */
    public int closeAll(MinecraftServer server) {
        requireServerThread(server);
        int closed = 0;
        RuntimeException failure = null;
        Iterator<Map.Entry<ResourceKey<Level>, Entry>> iterator = indexes.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<ResourceKey<Level>, Entry> mapEntry = iterator.next();
            Entry entry = mapEntry.getValue();
            if (entry.level().getServer() != server) continue;
            try {
                entry.index().close();
                entry.incremental().close();
                dirtyLevels.remove(entry.level());
                pendingEntityUpdates.remove(entry.level());
                iterator.remove();
                closed++;
            } catch (RuntimeException exception) {
                if (failure == null) failure = exception;
                else failure.addSuppressed(exception);
            }
        }
        if (failure != null) throw failure;
        return closed;
    }

    private static void requireServerThread(net.minecraft.server.level.ServerLevel level) {
        requireServerThread(level.getServer());
    }

    private static void requireServerThread(MinecraftServer server) {
        if (!server.isSameThread()) {
            throw new IllegalStateException("ServerLevel spatial index manager must be accessed on the server thread");
        }
    }
}
