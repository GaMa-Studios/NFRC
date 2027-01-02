package gama.studios.nfrc.nativebridge;

import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import java.lang.reflect.Field;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.DimensionTransition;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.slf4j.Logger;

/** Opt-in runtime checks for per-dimension native index ownership and lifecycle behavior. */
public final class ServerLevelSpatialIndexManagerProbe {
    private static volatile UUID observedTransferUuid;
    private static final TicketType<ChunkPos> ENTITY_SECTION_PROBE_TICKET =
            TicketType.create("nfrc_entity_section_probe", Comparator.comparingLong(ChunkPos::toLong));

    private ServerLevelSpatialIndexManagerProbe() {}

    public static void observeEntityJoin(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent event, Logger logger) {
        UUID expected = observedTransferUuid;
        if (expected != null && expected.equals(event.getEntity().getUUID())) {
            logger.info("[NFRC-DIMENSION-ENTITY-JOIN] uuid={} level={} canceled={} removed={}",
                    expected, event.getLevel().dimension().location(), event.isCanceled(), event.getEntity().isRemoved());
        }
    }

    /**
     * Keeps the destination chunk at FULL status and gives the persistent entity-section
     * manager real server ticks to finish loading its entity data before teleport begins.
     */
    public static boolean prepareTransferTarget(MinecraftServer server, Logger logger) {
        ServerLevel nether = server.getLevel(Level.NETHER);
        if (nether == null) throw new IllegalStateException("Nether ServerLevel is missing from the lifecycle test server");
        BlockPos targetSpawn = nether.getSharedSpawnPos();
        ChunkPos targetChunk = new ChunkPos(targetSpawn);
        nether.getChunkSource().addRegionTicket(ENTITY_SECTION_PROBE_TICKET, targetChunk, 2, targetChunk, true);
        nether.getChunkAt(targetSpawn);
        boolean chunkLoaded = nether.hasChunkAt(targetSpawn);
        boolean entitiesLoaded = nether.areEntitiesLoaded(targetChunk.toLong());
        logger.info("[NFRC-DIMENSION-TARGET-READINESS] stage=prepare chunk={} chunkLoaded={} entitiesLoaded={} loadedChunks={}",
                targetChunk, chunkLoaded, entitiesLoaded, nether.getChunkSource().getLoadedChunksCount());
        return chunkLoaded && entitiesLoaded;
    }

    public static void releaseTransferTargetTicket(MinecraftServer server) {
        ServerLevel nether = server.getLevel(Level.NETHER);
        if (nether == null) return;
        ChunkPos targetChunk = new ChunkPos(nether.getSharedSpawnPos());
        nether.getChunkSource().removeRegionTicket(ENTITY_SECTION_PROBE_TICKET, targetChunk, 2, targetChunk);
    }

    private static boolean isKnownUuid(ServerLevel level, UUID uuid) {
        try {
            Field managerField = ServerLevel.class.getDeclaredField("entityManager");
            managerField.setAccessible(true);
            Object entityManager = managerField.get(level);
            Field knownUuidsField = entityManager.getClass().getDeclaredField("knownUuids");
            knownUuidsField.setAccessible(true);
            return ((Set<?>) knownUuidsField.get(entityManager)).contains(uuid);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Could not inspect target entity manager UUID registry", exception);
        }
    }

    public static final class PendingDimensionTransfer {
        private final ServerLevel overworld;
        private final ServerLevel nether;
        private final ServerLevelSpatialIndex overworldIndex;
        private final ServerLevelSpatialIndex netherIndex;
        private final UUID uuid;
        private final Entity movedEntity;
        private final int overworldCount;
        private final int netherCount;
        private final long overworldGeneration;
        private final long netherGeneration;
        private final boolean oldLevelMarkedDirty;
        private final boolean newLevelMarkedDirty;
        private int verificationTicks;

