# Incremental ServerLevel spatial lifecycle

## Ownership and identity

Each loaded server dimension owns one `IncrementalServerLevelSpatialIndex` alongside the immutable snapshot adapter. The Rust index stores stable positive 64-bit keys. Java owns the mapping from entity UUID to stable key and from stable key to the latest runtime entity ID. Runtime IDs are never used as native keys because they may be reused.

Keys are allocated monotonically for the lifetime of one dimension index. They are not reused after entity removal. A dimension unload closes both native indexes; a later load creates a fresh key namespace.

## Update paths

- Initial level registration and lifecycle reconciliation enumerate `ServerLevel.getAllEntities()` on the server thread. Only new entities, changed AABBs, and removed keys are sent to Rust.
- `EntityTickEvent.Post` records the latest entity state in a per-level UUID map. At `ServerTickEvent.Post`, updates are deduplicated and sent to Rust in one batched upsert and one batched removal call per level. Unchanged bounds are skipped.
- Entity join/leave and chunk load/unload events mark the level dirty. The end-of-tick reconciliation coalesces those notifications and repairs missed or bulk lifecycle changes.
- Cross-dimension transfer is represented as removal from the source index and insertion into the destination index. The stable key is local to a dimension index; transfer receives a new destination key.

## Threading

All access to `ServerLevel`, entity identity, and Java-side maps is confined to the owning server thread. Rust owns only numeric AABBs and stable keys. Native query calls may be concurrent at the JNI wrapper level, but this ServerLevel adapter intentionally remains server-thread confined until an immutable query snapshot and result-application contract are introduced.

## Query contract

Queries return sorted pairs of query index and stable key. Java resolves keys to UUID/runtime entity identity after JNI returns. Rust does not dereference Minecraft objects and cannot mutate world state.

The index is a broad-phase candidate generator. Callers must still apply the relevant exact gameplay predicate on the server thread. This implementation is not yet wired into vanilla collision, entity targeting, or pathfinding.

## Validation

The opt-in dedicated-server probe verifies:
- entity join inserts a stable key;
- a post-tick movement update moves the indexed AABB without changing that key;
- entity removal removes the key;
- cross-dimension transfer removes the source UUID and inserts it into the destination index.

These are lifecycle correctness checks, not performance claims. Full-world reconciliation still scans the loaded entity set when lifecycle events mark a dimension dirty; ordinary per-entity movement uses targeted updates.
