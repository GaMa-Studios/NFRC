# Batched Rust spatial index

An immutable Java-owned packed AABB snapshot is transferred in one JNI call with a batch of query AABBs. Rust builds a uniform grid, performs exact AABB tests, and returns compact (queryIndex, snapshotIndex) pairs. No Minecraft objects or mutable world state cross JNI.

- Grid cell size: 16 world units.
- AABBs spanning more than 4096 cells go into an oversized side list.
- Queries spanning more than 4096 cells use a complete scan to avoid missing candidates.
- Candidate indices are sorted and deduplicated; output is deterministic.
- Touching faces alone are not intersections.
- Invalid, non-finite, inverted, malformed, or out-of-range inputs are rejected.

The first JNI version rebuilds the index on each call intentionally. It measures transfer + index construction + query + result transfer and avoids introducing native pointer handles/lifetime hazards before a baseline exists. Java remains the compatibility/reference path. No gameplay hook or automatic native selection is enabled.


## Cross-platform CI validation

Workflow [51734016495](https://github.com/GaMa-Studios/NFRC/actions/runs/51734016495) passed on Ubuntu and Windows. It includes NeoForge build, damage-transformer tests, Rust unit tests, native build, JNI loading, existing geometry benchmark, spatial-index differential smoke test, Java compatibility fallback, and dedicated-server startup/shutdown.

The spatial smoke test compared exact ordered pair arrays for 12,000 entities and 384 queries. Both platforms reported 4 matching pairs, verified defensive copying of the Java snapshot, and exercised oversized-box/query fallback.

Informational end-to-end timing for that sparse workload:

| Platform | Java brute-force reference | Rust JNI (snapshot transfer + index build + query + result transfer) | Relative result |
|---|---:|---:|---:|
| Ubuntu Linux | 13.08 ms | 3.40 ms | 3.85x faster |
| Windows Server 2025 | 11.90 ms | 5.24 ms | 2.27x faster |

These numbers are shared-runner observations, not stable production benchmarks. The Java reference is a brute-force scan and allocates boxed result pairs; the Rust path uses a spatial grid. This compares algorithms plus runtime overhead, not Rust versus Java for identical algorithms. Only four pairs were returned in this sparse fixture. Dense workloads, different entity/query distributions, repeated queries against one retained index, allocation pressure, and real server snapshots still need evaluation.

No gameplay subsystem uses this index. Java remains authoritative, and the native API remains explicitly experimental.
