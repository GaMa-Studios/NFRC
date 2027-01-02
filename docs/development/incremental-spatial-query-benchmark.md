# Incremental Spatial Query Benchmark

## Purpose

This benchmark compares one complete `IncrementalSpatialIndex.query` call (JNI input transfer, Rust uniform-grid lookup, exact AABB checks, JNI output allocation/transfer, and Java return handling) against a Java brute-force reference over the same immutable packed AABB snapshot.

It is a query-kernel benchmark, not a live Minecraft server benchmark. It does not include `IncrementalServerLevelSpatialIndex` UUID/key resolution, entity-object lookup, NeoForge hooks, predicates, or server tick scheduling. It must not be presented as proof of a gameplay TPS improvement.

## Workloads

Deterministic snapshots contain 5,000, 20,000, and 50,000 entities. Each entity receives a stable ascending key and a small AABB distributed through a broad 3D area. Each workload tests batches of 1, 8, and 32 query AABBs.

For every workload:

- The native index is populated once before measurement.
- The Java brute-force reference and Rust JNI index are required to return identical sorted `(queryIndex, stableKey)` pairs before timing.
- Both paths are warmed up.
- Seven timing samples are collected, alternating which implementation runs first.
- The median nanoseconds per query batch is reported.
- A descriptive Java/native ratio is printed; no timing threshold gates CI.

The Java reference performs the same strict AABB overlap checks and emits pairs in query/key order. The native call returns its actual pair array, so JNI output allocation and transfer are included.

## Interpretation

- `java_bruteforce_ns_batch`: time to scan every entity AABB for all queries in the batch.
- `rust_jni_grid_ns_batch`: full JNI call through the indexed Rust broad-phase and exact AABB filtering.
- `java_over_native`: Java time divided by native time. Above 1.0 means the Rust JNI query was faster in that run; below 1.0 means it was slower.
- `exact_pairs`: result pair count, printed to make workload selectivity visible.

A result is meaningful only alongside its entity count, query count, OS, and JVM. GitHub-hosted runners are shared and noisy; compare repeated runs and treat small differences as inconclusive.

## Limits and next benchmark stage

This benchmark excludes index construction and update maintenance because it isolates query cost. It also excludes Java candidate-to-entity resolution and final vanilla/NeoForge predicates. The next performance gate must add a representative ServerLevel workload and measure the full cost of:

1. entity lifecycle and AABB snapshot maintenance;
2. JNI update batches;
3. JNI query batches;
4. stable-key to current entity resolution;
5. exact Java AABB filtering and original predicates;
6. compatibility fallback and server tick overhead.

Do not route a gameplay query through Rust unless the end-to-end measurement shows a repeatable improvement while preserving exact result parity.
