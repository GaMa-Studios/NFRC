package gama.studios.nfrc.coremod;

import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Fail-closed bytecode fix for the cancelled incoming-damage path in 1.21.1.
 * The matcher deliberately uses structural relationships, never instruction indices.
 */
public final class DamageContainerLeakFix {
    static final String TARGET_CLASS = "net/minecraft/world/entity/LivingEntity";
    static final String HURT_DESCRIPTOR = "(Lnet/minecraft/world/damagesource/DamageSource;F)Z";
    static final String FIELD_NAME = "damageContainers";
    static final String FIELD_DESCRIPTOR = "Ljava/util/Stack;";
    static final String HOOK_OWNER = "net/neoforged/neoforge/common/CommonHooks";
    static final String HOOK_NAME = "onEntityIncomingDamage";
    static final String HOOK_DESCRIPTOR = "(Lnet/minecraft/world/entity/LivingEntity;Lnet/neoforged/neoforge/common/damagesource/DamageContainer;)Z";
    private static final String STACK_OWNER = "java/util/Stack";
    private static final String STACK_PUSH_DESCRIPTOR = "(Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String STACK_POP_DESCRIPTOR = "()Ljava/lang/Object;";

    private DamageContainerLeakFix() {}

    public enum Status { APPLIED, ALREADY_APPLIED, SKIPPED }

    public record Result(Status status, String reason) {}

