package gama.studios.nfrc.nativebridge;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.UUID;
import java.lang.reflect.Field;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.Vec3;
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
        private final ChunkPos sourceChunk;
        private final ChunkPos destinationChunk;
        private Entity movedEntity;
        private int overworldCount;
        private int netherCount;
        private long overworldGeneration;
        private long netherGeneration;
        private boolean oldLevelMarkedDirty;
        private boolean newLevelMarkedDirty;
        private boolean sourceTicketHeld;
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
                ChunkPos sourceChunk,
                ChunkPos destinationChunk,
                boolean sourceTicketHeld,
                boolean destinationTicketHeld) {
            this.overworld = overworld;
            this.nether = nether;
            this.overworldIndex = overworldIndex;
            this.netherIndex = netherIndex;
            this.uuid = uuid;
            this.sourceEntity = sourceEntity;
            this.transition = transition;
            this.destinationPosition = destinationPosition;
            this.sourceChunk = sourceChunk;
            this.destinationChunk = destinationChunk;
            this.sourceTicketHeld = sourceTicketHeld;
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
        BlockPos spawn = overworld.getSharedSpawnPos();
        ChunkPos sourceChunk = new ChunkPos(spawn);
        boolean sourceWasAlreadyForced = overworld.getForcedChunks().contains(sourceChunk.toLong());
        if (!sourceWasAlreadyForced && !overworld.setChunkForced(sourceChunk.x, sourceChunk.z, true)) {
            throw new IllegalStateException("Could not force-load source chunk for dimension-transfer probe: " + sourceChunk);
        }
        overworld.getChunkAt(spawn);
        long beforeJoin = overworldIndex.generation();
        int beforeCount = overworldIndex.entityCount();
        Zombie lifecycleZombie = EntityType.ZOMBIE.create(overworld);
        if (lifecycleZombie == null) {
            if (!sourceWasAlreadyForced) overworld.setChunkForced(sourceChunk.x, sourceChunk.z, false);
            throw new IllegalStateException("Could not create entity for lifecycle refresh probe");
        }
        lifecycleZombie.moveTo(spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5, 0.0F, 0.0F);
        if (!overworld.addFreshEntity(lifecycleZombie)) {
            if (!sourceWasAlreadyForced) overworld.setChunkForced(sourceChunk.x, sourceChunk.z, false);
            throw new IllegalStateException("Could not add entity for lifecycle refresh probe");
        }
        boolean joinMarkedDirty = manager.hasPendingRefresh(overworld);
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, server));
        long afterJoinGeneration = overworldIndex.generation();
        int afterJoinCount = overworldIndex.entityCount();
        if (afterJoinGeneration != beforeJoin + 1 || afterJoinCount != beforeCount + 1) {
            lifecycleZombie.discard();
            if (!sourceWasAlreadyForced) overworld.setChunkForced(sourceChunk.x, sourceChunk.z, false);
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
            if (!sourceWasAlreadyForced) overworld.setChunkForced(sourceChunk.x, sourceChunk.z, false);
            throw new IllegalStateException("Entity leave lifecycle mismatch: dirty=" + leaveMarkedDirty
                    + " generation=" + beforeLeave + "->" + afterLeaveGeneration
                    + " entities=" + beforeCount + "->" + afterLeaveCount);
        }

        ServerLevelSpatialIndex netherIndex = manager.indexFor(nether)
                .orElseThrow(() -> new IllegalStateException("Nether spatial index is missing before dimension transfer"));
        Zombie transferZombie = EntityType.ZOMBIE.create(overworld);
        if (transferZombie == null) {
            if (!sourceWasAlreadyForced) overworld.setChunkForced(sourceChunk.x, sourceChunk.z, false);
            throw new IllegalStateException("Could not create entity for dimension-transfer probe");
        }
        transferZombie.moveTo(spawn.getX() + 2.5, spawn.getY(), spawn.getZ() + 0.5, 0.0F, 0.0F);
        if (!overworld.addFreshEntity(transferZombie)) {
            if (!sourceWasAlreadyForced) overworld.setChunkForced(sourceChunk.x, sourceChunk.z, false);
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
            if (!sourceWasAlreadyForced) overworld.setChunkForced(sourceChunk.x, sourceChunk.z, false);
            throw new IllegalStateException("Could not force-load destination chunk for dimension-transfer probe: " + destinationChunk);
        }
        nether.getChunkAt(destination);
        DimensionTransition transition = new DimensionTransition(
                nether, destinationPosition, Vec3.ZERO,
                transferZombie.getYRot(), transferZombie.getXRot(),
                false, DimensionTransition.PLACE_PORTAL_TICKET);

        return new PendingDimensionTransfer(
                overworld, nether, overworldIndex, netherIndex, transferZombie.getUUID(),
                transferZombie, transition, destination, sourceChunk, destinationChunk,
                !sourceWasAlreadyForced, !destinationWasAlreadyForced);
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
            boolean sourceEntityTicking = pending.overworld.isPositionEntityTicking(
                    pending.sourceEntity.blockPosition());
            boolean destinationEntityTicking = pending.nether.isPositionEntityTicking(
                    pending.destinationPosition);
            if (!sourceEntityTicking || !destinationEntityTicking) {
                if (pending.preparationTicks < 200) {
                    return false;
                }
                boolean ticketWasHeld = pending.destinationTicketHeld;
                String registrationState = destinationRegistrationState(pending);
                releaseDestinationTicket(pending);
                throw new IllegalStateException("Dimension-transfer destination chunk did not reach entity-ticking status: preparationTicks="
                        + pending.preparationTicks
                        + " sourceEntityTicking=" + sourceEntityTicking
                        + " destinationEntityTicking=" + destinationEntityTicking
                        + " sourceChunk=" + pending.sourceChunk
                        + " destination=" + pending.destinationPosition
                        + " sourceTicketHeld=" + pending.sourceTicketHeld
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
        if (pending.destinationTicketHeld) {
            pending.nether.setChunkForced(
                    pending.destinationChunk.x, pending.destinationChunk.z, false);
            pending.destinationTicketHeld = false;
        }
        if (pending.sourceTicketHeld) {
            pending.overworld.setChunkForced(
                    pending.sourceChunk.x, pending.sourceChunk.z, false);
            pending.sourceTicketHeld = false;
        }
    }
}
