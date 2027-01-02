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

## CI results (2027-01-02)

Run `53281385112` completed successfully on both Ubuntu and Windows. The following are the medians emitted by the benchmark; values are nanoseconds per query batch.

| OS | Entities | Queries | Java ns/batch | Rust JNI ns/batch | Java/Rust | Exact pairs |
|---|---:|---:|---:|---:|---:|---:|
| Ubuntu | 5,000 | 1 | 3,646 | 2,649 | 1.38x | 0 |
| Ubuntu | 5,000 | 8 | 195,810 | 7,260 | 26.97x | 0 |
| Ubuntu | 5,000 | 32 | 508,461 | 33,931 | 14.99x | 0 |
| Ubuntu | 20,000 | 1 | 70,865 | 1,386 | 51.12x | 0 |
| Ubuntu | 20,000 | 8 | 683,645 | 8,446 | 80.95x | 0 |
| Ubuntu | 20,000 | 32 | 3,060,799 | 47,168 | 64.89x | 1 |
| Ubuntu | 50,000 | 1 | 181,551 | 1,498 | 121.21x | 0 |
| Ubuntu | 50,000 | 8 | 1,780,320 | 11,097 | 160.44x | 2 |
| Ubuntu | 50,000 | 32 | 7,066,993 | 61,807 | 114.34x | 1 |
| Windows Server 2025 | 5,000 | 1 | 15,894 | 2,307 | 6.89x | 0 |
| Windows Server 2025 | 5,000 | 8 | 107,642 | 4,558 | 23.61x | 0 |
| Windows Server 2025 | 5,000 | 32 | 256,740 | 16,360 | 15.69x | 0 |
| Windows Server 2025 | 20,000 | 1 | 9,888 | 768 | 12.88x | 0 |
| Windows Server 2025 | 20,000 | 8 | 394,620 | 4,240 | 93.07x | 0 |
| Windows Server 2025 | 20,000 | 32 | 1,723,740 | 23,620 | 72.98x | 1 |
| Windows Server 2025 | 50,000 | 1 | 23,290 | 830 | 28.06x | 0 |
| Windows Server 2025 | 50,000 | 8 | 1,042,420 | 7,040 | 148.07x | 2 |
| Windows Server 2025 | 50,000 | 32 | 4,312,420 | 39,720 | 108.57x | 1 |

### Interpretation warning

These results show a substantial component-level advantage for this sparse synthetic workload, especially for larger query batches. They do not establish whole-server or gameplay speedup. The generated query boxes are only 32 blocks wide while entity centers are distributed across an 8,192-by-512-by-8,192 region; most queries return zero candidates (the exact pair counts above make this visible). The Java timing also shows irregularities between entity-count cases, consistent with JIT/warmup and shared-runner noise. Treat the ratios as preliminary evidence, not stable production multipliers.

Next benchmark revision should include denser and clustered populations, query boxes at several sizes, queries with meaningful candidate counts, index maintenance/update costs, and repeated dedicated-server scenarios. No gameplay query should be redirected based on these numbers alone.
