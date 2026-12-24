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
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * ModLauncher service and non-mutating LivingEntity bytecode audit probe.
 * The transformer intentionally returns the original ClassNode unchanged.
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
        return List.of(new LivingEntityProbeTransformer());
    }

    private static final class LivingEntityProbeTransformer implements ITransformer<ClassNode> {
        private static final AtomicBoolean TRANSFORM_REPORTED = new AtomicBoolean();

        @Override
        public ClassNode transform(ClassNode input, ITransformerVotingContext context) {
            if (TRANSFORM_REPORTED.compareAndSet(false, true)) {
                System.out.println("[NFRC-LIVING-ENTITY-TRANSFORM-PROBE] transformed " + context.getClassName());
                auditDamageMethods(input);
            }
            return input;
        }

        private static void auditDamageMethods(ClassNode owner) {
            for (FieldNode field : owner.fields) {
                if (field.name.equals("damageContainers")) {
                    System.out.println("[NFRC-DAMAGE-AUDIT] field=" + field.name + " descriptor=" + field.desc + " access=" + field.access);
                }
            }

            for (MethodNode method : owner.methods) {
                if (!method.name.equals("hurt") && !method.name.equals("hurtServer")) {
                    continue;
                }

                System.out.println("[NFRC-DAMAGE-AUDIT] method=" + method.name + " descriptor=" + method.desc
                        + " access=" + method.access + " instructions=" + method.instructions.size());

                int index = 0;
                for (AbstractInsnNode instruction : method.instructions) {
                    if (instruction instanceof MethodInsnNode call
                            && call.name.equals("onEntityIncomingDamage")) {
                        System.out.println("[NFRC-DAMAGE-AUDIT] incoming-hook index=" + index
                                + " owner=" + call.owner + " descriptor=" + call.desc);
                        printInstructionWindow(instruction, 8, 12);
                    }
                    if (instruction instanceof MethodInsnNode call
                            && (call.name.equals("push") || call.name.equals("pop"))) {
                        System.out.println("[NFRC-DAMAGE-AUDIT] stack-call index=" + index
                                + " owner=" + call.owner + " name=" + call.name + " descriptor=" + call.desc);
                        if (call.name.equals("push")) {
                            printInstructionWindow(instruction, 5, 5);
                        }
                    }
                    index++;
                }
            }
        }

        private static void printInstructionWindow(AbstractInsnNode center, int before, int after) {
            AbstractInsnNode first = center;
            for (int i = 0; i < before && first.getPrevious() != null; i++) {
                first = first.getPrevious();
            }
            StringBuilder window = new StringBuilder();
            AbstractInsnNode current = first;
            for (int i = 0; i < before + after + 1 && current != null; i++, current = current.getNext()) {
                if (window.length() > 0) window.append(' ');
                window.append(current.getOpcode());
                if (current instanceof MethodInsnNode call) {
                    window.append('[').append(call.owner).append('#').append(call.name).append(call.desc).append(']');
                }
            }
            System.out.println("[NFRC-DAMAGE-AUDIT] hook-window=" + window);
        }

        @Override
        public TransformerVoteResult castVote(ITransformerVotingContext context) {
            return TransformerVoteResult.YES;
        }

        @Override
        public Set<Target<ClassNode>> targets() {
            return Set.of(Target.targetClass("net.minecraft.world.entity.LivingEntity"));
        }

        @Override
        public TargetType<ClassNode> getTargetType() {
            return TargetType.CLASS;
        }
    }
}
