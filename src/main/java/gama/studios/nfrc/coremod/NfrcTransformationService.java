package gama.studios.nfrc.coremod;

import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.ITransformationService;
import cpw.mods.modlauncher.api.ITransformer;
import cpw.mods.modlauncher.api.IncompatibleEnvironmentException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * No-op integration probe proving that FML discovers the NFRC transformation
 * service from both production mod JARs and the development classpath.
 */
public final class NfrcTransformationService implements ITransformationService {
    private static final AtomicBoolean REPORTED = new AtomicBoolean();

    @Override
    public String name() {
        return "nfrc";
    }

    @Override
    public void onLoad(IEnvironment environment, Set<String> otherServices) throws IncompatibleEnvironmentException {
        if (REPORTED.compareAndSet(false, true)) {
            System.out.println("[NFRC-TRANSFORM-SERVICE] provider discovered by ModLauncher");
        } else {
            System.err.println("[NFRC-TRANSFORM-SERVICE-DUPLICATE] onLoad called more than once");
        }
    }

    @Override
    public void initialize(IEnvironment environment) {
        System.out.println("[NFRC-TRANSFORM-SERVICE] initialized");
    }

    @Override
    @SuppressWarnings("rawtypes")
    public List<ITransformer> transformers() {
        return List.of();
    }
}
