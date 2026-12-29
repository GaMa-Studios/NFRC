package gama.studios.nfrc.nativebridge;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.lang.reflect.Field;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.slf4j.Logger;

/** Opt-in runtime checks for per-dimension native index ownership and lifecycle behavior. */
public final class ServerLevelSpatialIndexManagerProbe {
    private ServerLevelSpatialIndexManagerProbe() {}

    public static final class PendingDimensionTransfer {
        private final ServerLevel overworld;
        private final ServerLevel nether;
        private final ServerLevelSpatialIndex overworldIndex;
        private final ServerLevelSpatialIndex netherIndex;
        private final UUID uuid;
        private final Entity sourceEntity;
        private final DimensionTransition transition;
        private final BlockPos destinationPosition;
        private final ChunkPos destinationChunk;
        private Entity movedEntity;
        private int overworldCount;
        private int netherCount;
        private long overworldGeneration;
        private long netherGeneration;
        private boolean oldLevelMarkedDirty;
        private boolean newLevelMarkedDirty;
        private boolean destinationTicketHeld;
        private int preparationTicks;
        private int verificationTicks;

        private PendingDimensionTransfer(
                ServerLevel overworld,
                ServerLevel nether,
                ServerLevelSpatialIndex overworldIndex,
                ServerLevelSpatialIndex netherIndex,
                UUID uuid,
                Entity sourceEntity,
                DimensionTransition transition,
                BlockPos destinationPosition,
                ChunkPos destinationChunk,
                boolean destinationTicketHeld) {
            this.overworld = overworld;
            this.nether = nether;
            this.overworldIndex = overworldIndex;
            this.netherIndex = netherIndex;
            this.uuid = uuid;
            this.sourceEntity = sourceEntity;
            this.transition = transition;
            this.destinationPosition = destinationPosition;
            this.destinationChunk = destinationChunk;
            this.destinationTicketHeld = destinationTicketHeld;
        }
    }

