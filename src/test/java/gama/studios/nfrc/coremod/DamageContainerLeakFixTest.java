package gama.studios.nfrc.coremod;

import java.util.concurrent.atomic.AtomicInteger;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Lightweight executable regression tests for the fail-closed ASM matcher. */
public final class DamageContainerLeakFixTest {
    private static final String CONTAINER = "net/neoforged/neoforge/common/damagesource/DamageContainer";
    private static final String CONSTRUCTOR = "(Lnet/minecraft/world/damagesource/DamageSource;F)V";

    private DamageContainerLeakFixTest() {}

    public static void main(String[] args) {
        testCancelledBranchGetsOnePop();
        testSecondApplicationIsIdempotent();
        testWrongFieldTypeFailsClosed();
        testMissingHookFailsClosed();
        testDuplicateHookFailsClosed();
        testUnexpectedBranchFailsClosed();
        testMissingPushFailsClosed();
        System.out.println("NFRC DamageContainerLeakFix tests passed");
    }

    private static void testCancelledBranchGetsOnePop() {
        ClassNode owner = fixture();
        DamageContainerLeakFix.Result result = DamageContainerLeakFix.apply(owner);
        check(result.status() == DamageContainerLeakFix.Status.APPLIED, "expected matcher to apply: " + result);
        MethodNode method = hurt(owner);
        MethodInsnNode hook = findHook(method);
        org.objectweb.asm.tree.AbstractInsnNode branch = nextOpcode(hook);
        check(branch instanceof JumpInsnNode jump && jump.getOpcode() == Opcodes.IFEQ, "expected IFEQ after hook");
        org.objectweb.asm.tree.AbstractInsnNode load = nextOpcode(branch);
        check(load instanceof VarInsnNode var && var.getOpcode() == Opcodes.ALOAD && var.var == 0, "cleanup must start with ALOAD 0 on fallthrough");
        check(countPops(method) == 2, "expected one inserted cancellation pop plus one pre-existing normal-exit pop");
        check(result.reason().contains("cancelled branch"), "unexpected apply reason");
    }

    private static void testSecondApplicationIsIdempotent() {
        ClassNode owner = fixture();
        check(DamageContainerLeakFix.apply(owner).status() == DamageContainerLeakFix.Status.APPLIED, "first apply failed");
        DamageContainerLeakFix.Result second = DamageContainerLeakFix.apply(owner);
        check(second.status() == DamageContainerLeakFix.Status.ALREADY_APPLIED, "second apply was not recognized as already applied: " + second);
        check(countPops(hurt(owner)) == 2, "idempotent pass inserted a duplicate pop");
    }

    private static void testWrongFieldTypeFailsClosed() {
        ClassNode owner = fixture();
        owner.fields.getFirst().desc = "Ljava/lang/Object;";
        check(DamageContainerLeakFix.apply(owner).status() == DamageContainerLeakFix.Status.SKIPPED, "wrong field descriptor must skip");
        check(countPops(hurt(owner)) == 1, "wrong field descriptor must not mutate bytecode");
    }

    private static void testMissingHookFailsClosed() {
        ClassNode owner = fixture();
        MethodNode method = hurt(owner);
        method.instructions.remove(findHook(method));
        check(DamageContainerLeakFix.apply(owner).status() == DamageContainerLeakFix.Status.SKIPPED, "missing hook must skip");
        check(countPops(method) == 1, "missing hook must not mutate bytecode");
    }

