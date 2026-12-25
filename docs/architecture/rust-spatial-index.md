# Rust spatial index

The experimental batch API builds an index for every JNI call. The persistent API
adds explicit native ownership while keeping the Java side authoritative.

## Persistent lifecycle

- \`PersistentSpatialIndex\` owns an opaque native handle and implements
  \`AutoCloseable\`. Callers must close it deterministically; there is no raw pointer
  exposed to Java and no Cleaner-based ownership.
- Rust allocates monotonically increasing positive handles and never reuses them.
  Exhaustion fails closed rather than wrapping and creating an ABA collision.
- A process-wide registry maps handles to \`Arc<SpatialIndex>\`. The registry mutex
  is held only to find, publish, or remove an entry.
- Queries clone the \`Arc\` under the registry lock, release the lock, then run against
  the immutable index. Multiple query threads can run concurrently.
- Snapshot replacement builds the complete new index before publishing it. Existing
  queries retain the old \`Arc\`; later queries observe the replacement.
- Destroy removes the handle. In-flight queries remain safe until their cloned
  \`Arc\` is dropped. Repeated/stale destruction and stale queries return errors;
  native memory is reclaimed when the final in-flight reference is released.
- The Java wrapper uses a read/write lifecycle lock: concurrent queries are allowed,
  while replace/close are exclusive. \`close()\` is idempotent.

## Update strategy

The first persistent version intentionally uses batched full-snapshot replacement.
Incremental per-entity cell mutation is deferred until representative measurements
show that it beats rebuild-and-swap without compromising correctness. The Java API
accepts a complete immutable snapshot, not Minecraft objects. It is not connected
to \`ServerLevel\` or gameplay.

## ServerLevel snapshot adapter

ServerLevelSpatialIndex is an experimental Java adapter for one ServerLevel.
It must be created, refreshed, queried, and closed on that world's server thread.
Each refresh walks the currently loaded entities, skips removed or foreign-level
entities, packs their AABBs into one contiguous double array, and performs one
native create/replace call for the whole snapshot. No Minecraft object crosses
JNI. The Java side retains parallel arrays of entity runtime IDs and UUIDs; the
native index returns snapshot positions, which are mapped back to those identities.

The adapter uses full snapshot replacement, not incremental per-entity updates.
Its contents are intentionally stale between refreshes; callers must choose an
explicit server-thread boundary and refresh after relevant world changes. The
adapter does not schedule itself, hook into gameplay queries, or change collision,
AI, or entity behavior. UUIDs accompany numeric entity IDs so consumers can
distinguish an entity identity from a later reuse of a runtime ID. Dimension
isolation is achieved by owning one adapter per ServerLevel.

An opt-in dedicated-server test creates an entity, captures it, moves it and
refreshes, then removes it and refreshes again. It verifies that the old
position stops matching, the new position starts matching, and removed entities
disappear from the refreshed snapshot. The test runs only when
NFRC_TEST_SPATIAL=1 is set by the disposable CI server harness.

## Validation

The Rust registry tests cover create/query/replace/destroy, stale handles, invalid
replacement preservation, and concurrent readers. The Java/JNI smoke test covers
parallel queries, replacement, failed replacement, idempotent close, and stale
handle rejection. CI runs on Linux and Windows.

The persistent benchmark is intentionally added separately from the original
rebuild-per-call benchmark. Performance claims require repeated-query workloads,
sparse and dense distributions, snapshot rebuild costs, and realistic server-side
snapshot transfer costs. This API remains experimental and is not enabled for
gameplay.