    public static PendingDimensionTransfer run(
            MinecraftServer server, ServerLevelSpatialIndexManager manager, Logger logger) {
        int expectedLevels = 0;
        Set<ServerLevelSpatialIndex> uniqueIndexes = Collections.newSetFromMap(new IdentityHashMap<>());
        for (ServerLevel level : server.getAllLevels()) {
            expectedLevels++;
            ServerLevelSpatialIndex index = manager.indexFor(level)
                    .orElseThrow(() -> new IllegalStateException("No native spatial index registered for loaded dimension " + level.dimension().location()));
            if (!uniqueIndexes.add(index)) {
                throw new IllegalStateException("Two dimensions share the same ServerLevel spatial index instance");
            }
        }
        if (manager.levelCount(server) != expectedLevels) {
            throw new IllegalStateException("Spatial index manager dimension count mismatch: expected=" + expectedLevels + " actual=" + manager.levelCount(server));
        }

        ServerLevel nether = server.getLevel(Level.NETHER);
        if (nether == null) throw new IllegalStateException("Nether ServerLevel is missing from the lifecycle test server");
        ServerLevelSpatialIndex original = manager.indexFor(nether)
                .orElseThrow(() -> new IllegalStateException("Nether spatial index is missing before unload test"));

        manager.onLevelUnload(new LevelEvent.Unload(nether));
        if (manager.indexFor(nether).isPresent()) {
            throw new IllegalStateException("Spatial index manager retained an index after LevelEvent.Unload");
        }

        manager.onLevelLoad(new LevelEvent.Load(nether));
        ServerLevelSpatialIndex replacement = manager.indexFor(nether)
                .orElseThrow(() -> new IllegalStateException("Spatial index manager did not recreate the index after LevelEvent.Load"));
        if (replacement == original) {
            throw new IllegalStateException("Spatial index manager reused the closed index after dimension reload");
        }
        if (manager.levelCount(server) != expectedLevels) {
            throw new IllegalStateException("Spatial index manager dimension count changed after unload/reload");
        }

        // Flush lifecycle notifications produced by earlier startup probes before taking the baseline.
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, server));

        ServerLevel overworld = server.overworld();
        ServerLevelSpatialIndex overworldIndex = manager.indexFor(overworld)
                .orElseThrow(() -> new IllegalStateException("Overworld spatial index is missing"));
        long beforeJoin = overworldIndex.generation();
        int beforeCount = overworldIndex.entityCount();
        Zombie lifecycleZombie = EntityType.ZOMBIE.create(overworld);
        if (lifecycleZombie == null) {
            throw new IllegalStateException("Could not create entity for lifecycle refresh probe");
        }
        BlockPos spawn = overworld.getSharedSpawnPos();
        lifecycleZombie.moveTo(spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5, 0.0F, 0.0F);
        if (!overworld.addFreshEntity(lifecycleZombie)) {
            throw new IllegalStateException("Could not add entity for lifecycle refresh probe");
        }
        boolean joinMarkedDirty = manager.hasPendingRefresh(overworld);
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, server));
        long afterJoinGeneration = overworldIndex.generation();
        int afterJoinCount = overworldIndex.entityCount();
        if (afterJoinGeneration != beforeJoin + 1 || afterJoinCount != beforeCount + 1) {
            lifecycleZombie.discard();
            throw new IllegalStateException("Entity join lifecycle mismatch: dirty=" + joinMarkedDirty
                    + " generation=" + beforeJoin + "->" + afterJoinGeneration
                    + " entities=" + beforeCount + "->" + afterJoinCount);
        }

        long beforeLeave = overworldIndex.generation();
        lifecycleZombie.discard();
        boolean leaveMarkedDirty = manager.hasPendingRefresh(overworld);
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, server));
        long afterLeaveGeneration = overworldIndex.generation();
        int afterLeaveCount = overworldIndex.entityCount();
        if (afterLeaveGeneration != beforeLeave + 1 || afterLeaveCount != beforeCount) {
            throw new IllegalStateException("Entity leave lifecycle mismatch: dirty=" + leaveMarkedDirty
                    + " generation=" + beforeLeave + "->" + afterLeaveGeneration
                    + " entities=" + beforeCount + "->" + afterLeaveCount);
        }

        ServerLevelSpatialIndex netherIndex = manager.indexFor(nether)
                .orElseThrow(() -> new IllegalStateException("Nether spatial index is missing before dimension transfer"));
        Zombie transferZombie = EntityType.ZOMBIE.create(overworld);
        if (transferZombie == null) {
            throw new IllegalStateException("Could not create entity for dimension-transfer probe");
        }
        transferZombie.moveTo(spawn.getX() + 2.5, spawn.getY(), spawn.getZ() + 0.5, 0.0F, 0.0F);
        if (!overworld.addFreshEntity(transferZombie)) {
            throw new IllegalStateException("Could not add entity for dimension-transfer probe");
        }
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, server));

        // Use a deterministic destination in the target world's shared-spawn chunk.
        BlockPos destination = nether.getSharedSpawnPos();
        ChunkPos destinationChunk = new ChunkPos(destination);
        Vec3 destinationPosition = Vec3.atBottomCenterOf(destination);
        // setChunkForced updates both ForcedChunksSavedData and the chunk ticket manager.
        // Calling ServerChunkCache.updateChunkForced directly bypasses the world's persisted
        // forced-chunk set and is not equivalent to the command/API-level operation.
        boolean destinationWasAlreadyForced = nether.getForcedChunks().contains(destinationChunk.toLong());
        if (!destinationWasAlreadyForced && !nether.setChunkForced(destinationChunk.x, destinationChunk.z, true)) {
            throw new IllegalStateException("Could not force-load destination chunk for dimension-transfer probe: " + destinationChunk);
        }
        nether.getChunkAt(destination);
        DimensionTransition transition = new DimensionTransition(
                nether, destinationPosition, Vec3.ZERO,
                transferZombie.getYRot(), transferZombie.getXRot(),
                false, DimensionTransition.PLACE_PORTAL_TICKET);

        return new PendingDimensionTransfer(
                overworld, nether, overworldIndex, netherIndex, transferZombie.getUUID(),
                transferZombie, transition, destination, destinationChunk, !destinationWasAlreadyForced);
    }

    /**
     * Called on real ServerTickEvent.Post boundaries. Vanilla may defer destination entity
     * insertion while its destination chunk/entity section is being made ready, so observe
     * the lifecycle over a bounded number of real ticks instead of assuming same-tick visibility.
     *
     * @return true when the transfer is fully visible in both world state and the native snapshot.
     */
    public static boolean verifyDimensionTransfer(
            PendingDimensionTransfer pending,
            ServerLevelSpatialIndexManager manager,
            Logger logger) {
        if (pending.movedEntity == null) {
            pending.preparationTicks++;
            if (!pending.nether.isPositionEntityTicking(pending.destinationPosition)) {
                if (pending.preparationTicks < 200) {
                    return false;
                }
                boolean ticketWasHeld = pending.destinationTicketHeld;
                String registrationState = destinationRegistrationState(pending);
                releaseDestinationTicket(pending);
                throw new IllegalStateException("Dimension-transfer destination chunk did not reach entity-ticking status: preparationTicks="
                        + pending.preparationTicks
                        + " destination=" + pending.destinationPosition
                        + " destinationTicketHeld=" + ticketWasHeld
                        + " registrationState={" + registrationState + "}");
            }

            if (pending.overworld.getEntity(pending.uuid) != pending.sourceEntity
                    || !pending.overworldIndex.containsEntity(pending.uuid)) {
                releaseDestinationTicket(pending);
                throw new IllegalStateException("Dimension-transfer source entity disappeared before destination readiness: uuid="
                        + pending.uuid + " sourceLookup=" + (pending.overworld.getEntity(pending.uuid) != null)
                        + " sourceSnapshotContains=" + pending.overworldIndex.containsEntity(pending.uuid));
            }

            pending.overworldCount = pending.overworldIndex.entityCount();
            pending.netherCount = pending.netherIndex.entityCount();
            pending.overworldGeneration = pending.overworldIndex.generation();
            pending.netherGeneration = pending.netherIndex.generation();

            Entity movedEntity;
            try {
                movedEntity = pending.sourceEntity.changeDimension(pending.transition);
            } catch (RuntimeException exception) {
                releaseDestinationTicket(pending);
                throw exception;
            }
            if (movedEntity == null || movedEntity.level() != pending.nether
                    || !pending.uuid.equals(movedEntity.getUUID())) {
                releaseDestinationTicket(pending);
                throw new IllegalStateException("Vanilla entity dimension transfer did not return the expected entity: result="
                        + movedEntity + " sourceRemoved=" + pending.sourceEntity.isRemoved()
                        + " destination=" + pending.destinationPosition);
            }

            pending.movedEntity = movedEntity;
            pending.oldLevelMarkedDirty = manager.hasPendingRefresh(pending.overworld);
            pending.newLevelMarkedDirty = manager.hasPendingRefresh(pending.nether);
            return false;
        }

        pending.verificationTicks++;
        boolean oldLookup = pending.overworld.getEntity(pending.uuid) != null;
        Entity targetLookup = pending.nether.getEntity(pending.uuid);
        boolean sourceSnapshotRemoved = !pending.overworldIndex.containsEntity(pending.uuid);
        boolean targetSnapshotContains = pending.netherIndex.containsEntity(pending.uuid);

        // Other entities may legitimately spawn/despawn during the same server tick.
        // Transfer correctness is keyed by UUID, not by a global entity-count delta.
        boolean sourceStateValid = !oldLookup && sourceSnapshotRemoved;
        if (!sourceStateValid) {
            releaseDestinationTicket(pending);
            throw new IllegalStateException("Dimension-transfer source lifecycle mismatch: tick="
                    + pending.verificationTicks
                    + " oldLookup=" + oldLookup
                    + " oldSnapshotContains=" + !sourceSnapshotRemoved
                    + " oldEntities=" + pending.overworldCount + "->" + pending.overworldIndex.entityCount()
                    + " oldGeneration=" + pending.overworldGeneration + "->" + pending.overworldIndex.generation());
        }

        if (targetLookup == null || !targetSnapshotContains) {
            if (pending.verificationTicks < 20) {
                return false;
            }
            boolean ticketWasHeld = pending.destinationTicketHeld;
            String registrationState = destinationRegistrationState(pending);
            releaseDestinationTicket(pending);
            throw new IllegalStateException("Dimension-transfer destination insertion timed out: ticks="
                    + pending.verificationTicks
                    + " returnedEntityLevel=" + pending.movedEntity.level().dimension().location()
                    + " returnedEntityRemoved=" + pending.movedEntity.isRemoved()
                    + " targetLookup=" + (targetLookup != null)
                    + " targetSnapshotContains=" + targetSnapshotContains
                    + " targetTicketHeldDuringWait=" + ticketWasHeld
                    + " registrationState={" + registrationState + "}"
                    + " newLevelMarkedDirtyAtTransfer=" + pending.newLevelMarkedDirty
                    + " newEntities=" + pending.netherCount + "->" + pending.netherIndex.entityCount()
                    + " newGeneration=" + pending.netherGeneration + "->" + pending.netherIndex.generation()
                    + " pendingNewRefresh=" + manager.hasPendingRefresh(pending.nether));
        }

        if (!pending.oldLevelMarkedDirty || !pending.newLevelMarkedDirty
                || pending.overworldIndex.generation() <= pending.overworldGeneration
                || pending.netherIndex.generation() <= pending.netherGeneration
                || targetLookup.isRemoved()
                || targetLookup.level() != pending.nether
                || pending.movedEntity.isRemoved()) {
            targetLookup.discard();
            releaseDestinationTicket(pending);
            throw new IllegalStateException("Dimension-transfer lifecycle mismatch after destination insertion: ticks="
                    + pending.verificationTicks
                    + " oldDirty=" + pending.oldLevelMarkedDirty + " newDirty=" + pending.newLevelMarkedDirty
                    + " oldGeneration=" + pending.overworldGeneration + "->" + pending.overworldIndex.generation()
                    + " newGeneration=" + pending.netherGeneration + "->" + pending.netherIndex.generation()
                    + " oldEntities=" + pending.overworldCount + "->" + pending.overworldIndex.entityCount()
                    + " newEntities=" + pending.netherCount + "->" + pending.netherIndex.entityCount()
                    + " targetLookup=true targetSnapshotContains=" + targetSnapshotContains
                    + " returnedEntityRemoved=" + pending.movedEntity.isRemoved());
        }

        targetLookup.discard();
        releaseDestinationTicket(pending);
        logger.info("[NFRC-SERVERLEVEL-SPATIAL-LIFECYCLE-TEST] joinRefresh=true leaveRefresh=true dimensionTransfer=true preparationTicks={} transferVisibilityTicks={} generationDelta={}+{}",
                pending.preparationTicks,
                pending.verificationTicks,
                pending.overworldIndex.generation() - pending.overworldGeneration,
                pending.netherIndex.generation() - pending.netherGeneration);
        logger.info("[NFRC-SERVERLEVEL-SPATIAL-MANAGER-TEST] dimensions={} isolated=true unloadReload=true",
                manager.levelCount(pending.overworld.getServer()));
        return true;
    }

    public static final class PendingChunkLifecycle {
        private final ServerLevel level;
        private final ServerLevelSpatialIndex index;
        private final ChunkPos chunk;
        private BlockPos position;
        private final AtomicInteger loadEvents = new AtomicInteger();
        private final AtomicInteger unloadEvents = new AtomicInteger();
        private final AtomicLong unloadGenerationAtEvent = new AtomicLong(-1L);
        private final AtomicLong reloadGenerationAtEvent = new AtomicLong(-1L);
        private final AtomicBoolean active = new AtomicBoolean(true);
        private boolean ticketHeld = true;
        private Entity originalEntity;
        private UUID uuid;
        private int phase;
        private int phaseTicks;
        private int unloadEventsBefore;
        private int reloadEventsBefore;
        private long generationWhenInitiallyVisible;
        private long generationWhenUnloaded;
        private long generationWhenReloaded;
        private long generationWhenDiscarded;

        private PendingChunkLifecycle(
                ServerLevel level, ServerLevelSpatialIndex index, ChunkPos chunk, BlockPos position) {
            this.level = level;
            this.index = index;
            this.chunk = chunk;
            this.position = position;
        }
    }

    /** Starts a real chunk unload/reload test; event listeners only count the exact test chunk. */
    public static PendingChunkLifecycle startChunkLifecycleProbe(
            ServerLevel level, ServerLevelSpatialIndexManager manager, Logger logger) {
        ServerLevelSpatialIndex index = manager.indexFor(level)
                .orElseThrow(() -> new IllegalStateException("Overworld spatial index is missing before chunk lifecycle probe"));

        ChunkPos candidate = new ChunkPos(64, 64);
        while (level.getForcedChunks().contains(candidate.toLong())
                || level.getChunkSource().hasChunk(candidate.x, candidate.z)) {
            candidate = new ChunkPos(candidate.x + 16, candidate.z + 16);
        }
        final ChunkPos chunk = candidate;

        int x = chunk.getMiddleBlockX();
        int z = chunk.getMiddleBlockZ();
        // Do not query the heightmap yet: that could load the chunk before the Load listener is attached.
        BlockPos position = new BlockPos(x, level.getSharedSpawnPos().getY(), z);
        PendingChunkLifecycle pending = new PendingChunkLifecycle(level, index, chunk, position);

        NeoForge.EVENT_BUS.addListener((ChunkEvent.Load event) -> {
            if (pending.active.get() && event.getLevel() == level
                    && event.getChunk().getPos().equals(chunk)) {
                pending.loadEvents.incrementAndGet();
                if (pending.unloadEvents.get() > 0) {
                    pending.reloadGenerationAtEvent.set(index.generation());
                }
            }
        });
        NeoForge.EVENT_BUS.addListener((ChunkEvent.Unload event) -> {
            if (pending.active.get() && event.getLevel() == level
                    && event.getChunk().getPos().equals(chunk)) {
                pending.unloadEvents.incrementAndGet();
                pending.unloadGenerationAtEvent.set(index.generation());
            }
        });

        if (!level.setChunkForced(chunk.x, chunk.z, true)) {
            pending.active.set(false);
            throw new IllegalStateException("Could not force-load test chunk for real unload/reload probe: " + chunk);
        }
        level.getChunkAt(position);
        logger.info("[NFRC-CHUNK-LIFECYCLE-START] chunk={} position={} forced=true", chunk, position);
        return pending;
    }

    /**
     * Advances the real chunk lifecycle probe once per server tick.
     * @return true after unload, reload, snapshot reconciliation, and cleanup all succeed.
     */
    public static boolean advanceChunkLifecycleProbe(
            PendingChunkLifecycle pending,
            ServerLevelSpatialIndexManager manager,
            Logger logger) {
        pending.phaseTicks++;
        switch (pending.phase) {
            case 0 -> {
                if (!pending.level.isPositionEntityTicking(pending.position)
                        || pending.loadEvents.get() == 0) {
                    if (pending.phaseTicks >= 200) {
                        failChunkLifecycleProbe(pending, "Initial chunk did not become entity-ticking",
                                "loadEvents=" + pending.loadEvents.get()
                                        + " chunkDebug=" + pending.level.getChunkSource().getChunkDebugData(pending.chunk));
                    }
                    return false;
                }

                int x = pending.chunk.getMiddleBlockX();
                int z = pending.chunk.getMiddleBlockZ();
                int y = Math.max(pending.level.getMinBuildHeight() + 2,
                        pending.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z));
                pending.position = new BlockPos(x, y, z);

                Entity entity = EntityType.ARMOR_STAND.create(pending.level);
                if (entity == null) {
                    failChunkLifecycleProbe(pending, "Could not create entity for chunk lifecycle probe", "");
                }
                entity.moveTo(pending.position.getX() + 0.5, pending.position.getY(),
                        pending.position.getZ() + 0.5, 0.0F, 0.0F);
                if (!pending.level.addFreshEntity(entity)) {
                    failChunkLifecycleProbe(pending, "Could not add entity to test chunk", "");
                }
                pending.originalEntity = entity;
                pending.uuid = entity.getUUID();
                pending.phase = 1;
                pending.phaseTicks = 0;
                return false;
            }
            case 1 -> {
                Entity visible = pending.level.getEntity(pending.uuid);
                if (visible == pending.originalEntity && pending.index.containsEntity(pending.uuid)) {
                    pending.generationWhenInitiallyVisible = pending.index.generation();
                    pending.unloadEventsBefore = pending.unloadEvents.get();
                    if (!pending.level.setChunkForced(pending.chunk.x, pending.chunk.z, false)) {
                        failChunkLifecycleProbe(pending, "Could not remove forced ticket to trigger chunk unload", "");
                    }
                    pending.ticketHeld = false;
                    pending.phase = 2;
                    pending.phaseTicks = 0;
                    return false;
                }
                if (pending.phaseTicks >= 20) {
                    failChunkLifecycleProbe(pending, "Entity was not visible in initial loaded chunk",
                            "lookup=" + (visible != null) + " snapshot=" + pending.index.containsEntity(pending.uuid));
                }
                return false;
            }
            case 2 -> {
                boolean unloadObserved = pending.unloadEvents.get() > pending.unloadEventsBefore;
                boolean chunkUnloaded = !pending.level.getChunkSource().hasChunk(pending.chunk.x, pending.chunk.z);
                boolean entityAbsent = pending.level.getEntity(pending.uuid) == null;
                boolean snapshotAbsent = !pending.index.containsEntity(pending.uuid);
                boolean unloadRefresh = pending.unloadGenerationAtEvent.get() >= 0
                        && pending.index.generation() > pending.unloadGenerationAtEvent.get();
                if (unloadObserved && chunkUnloaded && entityAbsent && snapshotAbsent && unloadRefresh) {
                    pending.generationWhenUnloaded = pending.index.generation();
                    pending.reloadEventsBefore = pending.loadEvents.get();
                    if (!pending.level.setChunkForced(pending.chunk.x, pending.chunk.z, true)) {
                        failChunkLifecycleProbe(pending, "Could not re-force test chunk for reload", "");
                    }
                    pending.ticketHeld = true;
                    pending.level.getChunkAt(pending.position);
                    pending.phase = 3;
                    pending.phaseTicks = 0;
                    return false;
                }
                if (pending.phaseTicks >= 200) {
                    failChunkLifecycleProbe(pending, "Real chunk unload was not fully observed",
                            "unloadEvents=" + pending.unloadEvents.get()
                                    + " chunkLoaded=" + !chunkUnloaded
                                    + " entityPresent=" + !entityAbsent
                                    + " snapshotContains=" + !snapshotAbsent
                                    + " generation=" + pending.index.generation()
                                    + " unloadGenerationAtEvent=" + pending.unloadGenerationAtEvent.get()
                                    + " chunkDebug=" + pending.level.getChunkSource().getChunkDebugData(pending.chunk));
                }
                return false;
            }
            case 3 -> {
                Entity reloaded = pending.level.getEntity(pending.uuid);
                boolean reloadObserved = pending.loadEvents.get() > pending.reloadEventsBefore;
                boolean reloadRefresh = pending.reloadGenerationAtEvent.get() >= 0
                        && pending.index.generation() > pending.reloadGenerationAtEvent.get();
                if (reloadObserved && pending.level.isPositionEntityTicking(pending.position)
                        && reloaded != null && pending.index.containsEntity(pending.uuid) && reloadRefresh) {
                    pending.generationWhenReloaded = pending.index.generation();
                    if (reloaded == pending.originalEntity) {
                        failChunkLifecycleProbe(pending, "Chunk reload reused the pre-unload entity object",
                                "uuid=" + pending.uuid);
                    }
                    reloaded.discard();
                    pending.generationWhenDiscarded = pending.index.generation();
                    pending.phase = 4;
                    pending.phaseTicks = 0;
                    return false;
                }
                if (pending.phaseTicks >= 200) {
                    failChunkLifecycleProbe(pending, "Chunk reload did not restore the saved entity",
                            "loadEvents=" + pending.loadEvents.get()
                                    + " reloadObserved=" + reloadObserved
                                    + " entityPresent=" + (reloaded != null)
                                    + " snapshotContains=" + pending.index.containsEntity(pending.uuid)
                                    + " reloadGenerationAtEvent=" + pending.reloadGenerationAtEvent.get()
                                    + " generation=" + pending.index.generation()
                                    + " chunkDebug=" + pending.level.getChunkSource().getChunkDebugData(pending.chunk));
                }
                return false;
            }
            case 4 -> {
                if (pending.level.getEntity(pending.uuid) == null
                        && !pending.index.containsEntity(pending.uuid)
                        && pending.index.generation() > pending.generationWhenDiscarded) {
                    releaseChunkLifecycleTicket(pending);
                    pending.active.set(false);
                    logger.info("[NFRC-SERVERLEVEL-CHUNK-LIFECYCLE-TEST] loadEvents={} unloadEvents={} unloadRefresh=true reloadRefresh=true sameUuid=true objectRecreated=true generationDelta={}+{}",
                            pending.loadEvents.get(), pending.unloadEvents.get(),
                            pending.generationWhenUnloaded - pending.unloadGenerationAtEvent.get(),
                            pending.generationWhenReloaded - pending.reloadGenerationAtEvent.get());
                    return true;
                }
                if (pending.phaseTicks >= 20) {
                    failChunkLifecycleProbe(pending, "Discarded reloaded entity remained in the spatial snapshot",
                            "lookup=" + (pending.level.getEntity(pending.uuid) != null)
                                    + " snapshotContains=" + pending.index.containsEntity(pending.uuid)
                                    + " generation=" + pending.index.generation()
                                    + " discardGeneration=" + pending.generationWhenDiscarded);
                }
                return false;
            }
            default -> throw new IllegalStateException("Unknown chunk lifecycle probe phase: " + pending.phase);
        }
    }

    private static void failChunkLifecycleProbe(PendingChunkLifecycle pending, String message, String details) {
        releaseChunkLifecycleTicket(pending);
        pending.active.set(false);
        Entity entity = pending.uuid == null ? null : pending.level.getEntity(pending.uuid);
        if (entity != null) entity.discard();
        throw new IllegalStateException(message + ": chunk=" + pending.chunk + " phase=" + pending.phase
                + " phaseTicks=" + pending.phaseTicks + " " + details);
    }

    private static void releaseChunkLifecycleTicket(PendingChunkLifecycle pending) {
        if (pending.ticketHeld) {
            pending.level.setChunkForced(pending.chunk.x, pending.chunk.z, false);
            pending.ticketHeld = false;
        }
    }

    /** Deterministically reuses a runtime ID and verifies UUID-based stale-candidate rejection. */
    public static void runRuntimeIdReuseProbe(
            ServerLevel level, ServerLevelSpatialIndexManager manager, Logger logger) {
        ServerLevelSpatialIndex index = manager.indexFor(level)
                .orElseThrow(() -> new IllegalStateException("Overworld spatial index is missing before runtime ID reuse probe"));
        int reusedId = Integer.MAX_VALUE - 12345;
        if (level.getEntity(reusedId) != null) {
            throw new IllegalStateException("Chosen runtime entity ID is already in use: " + reusedId);
        }

        BlockPos spawn = level.getSharedSpawnPos();
        Entity first = EntityType.ARMOR_STAND.create(level);
        if (first == null) throw new IllegalStateException("Could not create first entity for runtime ID reuse probe");
        first.moveTo(spawn.getX() + 4.5, spawn.getY(), spawn.getZ() + 0.5, 0.0F, 0.0F);
        first.setId(reusedId);
        if (!level.addFreshEntity(first)) {
            throw new IllegalStateException("Could not add first entity with controlled runtime ID " + reusedId);
        }
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, level.getServer()));

        ServerLevelSpatialIndex.Candidate staleCandidate = index.query(java.util.List.of(first.getBoundingBox()))
                .stream()
                .filter(candidate -> first.getUUID().equals(candidate.entityUuid()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("First entity was not indexed before runtime ID reuse"));
        if (staleCandidate.entityId() != reusedId || index.resolveCandidate(staleCandidate) != first) {
            throw new IllegalStateException("First runtime ID candidate did not resolve to its original entity");
        }
        UUID firstUuid = first.getUUID();

        first.discard();
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, level.getServer()));
        if (level.getEntity(reusedId) != null || index.containsEntity(firstUuid)) {
            throw new IllegalStateException("First entity was not fully removed before runtime ID reuse");
        }

        Entity second = EntityType.ARMOR_STAND.create(level);
        if (second == null) throw new IllegalStateException("Could not create replacement entity for runtime ID reuse probe");
        second.moveTo(spawn.getX() + 4.5, spawn.getY(), spawn.getZ() + 0.5, 0.0F, 0.0F);
        second.setId(reusedId);
        if (!level.addFreshEntity(second)) {
            throw new IllegalStateException("Could not add replacement entity with reused runtime ID " + reusedId);
        }
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, level.getServer()));

        if (level.getEntity(reusedId) != second || firstUuid.equals(second.getUUID())) {
            second.discard();
            throw new IllegalStateException("Runtime ID was not reused by a distinct entity identity");
        }
        ServerLevelSpatialIndex.Candidate currentCandidate = index.query(java.util.List.of(second.getBoundingBox()))
                .stream()
                .filter(candidate -> second.getUUID().equals(candidate.entityUuid()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Replacement entity was not indexed after runtime ID reuse"));

        if (currentCandidate.entityId() != reusedId || index.resolveCandidate(staleCandidate) != null
                || index.resolveCandidate(currentCandidate) != second) {
            second.discard();
            throw new IllegalStateException("UUID guard failed for stale/current runtime ID candidates: staleResolved="
                    + (index.resolveCandidate(staleCandidate) != null)
                    + " currentResolved=" + (index.resolveCandidate(currentCandidate) != null));
        }

        UUID secondUuid = second.getUUID();
        second.discard();
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, level.getServer()));
        if (level.getEntity(reusedId) != null || index.containsEntity(secondUuid)) {
            throw new IllegalStateException("Replacement entity remained after runtime ID reuse cleanup");
        }

        logger.info("[NFRC-SERVERLEVEL-RUNTIME-ID-REUSE-TEST] reusedId={} sameRuntimeId=true differentUuid=true staleCandidateRejected=true currentCandidateResolved=true",
                reusedId);
    }

    private static String destinationRegistrationState(PendingDimensionTransfer pending) {
        try {
            Field field = ServerLevel.class.getDeclaredField("entityManager");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            PersistentEntitySectionManager<Entity> entityManager =
                    (PersistentEntitySectionManager<Entity>) field.get(pending.nether);
            boolean uuidRegistered = entityManager.isLoaded(pending.uuid);
            boolean entitySectionTicking = entityManager.canPositionTick(pending.destinationChunk);
            boolean chunkLoaded = pending.nether.getChunkSource().hasChunk(
                    pending.destinationChunk.x, pending.destinationChunk.z);
            boolean forcedChunkRecorded = pending.nether.getForcedChunks().contains(
                    pending.destinationChunk.toLong());
            boolean positionTicking = pending.nether.getChunkSource().isPositionTicking(
                    pending.destinationChunk.toLong());
            String chunkDebug = pending.nether.getChunkSource().getChunkDebugData(
                    pending.destinationChunk).replace("\n", "|");
            Field visibilityField = entityManager.getClass().getDeclaredField("chunkVisibility");
            visibilityField.setAccessible(true);
            Object visibilityMap = visibilityField.get(entityManager);
            Object visibility = visibilityMap.getClass()
                    .getMethod("get", long.class)
                    .invoke(visibilityMap, pending.destinationChunk.toLong());
            return "uuidRegistered=" + uuidRegistered
                    + ",entitySectionTicking=" + entitySectionTicking
                    + ",visibility=" + visibility
                    + ",chunkLoaded=" + chunkLoaded
                    + ",forcedChunkRecorded=" + forcedChunkRecorded
                    + ",positionTicking=" + positionTicking
                    + ",chunkDebug=" + chunkDebug;
        } catch (ReflectiveOperationException exception) {
            return "inspectionFailed=" + exception.getClass().getSimpleName() + ":" + exception.getMessage();
        }
    }

    private static void releaseDestinationTicket(PendingDimensionTransfer pending) {
        if (!pending.destinationTicketHeld) return;
        pending.nether.setChunkForced(
                pending.destinationChunk.x, pending.destinationChunk.z, false);
        pending.destinationTicketHeld = false;
    }
}