        private PendingDimensionTransfer(
                ServerLevel overworld,
                ServerLevel nether,
                ServerLevelSpatialIndex overworldIndex,
                ServerLevelSpatialIndex netherIndex,
                UUID uuid,
                Entity movedEntity,
                int overworldCount,
                int netherCount,
                long overworldGeneration,
                long netherGeneration,
                boolean oldLevelMarkedDirty,
                boolean newLevelMarkedDirty) {
            this.overworld = overworld;
            this.nether = nether;
            this.overworldIndex = overworldIndex;
            this.netherIndex = netherIndex;
            this.uuid = uuid;
            this.movedEntity = movedEntity;
            this.overworldCount = overworldCount;
            this.netherCount = netherCount;
            this.overworldGeneration = overworldGeneration;
            this.netherGeneration = netherGeneration;
            this.oldLevelMarkedDirty = oldLevelMarkedDirty;
            this.newLevelMarkedDirty = newLevelMarkedDirty;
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
        boolean joinVisible = overworldIndex.containsEntity(lifecycleZombie.getUUID());
        IncrementalServerLevelSpatialIndex incremental = manager.incrementalIndexFor(overworld)
                .orElseThrow(() -> new IllegalStateException("Overworld incremental index is missing"));
        boolean incrementalJoinVisible = incremental.containsEntity(lifecycleZombie.getUUID());
        if (incremental.needsUpdate(lifecycleZombie)) {
            throw new IllegalStateException("Unchanged entity was marked dirty immediately after snapshot insertion");
        }
        long beforeNoopTickGeneration = incremental.generation();
        manager.onEntityTick(new EntityTickEvent.Post(lifecycleZombie));
        manager.flushEntityUpdates(overworld);
        if (incremental.generation() != beforeNoopTickGeneration) {
            throw new IllegalStateException("Unchanged entity tick caused a native spatial update: generation="
                    + beforeNoopTickGeneration + "->" + incremental.generation());
        }
        if (afterJoinGeneration != beforeJoin + 1 || !joinVisible || !incrementalJoinVisible) {
            lifecycleZombie.discard();
            throw new IllegalStateException("Entity join lifecycle mismatch: dirty=" + joinMarkedDirty
                    + " generation=" + beforeJoin + "->" + afterJoinGeneration
                    + " snapshotVisible=" + joinVisible + " incrementalVisible=" + incrementalJoinVisible
                    + " entities=" + overworldIndex.entityCount());
        }

        UUID lifecycleUuid = lifecycleZombie.getUUID();
        long stableKeyBeforeMove = incremental.query(java.util.List.of(lifecycleZombie.getBoundingBox().inflate(0.25)))
                .stream().filter(candidate -> lifecycleUuid.equals(candidate.entityUuid()))
                .mapToLong(IncrementalServerLevelSpatialIndex.Candidate::stableKey).findFirst()
                .orElseThrow(() -> new IllegalStateException("Incremental index query missed joined entity"));
        lifecycleZombie.moveTo(spawn.getX() + 24.5, spawn.getY(), spawn.getZ() + 0.5, 0.0F, 0.0F);
        if (!incremental.needsUpdate(lifecycleZombie)) {
            throw new IllegalStateException("Moved entity was not marked dirty by its changed AABB");
        }
        manager.onEntityTick(new EntityTickEvent.Post(lifecycleZombie));
        manager.flushEntityUpdates(overworld);
        if (incremental.needsUpdate(lifecycleZombie)) {
            throw new IllegalStateException("Entity remained dirty after its update batch was applied");
        }
        AABB movedBounds = lifecycleZombie.getBoundingBox().inflate(0.25);
        boolean oldBoundsStillHit = incremental.query(java.util.List.of(
                new AABB(spawn.getX() - 1, spawn.getY() - 1, spawn.getZ() - 1,
                        spawn.getX() + 2, spawn.getY() + 3, spawn.getZ() + 2)))
                .stream().anyMatch(candidate -> lifecycleUuid.equals(candidate.entityUuid()));
        long stableKeyAfterMove = incremental.query(java.util.List.of(movedBounds)).stream()
                .filter(candidate -> lifecycleUuid.equals(candidate.entityUuid()))
                .mapToLong(IncrementalServerLevelSpatialIndex.Candidate::stableKey).findFirst().orElse(-1);
        if (oldBoundsStillHit || stableKeyBeforeMove != stableKeyAfterMove) {
            lifecycleZombie.discard();
            throw new IllegalStateException("Incremental movement update mismatch: oldBoundsStillHit="
                    + !oldBoundsStillHit + " stableKey=" + stableKeyBeforeMove + "->" + stableKeyAfterMove);
        }

        long beforeLeave = overworldIndex.generation();
        lifecycleZombie.discard();
        if (!incremental.needsUpdate(lifecycleZombie)) {
            throw new IllegalStateException("Removed entity was not marked dirty for removal");
        }
        boolean leaveMarkedDirty = manager.hasPendingRefresh(overworld);
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, server));
        long afterLeaveGeneration = overworldIndex.generation();
        boolean leaveStillVisible = overworldIndex.containsEntity(lifecycleUuid);
        boolean incrementalLeaveVisible = incremental.containsEntity(lifecycleUuid);
        if (afterLeaveGeneration != beforeLeave + 1 || leaveStillVisible || incrementalLeaveVisible) {
            throw new IllegalStateException("Entity leave lifecycle mismatch: dirty=" + leaveMarkedDirty
                    + " generation=" + beforeLeave + "->" + afterLeaveGeneration
                    + " snapshotVisible=" + leaveStillVisible + " incrementalVisible=" + incrementalLeaveVisible
                    + " entities=" + overworldIndex.entityCount());
        }
        logger.info("[NFRC-INCREMENTAL-SPATIAL-LIFECYCLE-TEST] join=true move=true remove=true stableKeyPreserved=true");

