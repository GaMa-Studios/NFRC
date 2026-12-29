package gama.studios.nfrc.coremod;

import java.util.concurrent.atomic.AtomicInteger;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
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
import org.objectweb.asm.tree.TryCatchBlockNode;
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
        testHookExceptionGetsCleanupAndRethrow();
        testUnrecognizedHookExceptionHandlerFailsClosed();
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
        check(countPops(method) == 3, "expected cancellation, exception-handler, and pre-existing normal-exit pops");
        check(method.tryCatchBlocks.size() == 1, "expected one hook exception cleanup handler");
        check(result.reason().contains("cancelled branch"), "unexpected apply reason");
    }

    private static void testSecondApplicationIsIdempotent() {
        ClassNode owner = fixture();
        check(DamageContainerLeakFix.apply(owner).status() == DamageContainerLeakFix.Status.APPLIED, "first apply failed");
        DamageContainerLeakFix.Result second = DamageContainerLeakFix.apply(owner);
        check(second.status() == DamageContainerLeakFix.Status.ALREADY_APPLIED, "second apply was not recognized as already applied: " + second);
        check(countPops(hurt(owner)) == 3, "idempotent pass inserted a duplicate pop");
        check(hurt(owner).tryCatchBlocks.size() == 1, "idempotent pass inserted a duplicate exception handler");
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


    private static void testHookExceptionGetsCleanupAndRethrow() {
        ClassNode owner = fixture();
        DamageContainerLeakFix.Result result = DamageContainerLeakFix.apply(owner);
        check(result.status() == DamageContainerLeakFix.Status.APPLIED, "exception cleanup apply failed: " + result);
        MethodNode method = hurt(owner);
        check(method.tryCatchBlocks.size() == 1, "expected exactly one exception handler");
        TryCatchBlockNode block = method.tryCatchBlocks.getFirst();
        check("java/lang/Throwable".equals(block.type), "handler must catch Throwable to guarantee cleanup before propagation");
        check(method.instructions.indexOf(block.start) < method.instructions.indexOf(findHook(method)), "handler range must begin before the hook");
        check(method.instructions.indexOf(block.end) > method.instructions.indexOf(findHook(method)), "handler range must end after the hook");
        check(hasPopAndRethrowHandler(method, block), "exception handler must pop exactly once and rethrow the same Throwable");

        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        owner.accept(writer);
        byte[] bytecode = writer.toByteArray();
        check(bytecode.length > 0, "transformed class must be writable with recomputed frames");
        new ClassReader(bytecode).accept(new ClassNode(), 0);
    }

    private static void testUnrecognizedHookExceptionHandlerFailsClosed() {
        ClassNode owner = fixture();
        MethodNode method = hurt(owner);
        LabelNode start = new LabelNode();
        LabelNode end = new LabelNode();
        LabelNode handler = new LabelNode();
        MethodInsnNode hook = findHook(method);
        method.instructions.insertBefore(hook, start);
        method.instructions.insert(hook, end);
        method.instructions.add(handler);
        method.instructions.add(new InsnNode(Opcodes.ATHROW));
        method.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, "java/lang/Throwable"));
        DamageContainerLeakFix.Result result = DamageContainerLeakFix.apply(owner);
        check(result.status() == DamageContainerLeakFix.Status.SKIPPED, "unrecognized existing hook handler must fail closed");
        check(countPops(method) == 1, "unrecognized handler must not mutate cleanup paths");
    }

    private static boolean hasPopAndRethrowHandler(MethodNode method, TryCatchBlockNode block) {
        org.objectweb.asm.tree.AbstractInsnNode first = nextOpcode(block.handler);
        if (!(first instanceof VarInsnNode store) || store.getOpcode() != Opcodes.ASTORE) return false;
        int local = store.var;
        org.objectweb.asm.tree.AbstractInsnNode loadThis = nextOpcode(first);
        org.objectweb.asm.tree.AbstractInsnNode field = nextOpcode(loadThis);
        org.objectweb.asm.tree.AbstractInsnNode pop = nextOpcode(field);
        org.objectweb.asm.tree.AbstractInsnNode discard = nextOpcode(pop);
        org.objectweb.asm.tree.AbstractInsnNode reload = nextOpcode(discard);
        org.objectweb.asm.tree.AbstractInsnNode rethrow = nextOpcode(reload);
        return loadThis instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD && load.var == 0
                && field instanceof FieldInsnNode access && access.getOpcode() == Opcodes.GETFIELD
                && DamageContainerLeakFix.FIELD_NAME.equals(access.name)
                && pop instanceof MethodInsnNode call && "pop".equals(call.name)
                && discard != null && discard.getOpcode() == Opcodes.POP
                && reload instanceof VarInsnNode loadThrowable && loadThrowable.getOpcode() == Opcodes.ALOAD && loadThrowable.var == local
                && rethrow != null && rethrow.getOpcode() == Opcodes.ATHROW;
    }

    private static ClassNode fixture() {
        ClassNode owner = new ClassNode();
        owner.version = Opcodes.V17;
        owner.name = DamageContainerLeakFix.TARGET_CLASS;
        owner.fields.add(new FieldNode(Opcodes.ACC_PROTECTED, DamageContainerLeakFix.FIELD_NAME,
                DamageContainerLeakFix.FIELD_DESCRIPTOR, null, null));

        MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC, "hurt", DamageContainerLeakFix.HURT_DESCRIPTOR, null, null);
        method.maxLocals = 3;
        method.maxStack = 4;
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
        method.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        method.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, owner.name, DamageContainerLeakFix.FIELD_NAME, DamageContainerLeakFix.FIELD_DESCRIPTOR));
        method.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Stack", "peek", "()Ljava/lang/Object;", false));
        method.instructions.add(new TypeInsnNode(Opcodes.CHECKCAST, CONTAINER));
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
