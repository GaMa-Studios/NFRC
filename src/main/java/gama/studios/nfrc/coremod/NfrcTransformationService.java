package gama.studios.nfrc.coremod;

import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.ITransformationService;
import cpw.mods.modlauncher.api.ITransformer;
import cpw.mods.modlauncher.api.ITransformerVotingContext;
import cpw.mods.modlauncher.api.IncompatibleEnvironmentException;
import cpw.mods.modlauncher.api.TargetType;
import cpw.mods.modlauncher.api.TransformerVoteResult;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.objectweb.asm.tree.ClassNode;

/**
 * ModLauncher service for narrowly scoped, fail-closed NeoForge compatibility fixes.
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
    public List<? extends ITransformer<?>> transformers() {
        return List.of(new LivingEntityDamageFixTransformer());
    }

    private static final class LivingEntityDamageFixTransformer implements ITransformer<ClassNode> {
        private static final AtomicBoolean TRANSFORM_REPORTED = new AtomicBoolean();

        @Override
        public ClassNode transform(ClassNode input, ITransformerVotingContext context) {
            if (TRANSFORM_REPORTED.compareAndSet(false, true)) {
                System.out.println("[NFRC-LIVING-ENTITY-TRANSFORM] processing " + context.getClassName());
            }

            DamageContainerLeakFix.Result result = DamageContainerLeakFix.apply(input);
            switch (result.status()) {
                case APPLIED -> System.out.println("[NFRC-DAMAGE-FIX] applied: " + result.reason());
                case ALREADY_APPLIED -> System.out.println("[NFRC-DAMAGE-FIX] already-applied: " + result.reason());
                case SKIPPED -> System.err.println("[NFRC-DAMAGE-FIX-SKIPPED] " + result.reason());
            }
            return input;
        }

        @Override
        public TransformerVoteResult castVote(ITransformerVotingContext context) {
            return TransformerVoteResult.YES;
        }

        @Override
        public Set<Target<ClassNode>> targets() {
            return Set.of(Target.targetClass(DamageContainerLeakFix.TARGET_CLASS));
        }

        @Override
        public TargetType<ClassNode> getTargetType() {
            return TargetType.CLASS;
        }
    }
}