        // A non-player entity transfer does not synchronously wait for an unloaded target
        // entity section. Prepare a real FULL target chunk before testing membership callbacks.
        BlockPos targetSpawn = nether.getSharedSpawnPos();
        nether.getChunkAt(targetSpawn);
        if (!nether.hasChunkAt(targetSpawn)) {
            throw new IllegalStateException("Nether target chunk did not reach a loaded state before transfer");
        }
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, server));
        boolean targetReadyBeforeTransfer = prepareTransferTarget(server, logger);
        logger.info("[NFRC-DIMENSION-TARGET-READINESS] stage=after-lifecycle-refresh ready={} chunk={} entitiesLoaded={}",
                targetReadyBeforeTransfer, new ChunkPos(targetSpawn),
                nether.areEntitiesLoaded(new ChunkPos(targetSpawn).toLong()));
        if (!targetReadyBeforeTransfer) {
            throw new IllegalStateException("Destination entity section lost readiness during lifecycle probe before transfer");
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

        int destinationX = targetSpawn.getX();
        int destinationZ = targetSpawn.getZ();
        int destinationY = nether.getHeight(
                Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, destinationX, destinationZ);
        destinationY = Math.max(nether.getMinBuildHeight() + 1,
                Math.min(nether.getMaxBuildHeight() - 2, destinationY));
        Vec3 destination = new Vec3(destinationX + 0.5, destinationY, destinationZ + 0.5);
        logger.info("[NFRC-DIMENSION-TARGET-PROBE] targetSpawn={} destination={} minBuildY={} maxBuildY={} targetChunkLoaded={} targetEntitiesLoaded={} targetKnownUuidBefore={} destinationBlock={} floorBlock={} sourcePosition={} sourceCanChangeDimensions={} sourceCanUsePortal={} sourcePassenger={}",
                targetSpawn, destination, nether.getMinBuildHeight(), nether.getMaxBuildHeight(),
                nether.hasChunkAt(BlockPos.containing(destination)),
                nether.areEntitiesLoaded(new ChunkPos(targetSpawn).toLong()),
                isKnownUuid(nether, transferZombie.getUUID()),
                nether.getBlockState(BlockPos.containing(destination)),
                nether.getBlockState(BlockPos.containing(destination).below()),
                transferZombie.position(),
                transferZombie.canChangeDimensions(overworld, nether),
                transferZombie.canUsePortal(false), transferZombie.isPassenger());

        // Use the vanilla transition pipeline with an explicitly prepared, loaded destination.
        // This isolates entity-section insertion and lifecycle notifications from async chunk IO.
        DimensionTransition transition = new DimensionTransition(
                nether, destination, transferZombie.getDeltaMovement(),
                transferZombie.getYRot(), transferZombie.getXRot(), false,
                DimensionTransition.PLACE_PORTAL_TICKET);

        UUID transferUuid = transferZombie.getUUID();
        int overworldBeforeTransfer = overworldIndex.entityCount();
        int netherBeforeTransfer = netherIndex.entityCount();
        long overworldGenerationBeforeTransfer = overworldIndex.generation();
        long netherGenerationBeforeTransfer = netherIndex.generation();

        boolean targetReadyImmediatelyBeforeTransfer = nether.areEntitiesLoaded(new ChunkPos(targetSpawn).toLong());
        logger.info("[NFRC-DIMENSION-TARGET-READINESS] stage=immediately-before-transfer ready={} chunkLoaded={}",
                targetReadyImmediatelyBeforeTransfer, nether.hasChunkAt(BlockPos.containing(destination)));
        if (!targetReadyImmediatelyBeforeTransfer) {
            throw new IllegalStateException("Destination entity section is not ready immediately before changeDimension");
        }

        observedTransferUuid = transferUuid;
        Entity movedEntity;
        try {
            movedEntity = transferZombie.changeDimension(transition);
        } finally {
            observedTransferUuid = null;
        }
        if (movedEntity == null || movedEntity.level() != nether
                || !transferUuid.equals(movedEntity.getUUID())) {
            throw new IllegalStateException("Vanilla entity dimension transfer did not return the expected entity: result="
                    + movedEntity + " sourceRemoved=" + transferZombie.isRemoved()
                    + " destination=" + transition.pos());
        }

        boolean oldLevelMarkedDirty = manager.hasPendingRefresh(overworld);
        boolean newLevelMarkedDirty = manager.hasPendingRefresh(nether);
        logger.info("[NFRC-DIMENSION-TRANSFER-DIAGNOSTIC] phase=immediate uuid={} runtimeId={} returnedLevel={} removed={} position={} sameInstance={} returnedRemoved={} sourceRemoved={} sourceLevel={} targetRuntimeLookup={} targetLookup={} targetAllEntities={} targetEntitiesLoaded={} targetKnownUuidAfter={} sourceLookup={} sourceAllEntities={} oldDirty={} newDirty={}",
                transferUuid, movedEntity.getId(), movedEntity.level().dimension().location(),
                movedEntity.isRemoved(), movedEntity.position(), movedEntity == transferZombie,
                movedEntity.isRemoved(), transferZombie.isRemoved(), transferZombie.level().dimension().location(),
                nether.getEntity(movedEntity.getId()) != null,
                nether.getEntity(transferUuid) != null, containsUuid(nether, transferUuid),
                nether.areEntitiesLoaded(new ChunkPos(targetSpawn).toLong()), isKnownUuid(nether, transferUuid),
                overworld.getEntity(transferUuid) != null, containsUuid(overworld, transferUuid),
                oldLevelMarkedDirty, newLevelMarkedDirty);
        return new PendingDimensionTransfer(
                overworld, nether, overworldIndex, netherIndex, transferUuid, movedEntity,
                overworldBeforeTransfer, netherBeforeTransfer,
                overworldGenerationBeforeTransfer, netherGenerationBeforeTransfer,
                oldLevelMarkedDirty, newLevelMarkedDirty);
    }

    private static boolean containsUuid(ServerLevel level, UUID uuid) {
        for (Entity entity : level.getAllEntities()) {
            if (uuid.equals(entity.getUUID())) return true;
        }
        return false;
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
        pending.verificationTicks++;
        boolean oldLookup = pending.overworld.getEntity(pending.uuid) != null;
        Entity targetLookup = pending.nether.getEntity(pending.uuid);
        boolean sourceSnapshotRemoved = !pending.overworldIndex.containsEntity(pending.uuid);
        boolean targetSnapshotContains = pending.netherIndex.containsEntity(pending.uuid);

        // Other entities may legitimately spawn/despawn during the same server tick.
        // Transfer correctness is keyed by UUID, not by a global entity-count delta.
        IncrementalServerLevelSpatialIndex oldIncremental = manager.incrementalIndexFor(pending.overworld)
                .orElseThrow(() -> new IllegalStateException("Source incremental spatial index is missing"));
        IncrementalServerLevelSpatialIndex newIncremental = manager.incrementalIndexFor(pending.nether)
                .orElseThrow(() -> new IllegalStateException("Destination incremental spatial index is missing"));
        boolean sourceIncrementalRemoved = !oldIncremental.containsEntity(pending.uuid);
        boolean targetIncrementalContains = newIncremental.containsEntity(pending.uuid);
        boolean sourceStateValid = !oldLookup && sourceSnapshotRemoved && sourceIncrementalRemoved;
        if (!sourceStateValid) {
            throw new IllegalStateException("Dimension-transfer source lifecycle mismatch: tick="
                    + pending.verificationTicks
                    + " oldLookup=" + oldLookup
                    + " oldSnapshotContains=" + !sourceSnapshotRemoved
                    + " oldIncrementalContains=" + !sourceIncrementalRemoved
                    + " oldEntities=" + pending.overworldCount + "->" + pending.overworldIndex.entityCount()
                    + " oldGeneration=" + pending.overworldGeneration + "->" + pending.overworldIndex.generation());
        }

        if (targetLookup == null || !targetSnapshotContains || !targetIncrementalContains) {
            if (pending.verificationTicks < 20) {
                return false;
            }
            throw new IllegalStateException("Dimension-transfer destination insertion timed out: ticks="
                    + pending.verificationTicks
                    + " returnedEntityLevel=" + pending.movedEntity.level().dimension().location()
                    + " returnedEntityRemoved=" + pending.movedEntity.isRemoved()
                    + " targetLookup=" + (targetLookup != null)
                    + " targetSnapshotContains=" + targetSnapshotContains
                    + " targetIncrementalContains=" + targetIncrementalContains
                    + " newEntities=" + pending.netherCount + "->" + pending.netherIndex.entityCount()
                    + " newGeneration=" + pending.netherGeneration + "->" + pending.netherIndex.generation()
                    + " pendingNewRefresh=" + manager.hasPendingRefresh(pending.nether)
                    + " returnedPosition=" + pending.movedEntity.position()
                    + " returnedRuntimeId=" + pending.movedEntity.getId()
                    + " targetAllEntities=" + containsUuid(pending.nether, pending.uuid)
                    + " sourceAllEntities=" + containsUuid(pending.overworld, pending.uuid));
        }

        if (!pending.oldLevelMarkedDirty || !pending.newLevelMarkedDirty
                || pending.overworldIndex.generation() <= pending.overworldGeneration
                || pending.netherIndex.generation() <= pending.netherGeneration
                || targetLookup.isRemoved()
                || targetLookup.level() != pending.nether
                || pending.movedEntity.isRemoved()) {
            targetLookup.discard();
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
        logger.info("[NFRC-INCREMENTAL-SPATIAL-TRANSFER-TEST] sourceRemoved=true destinationInserted=true stableKey={}",
                newIncremental.query(java.util.List.of(targetLookup.getBoundingBox().inflate(0.25))).stream()
                        .filter(candidate -> pending.uuid.equals(candidate.entityUuid()))
                        .mapToLong(IncrementalServerLevelSpatialIndex.Candidate::stableKey).findFirst().orElseThrow());
        logger.info("[NFRC-SERVERLEVEL-SPATIAL-LIFECYCLE-TEST] joinRefresh=true leaveRefresh=true dimensionTransfer=true transferVisibilityTicks={} generationDelta={}+{}",
                pending.verificationTicks,
                pending.overworldIndex.generation() - pending.overworldGeneration,
                pending.netherIndex.generation() - pending.netherGeneration);
        logger.info("[NFRC-SERVERLEVEL-SPATIAL-MANAGER-TEST] dimensions={} isolated=true unloadReload=true",
                manager.levelCount(pending.overworld.getServer()));
        releaseTransferTargetTicket(pending.overworld.getServer());
        return true;
    }
}
