package gama.studios.nfrc.nativebridge;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;

/** Opt-in dedicated-server lifecycle test; never runs in normal production sessions. */
public final class ServerLevelSpatialSnapshotProbe {
    private ServerLevelSpatialSnapshotProbe() {}

    public static void run(ServerLevel level, Logger logger) {
        Zombie zombie = EntityType.ZOMBIE.create(level);
        if (zombie == null) throw new IllegalStateException("Could not create spatial snapshot test Zombie");

        ServerLevelSpatialIndex index = null;
        try {
            BlockPos initialPosition = level.getSharedSpawnPos();
            level.getChunkAt(initialPosition);
            zombie.setPos(initialPosition.getX() + 0.5, initialPosition.getY(), initialPosition.getZ() + 0.5);
            if (!level.addFreshEntity(zombie)) {
                throw new IllegalStateException("Could not add spatial snapshot test Zombie");
            }
            UUID uuid = zombie.getUUID();
            AABB originalBox = zombie.getBoundingBox();
            int visibleEntityCount = 0;
            boolean visibleBeforeCapture = false;
            for (var loadedEntity : level.getAllEntities()) {
                visibleEntityCount++;
                if (loadedEntity.getUUID().equals(uuid)) visibleBeforeCapture = true;
            }
            if (!visibleBeforeCapture) {
                throw new IllegalStateException("Test entity is absent from ServerLevel.getAllEntities() immediately after add; visibleEntities=" + visibleEntityCount);
            }

            index = new ServerLevelSpatialIndex(level);
            long firstGeneration = index.generation();
            if (!contains(index.query(List.of(originalBox)), uuid)) {
                throw new IllegalStateException("Initial ServerLevel snapshot omitted the test entity");
            }
            ServerLevelSpatialIndex activeIndex = index;
            boolean offThreadQueryRejected = CompletableFuture.supplyAsync(() -> {
                try {
                    activeIndex.entityCount();
                    return false;
                } catch (IllegalStateException expected) {
                    return true;
                }
            }).join();
            boolean offThreadRefreshRejected = CompletableFuture.supplyAsync(() -> {
                try {
                    activeIndex.refresh();
                    return false;
                } catch (IllegalStateException expected) {
                    return true;
                }
            }).join();
            if (!offThreadQueryRejected || !offThreadRefreshRejected) {
                throw new IllegalStateException("ServerLevel snapshot adapter accepted off-thread access");
            }

            int localX = initialPosition.getX() & 15;
            int moveDeltaX = localX < 8 ? 2 : -2;
            BlockPos movedPosition = initialPosition.offset(moveDeltaX, 0, 0);
            level.getChunkAt(movedPosition);
            zombie.setPos(movedPosition.getX() + 0.5, movedPosition.getY(), movedPosition.getZ() + 0.5);
            AABB movedBox = zombie.getBoundingBox();
            index.refresh();
            if (index.generation() != firstGeneration + 1) {
                throw new IllegalStateException("Snapshot generation did not advance after refresh");
            }
            if (contains(index.query(List.of(originalBox)), uuid)) {
                throw new IllegalStateException("Moved entity remained indexed at its previous position");
            }
            if (!contains(index.query(List.of(movedBox)), uuid)) {
                throw new IllegalStateException("Moved entity was not indexed at its new position");
            }

            zombie.discard();
            index.refresh();
            if (contains(index.query(List.of(movedBox)), uuid)) {
                throw new IllegalStateException("Removed entity remained in the refreshed snapshot");
            }

            logger.info("[NFRC-SERVERLEVEL-SPATIAL-TEST] capture=true moveRefresh=true removalRefresh=true offThreadQueryRejected=true offThreadRefreshRejected=true generations={} entities={}",
                    index.generation(), index.entityCount());
        } finally {
            if (index != null) index.close();
            zombie.discard();
        }
    }

    private static boolean contains(List<ServerLevelSpatialIndex.Candidate> candidates, UUID uuid) {
        return candidates.stream().anyMatch(candidate -> candidate.entityUuid().equals(uuid));
    }
}
