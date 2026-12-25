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
