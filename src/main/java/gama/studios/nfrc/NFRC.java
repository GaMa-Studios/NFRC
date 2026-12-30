package gama.studios.nfrc;

import gama.studios.nfrc.nativebridge.NativeBridge;
import gama.studios.nfrc.nativebridge.ServerLevelSpatialSnapshotProbe;
import gama.studios.nfrc.nativebridge.ServerLevelSpatialIndexManager;
import gama.studios.nfrc.nativebridge.ServerLevelSpatialIndexManagerProbe;
import java.lang.reflect.Field;
import java.util.Stack;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(NFRC.MOD_ID)
public final class NFRC {
    public static final String MOD_ID = "nfrc";
    public static final Logger LOGGER = LoggerFactory.getLogger("NFRC");

    private static final int DAMAGE_CANCEL_TEST_HITS = 128;
    private final AtomicInteger cancelledTestHits = new AtomicInteger();
    private final ServerLevelSpatialIndexManager spatialIndexManager;
    private volatile LivingEntity damageTestEntity;
    private boolean nestedDamageTriggered;
    private volatile boolean throwDamageOnce;
    private ServerLevelSpatialIndexManagerProbe.PendingDimensionTransfer pendingSpatialTransfer;
    private boolean spatialTransferProbePending;
    private int spatialTransferReadinessTicks;

    public NFRC() {
        NativeBridge.initialize(LOGGER);
        LOGGER.info("NFRC initialized. Native execution available: {}", NativeBridge.isAvailable());

        boolean spatialIndexEnabled = NativeBridge.isAvailable()
                && (Boolean.getBoolean("nfrc.spatial.enabled") || "1".equals(System.getenv("NFRC_TEST_SPATIAL")));
        spatialIndexManager = new ServerLevelSpatialIndexManager(LOGGER, spatialIndexEnabled);
        if (spatialIndexEnabled) {
            NeoForge.EVENT_BUS.addListener(spatialIndexManager::onLevelLoad);
            NeoForge.EVENT_BUS.addListener(spatialIndexManager::onLevelUnload);
            NeoForge.EVENT_BUS.addListener(spatialIndexManager::onEntityJoin);
            NeoForge.EVENT_BUS.addListener(spatialIndexManager::onEntityLeave);
            NeoForge.EVENT_BUS.addListener(spatialIndexManager::onEntityTick);
            NeoForge.EVENT_BUS.addListener(spatialIndexManager::onChunkLoad);
            NeoForge.EVENT_BUS.addListener(spatialIndexManager::onChunkUnload);
            NeoForge.EVENT_BUS.addListener(spatialIndexManager::onServerTickPost);
            NeoForge.EVENT_BUS.addListener(spatialIndexManager::onServerStopped);
            LOGGER.info("NFRC per-dimension spatial index lifecycle is enabled.");
        }

        if ("1".equals(System.getenv("NFRC_TEST_DAMAGE"))) {
            NeoForge.EVENT_BUS.addListener(this::throwOnceForRuntimeTest);
            NeoForge.EVENT_BUS.addListener(this::cancelDamageForRuntimeTest);
            NeoForge.EVENT_BUS.addListener(this::runDamageContainerRuntimeTest);
            LOGGER.info("NFRC DamageContainer runtime regression test is enabled.");
        }
        if ("1".equals(System.getenv("NFRC_TEST_SPATIAL"))) {
            NeoForge.EVENT_BUS.addListener(this::runServerLevelSpatialSnapshotTest);
            NeoForge.EVENT_BUS.addListener(this::verifyServerLevelSpatialTransfer);
            NeoForge.EVENT_BUS.addListener(this::observeTransferEntityJoin);
            LOGGER.info("NFRC ServerLevel spatial snapshot runtime test is enabled.");
        }
    }

    private void runServerLevelSpatialSnapshotTest(ServerStartedEvent event) {
        ServerLevelSpatialSnapshotProbe.run(event.getServer().overworld(), LOGGER);
        // Start the cross-dimension transfer only after the server has entered its tick loop.
        // ServerStartedEvent is fired during startup, before the first normal world tick.
        spatialTransferProbePending = true;
    }

    private void observeTransferEntityJoin(EntityJoinLevelEvent event) {
        ServerLevelSpatialIndexManagerProbe.observeEntityJoin(event, LOGGER);
    }