    private static void testDuplicateHookFailsClosed() {
        ClassNode owner = fixture();
        MethodNode method = hurt(owner);
        method.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, DamageContainerLeakFix.HOOK_OWNER,
                DamageContainerLeakFix.HOOK_NAME, DamageContainerLeakFix.HOOK_DESCRIPTOR, false));
        check(DamageContainerLeakFix.apply(owner).status() == DamageContainerLeakFix.Status.SKIPPED, "duplicate hook must skip");
        check(countPops(method) == 1, "duplicate hook must not mutate bytecode");
    }

    private static void testUnexpectedBranchFailsClosed() {
        ClassNode owner = fixture();
        MethodNode method = hurt(owner);
        JumpInsnNode branch = (JumpInsnNode) nextOpcode(findHook(method));
        method.instructions.set(branch, new JumpInsnNode(Opcodes.IFNE, branch.label));
        check(DamageContainerLeakFix.apply(owner).status() == DamageContainerLeakFix.Status.SKIPPED, "unexpected branch opcode must skip");
        check(countPops(method) == 1, "unexpected branch must not mutate bytecode");
    }

    private static void testMissingPushFailsClosed() {
        ClassNode owner = fixture();
        MethodNode method = hurt(owner);
        for (org.objectweb.asm.tree.AbstractInsnNode instruction : method.instructions.toArray()) {
            if (instruction instanceof MethodInsnNode call && "push".equals(call.name)) {
                method.instructions.remove(call);
            }
        }
        check(DamageContainerLeakFix.apply(owner).status() == DamageContainerLeakFix.Status.SKIPPED, "missing push must skip");
        check(countPops(method) == 1, "missing push must not mutate bytecode");
    }

    private static ClassNode fixture() {
        ClassNode owner = new ClassNode();
        owner.name = DamageContainerLeakFix.TARGET_CLASS;
        owner.fields.add(new FieldNode(Opcodes.ACC_PROTECTED, DamageContainerLeakFix.FIELD_NAME,
                DamageContainerLeakFix.FIELD_DESCRIPTOR, null, null));

        MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC, "hurt", DamageContainerLeakFix.HURT_DESCRIPTOR, null, null);
        method.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        method.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, owner.name, DamageContainerLeakFix.FIELD_NAME, DamageContainerLeakFix.FIELD_DESCRIPTOR));
        method.instructions.add(new TypeInsnNode(Opcodes.NEW, CONTAINER));
        method.instructions.add(new InsnNode(Opcodes.DUP));
        method.instructions.add(new VarInsnNode(Opcodes.ALOAD, 1));
        method.instructions.add(new VarInsnNode(Opcodes.FLOAD, 2));
        method.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, CONTAINER, "<init>", CONSTRUCTOR, false));
        method.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Stack", "push",
                "(Ljava/lang/Object;)Ljava/lang/Object;", false));
        method.instructions.add(new InsnNode(Opcodes.POP));
        method.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        method.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, owner.name, DamageContainerLeakFix.FIELD_NAME, DamageContainerLeakFix.FIELD_DESCRIPTOR));
        method.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Stack", "peek", "()Ljava/lang/Object;", false));
        method.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, DamageContainerLeakFix.HOOK_OWNER,
                DamageContainerLeakFix.HOOK_NAME, DamageContainerLeakFix.HOOK_DESCRIPTOR, false));
        LabelNode continueDamage = new LabelNode();
        method.instructions.add(new JumpInsnNode(Opcodes.IFEQ, continueDamage));
        method.instructions.add(new InsnNode(Opcodes.ICONST_0));
        method.instructions.add(new InsnNode(Opcodes.IRETURN));
        method.instructions.add(continueDamage);
        method.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        method.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, owner.name, DamageContainerLeakFix.FIELD_NAME, DamageContainerLeakFix.FIELD_DESCRIPTOR));
        method.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Stack", "pop", "()Ljava/lang/Object;", false));
        method.instructions.add(new InsnNode(Opcodes.POP));
        method.instructions.add(new InsnNode(Opcodes.ICONST_1));
        method.instructions.add(new InsnNode(Opcodes.IRETURN));
        owner.methods.add(method);
        return owner;
    }

    private static MethodNode hurt(ClassNode owner) {
        return owner.methods.stream().filter(method -> "hurt".equals(method.name)).findFirst().orElseThrow();
    }

    private static MethodInsnNode findHook(MethodNode method) {
        return java.util.Arrays.stream(method.instructions.toArray())
                .filter(MethodInsnNode.class::isInstance).map(MethodInsnNode.class::cast)
                .filter(call -> DamageContainerLeakFix.HOOK_NAME.equals(call.name)).findFirst().orElseThrow();
    }

    private static int countPops(MethodNode method) {
        AtomicInteger count = new AtomicInteger();
        for (org.objectweb.asm.tree.AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof MethodInsnNode call && "java/util/Stack".equals(call.owner) && "pop".equals(call.name)) {
                count.incrementAndGet();
            }
        }
        return count.get();
    }

    private static org.objectweb.asm.tree.AbstractInsnNode nextOpcode(org.objectweb.asm.tree.AbstractInsnNode instruction) {
        for (org.objectweb.asm.tree.AbstractInsnNode next = instruction.getNext(); next != null; next = next.getNext()) {
            if (next.getOpcode() >= 0) return next;
        }
        return null;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