    public static Result apply(ClassNode owner) {
        if (!TARGET_CLASS.equals(owner.name)) {
            return skipped("unexpected class " + owner.name);
        }

        List<FieldNode> fields = owner.fields.stream()
                .filter(field -> FIELD_NAME.equals(field.name))
                .toList();
        if (fields.size() != 1) {
            return skipped("expected exactly one damageContainers field, found " + fields.size());
        }
        FieldNode field = fields.getFirst();
        if (!FIELD_DESCRIPTOR.equals(field.desc)) {
            return skipped("unexpected damageContainers descriptor " + field.desc);
        }

        List<MethodNode> methods = owner.methods.stream()
                .filter(method -> "hurt".equals(method.name) && HURT_DESCRIPTOR.equals(method.desc))
                .toList();
        if (methods.size() != 1) {
            return skipped("expected exactly one hurt method, found " + methods.size());
        }
        MethodNode method = methods.getFirst();

        List<MethodInsnNode> hooks = new ArrayList<>();
        List<MethodInsnNode> pushes = new ArrayList<>();
        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof MethodInsnNode call) {
                if (HOOK_OWNER.equals(call.owner) && HOOK_NAME.equals(call.name)
                        && HOOK_DESCRIPTOR.equals(call.desc) && call.getOpcode() == Opcodes.INVOKESTATIC) {
                    hooks.add(call);
                }
                if (STACK_OWNER.equals(call.owner) && "push".equals(call.name)
                        && STACK_PUSH_DESCRIPTOR.equals(call.desc) && call.getOpcode() == Opcodes.INVOKEVIRTUAL) {
                    pushes.add(call);
                }
            }
        }
        if (hooks.size() != 1) {
            return skipped("expected exactly one incoming-damage hook, found " + hooks.size());
        }
        if (pushes.size() != 1) {
            return skipped("expected exactly one Stack.push in hurt, found " + pushes.size());
        }

        MethodInsnNode hook = hooks.getFirst();
        MethodInsnNode push = pushes.getFirst();
        if (method.instructions.indexOf(push) >= method.instructions.indexOf(hook)) {
            return skipped("DamageContainer push does not precede incoming-damage hook");
        }
        if (!hasDamageStackFieldReadBeforePush(owner, field, method, push)) {
            return skipped("damageContainers field read before Stack.push was not found");
        }

        AbstractInsnNode branch = nextOpcode(hook);
        if (!(branch instanceof JumpInsnNode jump) || jump.getOpcode() != Opcodes.IFEQ) {
            return skipped("incoming-damage hook is not followed by IFEQ");
        }

        AbstractInsnNode fallthrough = nextOpcode(branch);
        if (isCleanupSequence(owner, field, fallthrough)) {
            return new Result(Status.ALREADY_APPLIED, "cancelled branch already pops damageContainers");
        }

        AbstractInsnNode returnValue = fallthrough;
        AbstractInsnNode returnInstruction = nextOpcode(returnValue);
        if (returnValue == null || returnValue.getOpcode() != Opcodes.ICONST_0
                || returnInstruction == null || returnInstruction.getOpcode() != Opcodes.IRETURN) {
            return skipped("hook cancellation fallthrough is not ICONST_0; IRETURN");
        }
        if (method.instructions.indexOf(jump.label) <= method.instructions.indexOf(returnInstruction)) {
            return skipped("IFEQ target does not bypass the cancellation return");
        }
        if (containsStackPopBetween(hook, returnInstruction)) {
            return skipped("unexpected Stack.pop already exists in cancellation branch");
        }

        InsnList cleanup = new InsnList();
        cleanup.add(new VarInsnNode(Opcodes.ALOAD, 0));
        cleanup.add(new FieldInsnNode(Opcodes.GETFIELD, owner.name, field.name, field.desc));
        cleanup.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, STACK_OWNER, "pop", STACK_POP_DESCRIPTOR, false));
        cleanup.add(new InsnNode(Opcodes.POP));
        method.instructions.insertBefore(returnValue, cleanup);

        return new Result(Status.APPLIED, "inserted one damageContainers.pop() on the cancelled branch");
    }

    private static boolean hasDamageStackFieldReadBeforePush(ClassNode owner, FieldNode field, MethodNode method, MethodInsnNode push) {
        int pushIndex = method.instructions.indexOf(push);
        for (int i = 0; i < pushIndex; i++) {
            AbstractInsnNode instruction = method.instructions.get(i);
            if (instruction instanceof FieldInsnNode access && access.getOpcode() == Opcodes.GETFIELD
                    && owner.name.equals(access.owner) && field.name.equals(access.name)
                    && field.desc.equals(access.desc)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCleanupSequence(ClassNode owner, FieldNode field, AbstractInsnNode first) {
        if (!(first instanceof VarInsnNode load) || load.getOpcode() != Opcodes.ALOAD || load.var != 0) return false;
        AbstractInsnNode getField = nextOpcode(first);
        if (!(getField instanceof FieldInsnNode access) || access.getOpcode() != Opcodes.GETFIELD
                || !owner.name.equals(access.owner) || !field.name.equals(access.name) || !field.desc.equals(access.desc)) return false;
        AbstractInsnNode pop = nextOpcode(getField);
        if (!(pop instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEVIRTUAL
                || !STACK_OWNER.equals(call.owner) || !"pop".equals(call.name) || !STACK_POP_DESCRIPTOR.equals(call.desc)) return false;
        AbstractInsnNode discard = nextOpcode(pop);
        AbstractInsnNode zero = nextOpcode(discard);
        AbstractInsnNode ret = nextOpcode(zero);
        return discard != null && discard.getOpcode() == Opcodes.POP
                && zero != null && zero.getOpcode() == Opcodes.ICONST_0
                && ret != null && ret.getOpcode() == Opcodes.IRETURN;
    }

    private static boolean containsStackPopBetween(AbstractInsnNode start, AbstractInsnNode end) {
        for (AbstractInsnNode instruction = start.getNext(); instruction != null && instruction != end; instruction = instruction.getNext()) {
            if (instruction instanceof MethodInsnNode call && STACK_OWNER.equals(call.owner)
                    && "pop".equals(call.name) && STACK_POP_DESCRIPTOR.equals(call.desc)) {
                return true;
            }
        }
        return false;
    }

    private static AbstractInsnNode nextOpcode(AbstractInsnNode instruction) {
        for (AbstractInsnNode next = instruction == null ? null : instruction.getNext(); next != null; next = next.getNext()) {
            if (next.getOpcode() >= 0) return next;
        }
        return null;
    }

    private static Result skipped(String reason) {
        return new Result(Status.SKIPPED, reason);
    }
}
