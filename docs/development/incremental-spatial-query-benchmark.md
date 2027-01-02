# Representative Incremental Spatial Query Benchmark

## Purpose

Version 2 extends the initial sparse benchmark with clustered and dense entity populations, three query widths, and both single-query and eight-query batches. It compares the complete `IncrementalSpatialIndex.query` JNI path against a Java brute-force AABB reference.

This is still a query-kernel benchmark, not a live Minecraft ServerLevel benchmark. It does not include entity-object resolution, NeoForge hooks/predicates, lifecycle maintenance, tick scheduling, or compatibility fallback. It must not be presented as proof of a gameplay TPS/MSPT improvement.

## Workloads

- Entity populations: 5,000, 20,000, and 50,000.
- Layouts:
  - `sparse`: entities spread across an 8,192 × 512 × 8,192 region.
  - `clustered`: entities distributed among 16 local clusters.
  - `dense`: entities distributed in a 512 × 256 × 512 region.
- Query widths: 8, 32, and 128 blocks on each axis.
- Query batch sizes: 1 and 8.

For each workload, the benchmark:
- builds the native index once before timing;
- checks exact ordered (queryIndex, stableKey) pair parity before timing;
- warms both implementations;
- collects five alternating timing samples and reports the median;
- reports nanoseconds per individual query, exact pair count, and pairs per query;
- checks a timed checksum for Java/native consistency.

There are 54 workload combinations. No timing threshold gates CI because hosted runners are shared and noisy.

## Interpretation

- `java_ns_query`: median Java brute-force batch time divided by query count.
- `rust_jni_ns_query`: median full JNI batch time divided by query count, including input array transfer, Rust grid traversal and exact AABB filtering, output allocation/transfer, and Java return handling.
- `java_over_native`: Java time divided by Rust JNI time; above 1.0 means Rust JNI was faster in that run.
- `exact_pairs` and `pairs_per_query`: make workload selectivity visible. A large result set increases native output allocation and transfer cost and prevents interpreting only empty-query wins.

## Required next gate

Even a repeatable query-kernel advantage does not justify redirecting a gameplay query. Before that, benchmark and verify the full pipeline:
1. lifecycle/AABB snapshot maintenance and JNI update batches;
2. stable-key to live entity resolution;
3. Java-side exact filtering and original NeoForge/mod predicates;
4. compatibility fallback and server tick overhead;
5. representative dedicated-server workloads against an identical clean NeoForge baseline.

The native index remains an observational broad-phase candidate structure. Do not intercept vanilla gameplay queries until exact semantic parity (including NeoForge-specific entity candidates) and end-to-end improvement are demonstrated.

## Results

Results will be added after the NFRC-036 CI run completes on both Ubuntu and Windows. Until then, no performance conclusion is drawn from this revision.
