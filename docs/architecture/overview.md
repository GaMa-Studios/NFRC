# NFRC Architecture Overview

Status: architecture baseline with the first Rust geometry batch API implemented and cross-platform smoke-tested.

## Authority boundary

The Java side remains the authoritative owner of Minecraft and NeoForge runtime state. NFRC must not create a second independently mutable world/entity state model.

The initial execution boundary is:

1. Java captures an immutable, bounded snapshot of inputs.
2. Java submits a batch to a native subsystem.
3. Rust performs deterministic or explicitly controlled computation over that snapshot.
4. Rust returns results plus enough identity/version information to validate them.
5. Java validates freshness and applies accepted results on the required server/game thread.

A result based on stale world, entity, chunk, or configuration state must be discarded or recomputed rather than applied blindly.

## Execution modes

Every migrated subsystem should support an explicit mode:

- **Native** — computation is performed by Rust.
- **Hybrid** — Rust handles isolated computation while Java retains integration-sensitive logic.
- **Compatibility** — the original Java path is used.

Mode selection must be observable in diagnostics. Fallbacks must preserve correctness and must not silently swallow errors.

## Initial subsystem order

The order below is a research priority, not a promise that each subsystem will be ported:

1. Pure math and geometry helpers with stable inputs/outputs.
2. Spatial indexes and broad-phase query helpers.
3. Pathfinding calculations after auditing navigation hooks and dynamic world inputs.
4. Collision calculations after auditing block/entity shapes and mod hooks.
5. Selected AI calculations only where behavior can be preserved.
6. Chunk/world work only after profiling and a detailed concurrency audit.

The main server tick, event bus dispatch, and arbitrary mod callbacks are not initial Rust-port targets.

## JNI boundary

- Batch data across the JNI boundary.
- Avoid one JNI call per entity, block, or collection element.
- Define explicit ownership and lifetime rules for every native buffer.
- Validate lengths, identifiers, versions, and bounds at the boundary.
- Convert native failures into well-defined Java errors/fallback decisions.
- Never retain raw Java object references in Rust beyond a documented, safe JNI lifetime.

## Concurrency

Parallelize pure computation, not mutation of live Minecraft state. Worker tasks consume immutable snapshots. Results are applied through the correct Java execution context and must respect server lifecycle, cancellation, shutdown, and task ordering requirements.

## Compatibility constraints

Before enabling a native path, audit:
- NeoForge events and hooks.
- Mod-added subclasses and overridden methods.
- Capabilities and attachments.
- Dynamic block and entity collision shapes.
- Random-number sources and determinism.
- Thread-affinity assumptions.
- Exceptions, side effects, and callback ordering.
- Serialization and network-visible behavior.

A subsystem must remain in Compatibility mode if these constraints cannot be preserved.

## Diagnostics

The planned profiler should expose:
- CPU time and wall time.
- Self-time and inclusive-time for modded execution.
- Allocation and garbage-collection activity.
- Thread/task activity and queue latency.
- Lock contention.
- Entity and chunk workload attribution.
- Native/Java/fallback mode and fallback reasons.

Profiler overhead must be measured and controllable.
