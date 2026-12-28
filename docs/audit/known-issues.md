# Known Upstream Issues

## NFRC-ISSUE-001 — Cancelled incoming damage can retain DamageContainer

Status: needs independent reproduction and patch review.

Upstream report:
https://github.com/neoforged/NeoForge/issues/3793

Affected baseline reported by issue: NeoForge 1.21.1, including 21.1.250. The report states the relevant code remains on the 1.21.1 branch. The issue must be rechecked against the exact 21.1.268 source before treating it as confirmed for NFRC's pinned baseline.

### Reported mechanism

The patched `LivingEntity#hurt` path pushes a `DamageContainer` onto the entity's `damageContainers` stack and then calls `CommonHooks.onEntityIncomingDamage(...)`. If the hook cancels incoming damage, the method returns `false` immediately. The reported path does not pop the just-pushed container before returning.

The issue author reports retained containers and associated maps accumulating during repeated cancelled damage events. The issue includes a high-volume server observation; those measurements are upstream-reported and have not been reproduced by NFRC.

### Required investigation

Before changing code:
1. Inspect the complete `LivingEntity#hurt` method and every exit after the push.
2. Check nested/re-entrant damage calls and stack semantics.
3. Check exception paths and whether cleanup is guaranteed.
4. Compare the 1.21.1 source at the exact NFRC baseline commit.
5. Inspect the later upstream fix referenced by the issue and establish the minimal semantic change.
6. Add a regression test that repeatedly cancels incoming damage and asserts the container stack returns to its prior depth.
7. Verify ordinary damage, invulnerability cooldown, nested damage, and thrown exceptions.

### Patch policy

Do not apply a blind extra `pop()`. A fix must guarantee exactly-once cleanup for the pushed container on every relevant exit without removing an outer container during nested calls. Keep the fix in an isolated commit with a regression test so it can be reverted independently.
