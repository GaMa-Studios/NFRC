# NFRC-ISSUE-001 — DamageContainer Leak: Confirmed Baseline Audit

Status: confirmed in NeoForge 21.1.268 and remediated by the NFRC companion transformer; cancelled, nested, and hook-exception paths have runtime regression coverage.

## Primary sources

- Open 1.21.1 issue: https://github.com/neoforged/NeoForge/issues/3793
- Later upstream damage-pipeline PR: https://github.com/neoforged/NeoForge/pull/3101
- Exact NFRC baseline source commit: https://github.com/neoforged/NeoForge/commit/2ffbdab6d4ef41bce895fbeb14cca0795af239f0
- Exact baseline patch: https://github.com/neoforged/NeoForge/blob/2ffbdab6d4ef41bce895fbeb14cca0795af239f0/patches/net/minecraft/world/entity/LivingEntity.java.patch

## Confirmed code path

In the 1.21.1 patch to `LivingEntity#hurt`, NeoForge pushes a new `DamageContainer` and immediately calls the incoming-damage hook. If the hook cancels the event, the method returns `false` without popping the container:

```java
this.damageContainers.push(new DamageContainer(p_21016_, p_21017_));
if (CommonHooks.onEntityIncomingDamage(this, this.damageContainers.peek())) return false;
```

The same method explicitly pops the stack on the invulnerability early-return path and at the normal method exit. The cancelled-event branch is the missing cleanup path.

The issue report describes reproducible accumulation when a mod repeatedly cancels incoming damage. The reported memory totals and production impact are upstream-reported measurements, not measurements reproduced by NFRC.

## Upstream remediation evidence

PR #3101 is merged for the later 26.1 line. Its description explicitly lists the missing pop in `LivingEntity#hurtServer` as a memory-leak fix. The PR contains several other damage-pipeline changes and is not safe to backport wholesale into 1.21.1.

The issue #3793 remains an independent 1.21.1 backport request. The exact 1.21.1 baseline patch inspected here still contains the leaking branch.

## Required NFRC remediation design

A minimal semantic fix is to pop exactly the container pushed for the cancelled incoming-damage event before returning. However, NFRC must not apply a blind text patch or blindly copy the later PR.

Before enabling a fix, NFRC must establish:
1. The exact target method and bytecode shape in the 21.1.268 development and production artifacts.
2. Whether the target is `hurt` or a transformed/split `hurtServer` method at the actual transformation stage.
3. A coremod/transformer loading mechanism that is supported by the 1.21.1 ModLauncher/FML runtime.
4. A structural bytecode matcher that fails closed if the expected instruction sequence changes.
5. Exactly-once cleanup on the cancelled branch, preserving nested/re-entrant damage stack semantics.
6. Regression tests for cancelled damage, normal damage, invulnerability cooldown, nested damage, and exceptions.
7. Runtime verification against a mod that cancels `LivingIncomingDamageEvent`.

## Implemented remediation — NFRC branch `nfrc-008-damage-container-fix`

The ModLauncher `ITransformationService` is packaged in a separate `nfrc-transformer` companion JAR. It is not placed in the main mod's service resources because doing so caused FML to classify the shared development classpath as a service and omit NFRC from the mod list.

The transformer targets only `LivingEntity#hurt(DamageSource, float): boolean`. Its matcher is fail-closed and checks the class, unique `damageContainers` field and descriptor, unique method, unique `Stack.push`, unique incoming-damage hook, push-before-hook ordering, and the cancellation branch shape.

Two cleanup paths are installed:
- If the incoming-damage hook returns `true`, the newly pushed container is popped before the original `false` return.
- If the hook throws, a narrow `Throwable` handler pops the current container and rethrows the same throwable. Nested calls therefore unwind one stack entry per invocation.

The handler does not suppress or replace exceptions. Normal damage and unrelated method behavior remain on the original path.

## Runtime regression evidence

GitHub Actions run [51614526918](https://github.com/GaMa-Studios/NFRC/actions/runs/51614526918) passed on Ubuntu and Windows. The dedicated-server test applied the transformer and verified 129 cancelled events (including a nested hit), with `damageContainers` empty afterward.

The exception-path test passed in GitHub Actions run [51619203146](https://github.com/GaMa-Studios/NFRC/actions/runs/51619203146) on Ubuntu and Windows. It intentionally throws from a `LivingIncomingDamageEvent` listener, verifies that the throwable propagates, and confirms the stack is empty before continuing with the cancelled/nested test. The final runtime report on both operating systems was `exception=propagated exceptionStack=0 cancelled=129 stackSize=0 nested=true`.

The upstream issue remains useful as provenance, but NFRC's remediation is maintained in its own compatibility transformer rather than by modifying NeoForge source or copying PR #3101 wholesale.


## Runtime bytecode confirmation — NeoForge 21.1.268

A non-mutating ModLauncher transformer was run against the actual `LivingEntity` class during the dedicated-server launch. Cross-platform CI run [51610129787](https://github.com/GaMa-Studios/NFRC/actions/runs/51610129787) completed successfully on Ubuntu and Windows and reported the same method and instruction shape on both platforms.

Observed transformed class data:

- Class: `net.minecraft.world.entity.LivingEntity`
- Field: `damageContainers`, descriptor `Ljava/util/Stack;`, access `4` (protected).
- Method: `hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z`, public, 756 ASM instructions.
- A `java/util/Stack.push(Object)` call occurs at instruction index 56.
- `CommonHooks.onEntityIncomingDamage(LivingEntity, DamageContainer)Z` occurs at index 65.
- Immediately after the hook call, the bytecode has `IFEQ`, then `ICONST_0`, then `IRETURN`. A true hook result therefore takes the fall-through cancellation branch and returns false immediately.
- The first `Stack.pop()` call in the method is at index 281; the normal-exit pop is at index 749. Neither can execute on the cancellation branch that returns immediately after the hook.

This is direct runtime evidence of the leak in the exact 21.1.268 development server transformation stage, not merely a source-patch inference. The transformer returned the original ClassNode unchanged during this audit.

The next remediation step can now target this exact method and branch. It must still use a structural matcher (not instruction indices), require the expected field type, unique hook invocation, push-before-hook, and exact conditional-return shape, and skip mutation if any check is ambiguous or absent. The fix should insert exactly one `damageContainers.pop()` on the true/cancelled branch before the `ICONST_0; IRETURN`, preserving the return value and all other paths.
