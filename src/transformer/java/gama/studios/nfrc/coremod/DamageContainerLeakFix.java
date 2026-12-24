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
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Fail-closed bytecode fix for the cancelled and exceptional incoming-damage paths in 1.21.1.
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
    private static final String THROWABLE = "java/lang/Throwable";

    private DamageContainerLeakFix() {}

    public enum Status { APPLIED, ALREADY_APPLIED, SKIPPED }

    public record Result(Status status, String reason) {}

    public static Result apply(ClassNode owner) {
        if (!TARGET_CLASS.equals(owner.name)) return skipped("unexpected class " + owner.name);

        List<FieldNode> fields = owner.fields.stream().filter(field -> FIELD_NAME.equals(field.name)).toList();
        if (fields.size() != 1) return skipped("expected exactly one damageContainers field, found " + fields.size());
        FieldNode field = fields.getFirst();
        if (!FIELD_DESCRIPTOR.equals(field.desc)) return skipped("unexpected damageContainers descriptor " + field.desc);

        List<MethodNode> methods = owner.methods.stream()
                .filter(method -> "hurt".equals(method.name) && HURT_DESCRIPTOR.equals(method.desc)).toList();
        if (methods.size() != 1) return skipped("expected exactly one hurt method, found " + methods.size());
        MethodNode method = methods.getFirst();

        List<MethodInsnNode> hooks = new ArrayList<>();
        List<MethodInsnNode> pushes = new ArrayList<>();
        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof MethodInsnNode call) {
                if (HOOK_OWNER.equals(call.owner) && HOOK_NAME.equals(call.name)
                        && HOOK_DESCRIPTOR.equals(call.desc) && call.getOpcode() == Opcodes.INVOKESTATIC) hooks.add(call);
                if (STACK_OWNER.equals(call.owner) && "push".equals(call.name)
                        && STACK_PUSH_DESCRIPTOR.equals(call.desc) && call.getOpcode() == Opcodes.INVOKEVIRTUAL) pushes.add(call);
            }
        }
        if (hooks.size() != 1) return skipped("expected exactly one incoming-damage hook, found " + hooks.size());
        if (pushes.size() != 1) return skipped("expected exactly one Stack.push in hurt, found " + pushes.size());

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
        boolean cancellationCleanupPresent = isCleanupSequence(owner, field, fallthrough);
        if (!cancellationCleanupPresent) {
            AbstractInsnNode returnInstruction = nextOpcode(fallthrough);
            if (fallthrough == null || fallthrough.getOpcode() != Opcodes.ICONST_0
                    || returnInstruction == null || returnInstruction.getOpcode() != Opcodes.IRETURN) {
                return skipped("hook cancellation fallthrough is not cleanup or ICONST_0; IRETURN");
            }
            if (method.instructions.indexOf(jump.label) <= method.instructions.indexOf(returnInstruction)) {
                return skipped("IFEQ target does not bypass the cancellation return");
            }
            if (containsStackPopBetween(hook, returnInstruction)) {
                return skipped("unexpected Stack.pop already exists in cancellation branch");
            }
        }

        boolean exceptionCleanupPresent = hasExceptionCleanup(owner, field, method, hook);
        if (hasThrowableHandlerCovering(method, hook) && !exceptionCleanupPresent) {
            return skipped("an unrecognized Throwable handler already covers the incoming-damage hook");
        }

        boolean changed = false;
        if (!cancellationCleanupPresent) {
            InsnList cleanup = new InsnList();
            cleanup.add(new VarInsnNode(Opcodes.ALOAD, 0));
            cleanup.add(new FieldInsnNode(Opcodes.GETFIELD, owner.name, field.name, field.desc));
            cleanup.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, STACK_OWNER, "pop", STACK_POP_DESCRIPTOR, false));
            cleanup.add(new InsnNode(Opcodes.POP));
            method.instructions.insertBefore(fallthrough, cleanup);
            changed = true;
        }

        if (!exceptionCleanupPresent) {
            addHookExceptionCleanup(owner, field, method, hook);
            changed = true;
        }

        return changed
                ? new Result(Status.APPLIED, "cancelled branch and hook-exception paths both pop the current DamageContainer")
                : new Result(Status.ALREADY_APPLIED, "cancelled branch and hook-exception cleanup are already present");
    }

    private static void addHookExceptionCleanup(ClassNode owner, FieldNode field, MethodNode method, MethodInsnNode hook) {
        LabelNode start = new LabelNode();
        LabelNode end = new LabelNode();
        LabelNode handler = new LabelNode();
        method.instructions.insertBefore(hook, start);
        method.instructions.insert(hook, end);

        int throwableLocal = method.maxLocals++;
        InsnList handlerCode = new InsnList();
        handlerCode.add(handler);
        handlerCode.add(new VarInsnNode(Opcodes.ASTORE, throwableLocal));
        handlerCode.add(new VarInsnNode(Opcodes.ALOAD, 0));
        handlerCode.add(new FieldInsnNode(Opcodes.GETFIELD, owner.name, field.name, field.desc));
        handlerCode.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, STACK_OWNER, "pop", STACK_POP_DESCRIPTOR, false));
        handlerCode.add(new InsnNode(Opcodes.POP));
        handlerCode.add(new VarInsnNode(Opcodes.ALOAD, throwableLocal));
        handlerCode.add(new InsnNode(Opcodes.ATHROW));
        method.instructions.add(handlerCode);
        method.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, THROWABLE));
        method.maxStack = Math.max(method.maxStack, 2);
    }

    private static boolean hasExceptionCleanup(ClassNode owner, FieldNode field, MethodNode method, MethodInsnNode hook) {
        if (method.tryCatchBlocks == null) return false;
        int hookIndex = method.instructions.indexOf(hook);
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            if (!THROWABLE.equals(block.type)) continue;
            int start = method.instructions.indexOf(block.start);
            int end = method.instructions.indexOf(block.end);
            if (start < 0 || end < 0 || hookIndex < start || hookIndex >= end) continue;
            AbstractInsnNode first = nextOpcode(block.handler);
            if (!(first instanceof VarInsnNode store) || store.getOpcode() != Opcodes.ASTORE) continue;
            int local = store.var;
            AbstractInsnNode loadThis = nextOpcode(first);
            AbstractInsnNode getField = nextOpcode(loadThis);
            AbstractInsnNode pop = nextOpcode(getField);
            AbstractInsnNode discard = nextOpcode(pop);
            AbstractInsnNode reloadThrowable = nextOpcode(discard);
            AbstractInsnNode rethrow = nextOpcode(reloadThrowable);
            if (loadThis instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD && load.var == 0
                    && getField instanceof FieldInsnNode access && access.getOpcode() == Opcodes.GETFIELD
                    && owner.name.equals(access.owner) && field.name.equals(access.name) && field.desc.equals(access.desc)
                    && pop instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                    && STACK_OWNER.equals(call.owner) && "pop".equals(call.name) && STACK_POP_DESCRIPTOR.equals(call.desc)
                    && discard != null && discard.getOpcode() == Opcodes.POP
                    && reloadThrowable instanceof VarInsnNode reload && reload.getOpcode() == Opcodes.ALOAD && reload.var == local
                    && rethrow != null && rethrow.getOpcode() == Opcodes.ATHROW) return true;
        }
        return false;
    }

    private static boolean hasThrowableHandlerCovering(MethodNode method, MethodInsnNode hook) {
        if (method.tryCatchBlocks == null) return false;
        int hookIndex = method.instructions.indexOf(hook);
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            if (!THROWABLE.equals(block.type)) continue;
            int start = method.instructions.indexOf(block.start);
            int end = method.instructions.indexOf(block.end);
            if (start >= 0 && end >= 0 && hookIndex >= start && hookIndex < end) return true;
        }
        return false;
    }

    private static boolean hasDamageStackFieldReadBeforePush(ClassNode owner, FieldNode field, MethodNode method, MethodInsnNode push) {
        int pushIndex = method.instructions.indexOf(push);
        for (int i = 0; i < pushIndex; i++) {
            AbstractInsnNode instruction = method.instructions.get(i);
            if (instruction instanceof FieldInsnNode access && access.getOpcode() == Opcodes.GETFIELD
                    && owner.name.equals(access.owner) && field.name.equals(access.name) && field.desc.equals(access.desc)) return true;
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
                    && "pop".equals(call.name) && STACK_POP_DESCRIPTOR.equals(call.desc)) return true;
        }
        return false;
    }

    private static AbstractInsnNode nextOpcode(AbstractInsnNode instruction) {
        for (AbstractInsnNode next = instruction == null ? null : instruction.getNext(); next != null; next = next.getNext()) {
            if (next.getOpcode() >= 0) return next;
        }
        return null;
    }

    private static Result skipped(String reason) { return new Result(Status.SKIPPED, reason); }
}