    private void verifyServerLevelSpatialTransfer(ServerTickEvent.Post event) {
        if (spatialTransferProbePending) {
            spatialTransferReadinessTicks++;
            if (!ServerLevelSpatialIndexManagerProbe.prepareTransferTarget(event.getServer(), LOGGER)) {
                if (spatialTransferReadinessTicks >= 100) {
                    throw new IllegalStateException("Destination entity section did not become ready within 100 server ticks");
                }
                if (spatialTransferReadinessTicks == 1 || spatialTransferReadinessTicks % 20 == 0) {
                    LOGGER.info("[NFRC-DIMENSION-TARGET-WAIT] ticks={} targetChunkLoadedButEntitiesNotReady=true",
                            spatialTransferReadinessTicks);
                }
                return;
            }
            spatialTransferProbePending = false;
            pendingSpatialTransfer = ServerLevelSpatialIndexManagerProbe.run(
                    event.getServer(), spatialIndexManager, LOGGER);
            return;
        }
        if (pendingSpatialTransfer == null) {
            return;
        }
        ServerLevelSpatialIndexManagerProbe.PendingDimensionTransfer pending = pendingSpatialTransfer;
        if (ServerLevelSpatialIndexManagerProbe.verifyDimensionTransfer(pending, spatialIndexManager, LOGGER)) {
            pendingSpatialTransfer = null;
        }
    }

    private void throwOnceForRuntimeTest(LivingIncomingDamageEvent event) {
        if (event.getEntity() == damageTestEntity && damageTestEntity != null && throwDamageOnce) {
            throwDamageOnce = false;
            throw new IllegalStateException("NFRC intentional incoming-damage exception regression test");
        }
    }

    private void cancelDamageForRuntimeTest(LivingIncomingDamageEvent event) {
        if (event.getEntity() == damageTestEntity && damageTestEntity != null) {
            cancelledTestHits.incrementAndGet();
            if (!nestedDamageTriggered) {
                nestedDamageTriggered = true;
                boolean nestedDamageApplied = event.getEntity().hurt(
                        event.getEntity().level().damageSources().generic(), 1.0F);
                if (nestedDamageApplied) {
                    throw new IllegalStateException("Nested incoming damage was not cancelled");
                }
            }
            event.setCanceled(true);
        }
    }

    private void runDamageContainerRuntimeTest(ServerStartedEvent event) {
        ServerLevel level = event.getServer().overworld();
        Zombie zombie = EntityType.ZOMBIE.create(level);
        if (zombie == null) {
            throw new IllegalStateException("Could not create Zombie for DamageContainer regression test");
        }

        if (!level.addFreshEntity(zombie)) {
            throw new IllegalStateException("Could not add Zombie for DamageContainer regression test");
        }

        damageTestEntity = zombie;
        cancelledTestHits.set(0);
        nestedDamageTriggered = false;
        throwDamageOnce = true;
        try {
            boolean exceptionPropagated = false;
            try {
                zombie.hurt(level.damageSources().generic(), 1.0F);
            } catch (Throwable expected) {
                exceptionPropagated = true;
            }
            if (!exceptionPropagated) {
                throw new IllegalStateException("Incoming-damage listener exception did not propagate");
            }
            Field field = LivingEntity.class.getDeclaredField("damageContainers");
            field.setAccessible(true);
            Stack<?> containersAfterException = (Stack<?>) field.get(zombie);
            if (!containersAfterException.empty()) {
                throw new IllegalStateException("DamageContainer stack leaked after hook exception: size=" + containersAfterException.size());
            }
            cancelledTestHits.set(0);
            nestedDamageTriggered = false;

            for (int i = 0; i < DAMAGE_CANCEL_TEST_HITS; i++) {
                boolean damaged = zombie.hurt(level.damageSources().generic(), 1.0F);
                if (damaged) {
                    throw new IllegalStateException("Incoming damage was not cancelled on test hit " + i);
                }
            }

            Stack<?> containers = (Stack<?>) field.get(zombie);
            int cancelled = cancelledTestHits.get();
            int expectedCancelledEvents = DAMAGE_CANCEL_TEST_HITS + 1; // One nested hit on the first outer hit.
            if (cancelled != expectedCancelledEvents) {
                throw new IllegalStateException("Expected " + expectedCancelledEvents + " cancelled events, observed " + cancelled);
            }
            if (!nestedDamageTriggered) {
                throw new IllegalStateException("Nested damage path was not exercised");
            }
            if (!containers.empty()) {
                throw new IllegalStateException("DamageContainer stack leaked after cancelled damage: size=" + containers.size());
            }

            LOGGER.info("[NFRC-DAMAGE-RUNTIME-TEST] exception=propagated exceptionStack=0 cancelled={} stackSize={} nested={}", cancelled, containers.size(), nestedDamageTriggered);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Could not inspect DamageContainer stack", exception);
        } finally {
            damageTestEntity = null;
            zombie.discard();
        }
    }
}
