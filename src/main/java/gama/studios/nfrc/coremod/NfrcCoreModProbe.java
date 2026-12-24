package gama.studios.nfrc.coremod;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import cpw.mods.modlauncher.api.ITransformer;
import net.neoforged.neoforgespi.coremod.ICoreMod;

/**
 * No-op integration probe proving that the regular NFRC mod JAR is visible
 * to FML's ICoreMod ServiceLoader during the ModLauncher transformer phase.
 */
public final class NfrcCoreModProbe implements ICoreMod {
    private static final AtomicBoolean REPORTED = new AtomicBoolean();

    @Override
    public Iterable<? extends ITransformer<?>> getTransformers() {
        if (REPORTED.compareAndSet(false, true)) {
            System.out.println("[NFRC-COREMOD-PROBE] ICoreMod provider discovered and queried");
        } else {
            System.err.println("[NFRC-COREMOD-PROBE-DUPLICATE] getTransformers called more than once");
        }
        return List.of();
    }
}
