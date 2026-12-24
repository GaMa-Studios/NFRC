# NFRC Development Roadmap

This roadmap is staged so every risky change can be reviewed and reverted independently.

## Stage 0 — Repository and baseline

- [x] Initialize repository and README.
- [x] Create isolated `nfrc-001-baseline-audit` branch.
- [x] Record target version and upstream source reference.
- [ ] Revalidate exact upstream source and release artifacts.
- [ ] Create minimal NeoForge dedicated-server build.
- [ ] Add Java 21 and Rust toolchain checks to CI.
- [ ] Establish Windows and Linux build jobs.

## Stage 1 — Compatibility-first bootstrap

- [ ] Define bootstrap lifecycle and shutdown behavior.
- [ ] Add native library discovery/loading with clear diagnostics.
- [ ] Add explicit Native/Hybrid/Compatibility subsystem modes.
- [ ] Ensure missing or failed native loading selects safe Java compatibility behavior.
- [ ] Test dedicated-server startup and shutdown.

## Stage 2 — JNI contract

- [ ] Define versioned JNI boundary and error model.
- [ ] Define ownership, buffer lifetime, bounds, and cancellation rules.
- [ ] Implement batched deterministic test operation.
- [ ] Test Java/Rust round trips on Windows and Linux.
- [ ] Add ABI and native-library compatibility checks.

## Stage 3 — Diagnostics and correctness harness

- [ ] Add structured startup/runtime diagnostics.
- [ ] Add reproducible correctness tests and baseline workloads.
- [ ] Measure profiler overhead before enabling continuous profiling.
- [ ] Add subsystem mode/fallback reason reporting.

## Stage 4 — First native workload

- [ ] Select a pure computation with minimal mod hooks.
- [ ] Capture immutable input snapshots.
- [ ] Implement Rust computation and Java reference implementation.
- [ ] Differential-test outputs against Java.
- [ ] Add stale-result validation and safe application.
- [ ] Benchmark end-to-end, including snapshot and JNI costs.
- [ ] Enable by default only if correctness and measured benefit are demonstrated.

## Stage 5 — Broader subsystem audit

- [ ] Audit pathfinding, collision, AI, entities, chunks, world generation, storage, and networking independently.
- [ ] Record hooks, extension points, thread constraints, determinism, and fallback requirements.
- [ ] Port only workloads that pass correctness, compatibility, and performance gates.

## Release gate

No subsystem is considered migrated based only on a native implementation existing. It must pass regression tests, compatibility tests, platform tests, and end-to-end benchmarks against the Java reference path.
