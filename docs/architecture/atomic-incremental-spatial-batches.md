# Atomic incremental spatial batches

The incremental Java adapter previously issued separate JNI calls for changed AABBs and removed keys. Each call independently acquired the Rust index write lock, allowing concurrent readers to observe the state between the upsert and removal operations.

The atomic `apply` operation accepts:
- stable keys and packed AABBs to upsert;
- stable keys to remove.

JNI copies the arrays once per call. The Rust registry resolves the handle, acquires one exclusive index lock, validates/applies the complete upsert batch, then removes requested keys before releasing the lock. Readers therefore observe either the state before the batch or the state after it, never an intermediate state. Invalid upsert data is rejected before removals are applied.

The Java ServerLevel adapter updates its UUID/key maps only after native apply succeeds. Failed native batches remain retryable; the manager retains pending entity updates until a flush completes.

The existing separate `upsert` and `remove` APIs remain available for callers that need only one operation type. This change does not alter the broad-phase query contract or Minecraft gameplay behavior.
