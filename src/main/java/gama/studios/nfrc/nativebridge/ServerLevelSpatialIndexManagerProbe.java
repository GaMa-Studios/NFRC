package gama.studios.nfrc.nativebridge;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.slf4j.Logger;

/** Opt-in runtime checks for per-dimension native index ownership and unload/reload behavior. */
public final class ServerLevelSpatialIndexManagerProbe {
    private ServerLevelSpatialIndexManagerProbe() {}

    public static void run(MinecraftServer server, ServerLevelSpatialIndexManager manager, Logger logger) {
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
        // The index is intentionally event-coalesced, so the prior test entity may still be in the snapshot.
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
        ServerLevel netherLevel = server.getLevel(Level.NETHER);
        ServerLevelSpatialIndex netherIndex = manager.indexFor(netherLevel)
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

        // The entity-based transition constructor may adjust the destination to the
        // target dimension's shared spawn. Load the chunk at the transition's actual
        // destination, not at the entity's source-dimension coordinates.
        net.minecraft.world.level.portal.DimensionTransition transition =
                new net.minecraft.world.level.portal.DimensionTransition(
                        netherLevel, transferZombie,
                        net.minecraft.world.level.portal.DimensionTransition.PLACE_PORTAL_TICKET);
        netherLevel.getChunkAt(BlockPos.containing(transition.pos()));
        java.util.UUID transferUuid = transferZombie.getUUID();
        int overworldBeforeTransfer = overworldIndex.entityCount();
        int netherBeforeTransfer = netherIndex.entityCount();
        long overworldGenerationBeforeTransfer = overworldIndex.generation();
        long netherGenerationBeforeTransfer = netherIndex.generation();

        net.minecraft.world.entity.Entity movedEntity = transferZombie.changeDimension(transition);
        if (movedEntity == null || movedEntity.level() != netherLevel
                || !transferUuid.equals(movedEntity.getUUID())) {
            throw new IllegalStateException("Vanilla entity dimension transfer did not return the expected entity");
        }
        boolean oldLevelMarkedDirty = manager.hasPendingRefresh(overworld);
        boolean newLevelMarkedDirty = manager.hasPendingRefresh(netherLevel);
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, server));

        if (!oldLevelMarkedDirty || !newLevelMarkedDirty
                || overworldIndex.generation() != overworldGenerationBeforeTransfer + 1
                || netherIndex.generation() != netherGenerationBeforeTransfer + 1
                || overworldIndex.entityCount() != overworldBeforeTransfer - 1
                || netherIndex.entityCount() != netherBeforeTransfer + 1
                || overworld.getEntity(transferUuid) != null
                || netherLevel.getEntity(transferUuid) == null) {
            movedEntity.discard();
            throw new IllegalStateException("Dimension-transfer lifecycle mismatch: oldDirty="
                    + oldLevelMarkedDirty + " newDirty=" + newLevelMarkedDirty
                    + " oldGeneration=" + overworldGenerationBeforeTransfer + "->" + overworldIndex.generation()
                    + " newGeneration=" + netherGenerationBeforeTransfer + "->" + netherIndex.generation()
                    + " oldEntities=" + overworldBeforeTransfer + "->" + overworldIndex.entityCount()
                    + " newEntities=" + netherBeforeTransfer + "->" + netherIndex.entityCount()
                    + " movedRemoved=" + movedEntity.isRemoved()
                    + " movedLevel=" + movedEntity.level().dimension().location()
                    + " targetLookup=" + (netherLevel.getEntity(transferUuid) != null));
        }
        movedEntity.discard();
        manager.onServerTickPost(new ServerTickEvent.Post(() -> true, server));

        logger.info("[NFRC-SERVERLEVEL-SPATIAL-LIFECYCLE-TEST] joinRefresh=true leaveRefresh=true dimensionTransfer=true generationDelta=4");
        logger.info("[NFRC-SERVERLEVEL-SPATIAL-MANAGER-TEST] dimensions={} isolated=true unloadReload=true",
                manager.levelCount(server));
    }
}
