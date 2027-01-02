# Entity query broad-phase parity audit

Status: design/audit only. No gameplay query is routed through the Rust index by this change.

Target runtime: Minecraft 1.21.1, NeoForge 21.1.268, Java 21.

## Current NFRC boundary

The incremental Rust index currently mirrors loaded entities from each `ServerLevel` and exposes batched AABB candidate queries through `IncrementalServerLevelSpatialIndex.query(List<AABB>)`.

The adapter is server-thread confined. Rust stores stable keys and AABBs; Java retains the UUID/runtime-ID mapping. The index is currently observational infrastructure: it is not called by vanilla entity lookup, collision, targeting, or pathfinding code.

This distinction is intentional. A candidate query is not equivalent to a vanilla entity query.

## Candidate integration seam

The safest first gameplay seam to investigate is an entity-only broad-phase for AABB-based entity queries, not a replacement for collision resolution.

Proposed flow:

1. On the server thread, receive the original query AABB and capture the relevant immutable query data.
2. Batch multiple query AABBs where a caller naturally performs a group of queries. Do not introduce one JNI call per candidate or per entity.
3. Ask Rust for a superset of entity keys whose indexed AABBs intersect the query AABBs.
4. Resolve candidate keys back to entities in Java, on the server thread, and discard stale/missing entities.
5. Apply the original Java-side exact AABB test and preserve the original type checks, predicates, ordering, and side effects.
6. If the native index is unavailable, stale, incompatible, or cannot prove candidate completeness, execute the original Java path.

Rust must never decide the final entity result or execute a mod-provided predicate.

## Required semantic parity

Before any call site can use this seam, its exact Minecraft 1.21.1 implementation and NeoForge patches must be inspected. The audit must record, per method/call site:

- Whether the query includes the supplied excluded entity, and when exclusion occurs.
- Whether the broad-phase is based on entity bounding boxes, hitboxes, or another shape.
- Exact AABB boundary semantics (touching faces/edges/corners, zero-volume boxes, NaN/infinite inputs).
- Removed, unloaded, spectator, passenger, multipart, and other entity inclusion rules.
- Entity-type/class filtering and the exact point at which it occurs.
- Predicate invocation count and order, including whether predicates can have side effects or throw.
- Result ordering guarantees or observable iteration order.
- Any NeoForge event, capability, or mod hook executed before/after or during enumeration.
- Whether the query can execute on a client, a non-server Level, or a thread other than the server thread.

Do not assume all methods named `getEntities` share identical behavior. Do not globally replace `EntityGetter` or `Level` methods based only on a common signature.

## Compatibility constraints

- Keep block collision, voxel shapes, dynamic block shapes, entity collision response, and narrow-phase tests in the original Java implementation.
- Do not skip NeoForge events, capabilities, predicates, or mod overrides.
- Do not change the network protocol or expose native state to clients.
- Keep a per-level Java fallback and a runtime kill switch for the experimental query path.
- Do not run entity or world access from Rust or worker threads.
- Native candidates must be a conservative superset. False positives are acceptable; false negatives are not.
- A failed native query must not return a partial result as if it were complete.

## Correctness test plan

Before enabling any production call site:

1. Build a Java brute-force reference over the same immutable entity-AABB snapshot.
2. Generate deterministic randomized entity snapshots and query AABBs, including negative coordinates, cell boundaries, large boxes, degenerate boxes, and oversized-grid fallback cases.
3. Compare the Rust candidate set with the brute-force expected intersection set. Require zero false negatives; permit and count false positives.
4. Test stale keys, entity removal, movement, runtime-ID reuse, dimension transfer, and chunk unload/reload.
5. Test that Java exact filtering produces the same final ordered results as the original implementation.
6. Add dedicated-server GameTests for the selected call site and run both Windows and Linux CI.
7. Benchmark end-to-end cost, including snapshot maintenance, JNI batching, key-to-entity resolution, Java filtering, and fallback. Do not report Rust kernel-only speedup as gameplay speedup.

## Current findings and limits

- The existing index has stable keys and batched query support, but its current API returns candidate metadata rather than a canonical ordered entity result.
- `IncrementalServerLevelSpatialIndex.query` resolves stable keys through Java's tracked-key map. A gameplay adapter still needs to resolve and validate the current entity object, then reproduce the target call site's exact semantics.
- The manager currently receives entity post-tick callbacks and compares AABBs to avoid queuing unchanged entities. This is not proof that every entity mutation path is observed; lifecycle reconciliation remains necessary.
- The existing `refresh()` path enumerates `ServerLevel.getAllEntities()`. It is a correctness reconciliation mechanism, not a suitable per-query implementation.
- No production query interception is approved by this audit. The next implementation step must be selected only after inspecting the exact 21.1.268 mapped sources/patches and identifying a narrow, testable call site.

## Exit criteria

This audit is complete only when one concrete call site has:
- an exact source-level semantic description for NeoForge 21.1.268;
- an explicit list of relevant NeoForge/mod hooks;
- a Java fallback path;
- a differential parity test with zero false negatives;
- a dedicated-server integration test;
- an end-to-end benchmark demonstrating a benefit under representative workloads.

Until then, the Rust index remains an independently tested broad-phase component and is not part of vanilla gameplay query execution.
