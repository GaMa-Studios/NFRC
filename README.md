# NeoForge Rust Core (NFRC)

NFRC is an experimental server-core project for Minecraft 1.21.1 on NeoForge 21.1.x. Its goal is to move suitable server-side computation into Rust while preserving the Java-facing APIs, mod compatibility, and observable game behavior expected by existing NeoForge servers and clients.

## Project goals

- Preserve the original Java API and externally observable behavior.
- Keep ordinary NeoForge clients compatible; clients should not need NFRC installed.
- Use Rust for isolated, computationally intensive server workloads where this is technically justified.
- Retain Java as the authoritative owner of Minecraft server state and orchestration.
- Support safe parallel computation with synchronized application of results on the appropriate game thread.
- Provide compatibility fallbacks to the original Java implementation where native execution is unsafe or unsupported.
- Include profiling and diagnostics for performance, allocations, threads, locks, garbage collection, entities, chunks, and mod execution.
- Target dedicated servers on Windows and Linux.

## Engineering principles

1. **Behavior before optimization.** Preserve event ordering, exceptions, side effects, deterministic behavior, and API contracts.
2. **Java remains authoritative.** Rust receives immutable snapshots and returns computed results; game-state mutations are applied through the correct Java execution context.
3. **Bounded JNI overhead.** Prefer batched data transfer over per-object JNI calls.
4. **Safe parallelism.** Do not mutate Minecraft state from arbitrary worker threads.
5. **Compatibility modes.** Subsystems may operate in Native, Hybrid, or Compatibility mode.
6. **Incremental migration.** Audit each subsystem and its mod hooks before moving work to Rust.
7. **No protocol changes without need.** Preserve the existing network protocol wherever possible.

## Initial architecture

Planned logical modules:

- `nfrc-bootstrap` — startup and native-library loading
- `nfrc-core` — lifecycle and orchestration
- `nfrc-api` — Java-facing compatibility APIs
- `nfrc-compat` — mod and subsystem fallbacks
- `nfrc-rust-bridge` — JNI boundary and data transfer
- `nfrc-engine` — native computation modules
- `nfrc-diagnostics` — profiler and diagnostics
- `nfrc-platform` — Windows and Linux integration
- `nfrc-tests` — correctness, compatibility, and performance tests

This is a proposed logical layout, not a claim that these modules have already been implemented.

## Baseline

Initial target baseline:

- Minecraft: 1.21.1
- NeoForge: 21.1.268
- Java: 21
- Rust: stable toolchain
- Deployment: dedicated server
- Operating systems: Windows and Linux

The baseline is subject to revalidation when implementation begins.

## Development status

**Initial implementation and correctness work.** The Java/Gradle bootstrap, Rust JNI ABI probe, cross-platform native smoke tests, dedicated-server lifecycle test, separate ModLauncher transformer artifact, and DamageContainer cancellation cleanup are implemented. The first Rust geometry batch API is implemented and its JNI/native and Java-fallback paths pass cross-platform smoke tests; it is not yet used by live gameplay. No performance improvement or general mod-compatibility claim is made without dedicated benchmarks and broader testing.

## License

No license has been selected yet. All rights are reserved by default unless and until a license is added.
