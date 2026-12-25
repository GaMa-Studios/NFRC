# JNI transfer-overhead experiment

The experimental AABB JNI method now receives query bounds as primitive arguments rather than a second Java array. The candidate array and output array remain batched. Java remains the default implementation pending repeatable dedicated-hardware evidence.

## CI result

Workflow run [51732675701](https://github.com/GaMa-Studios/NFRC/actions/runs/51732675701) passed on Ubuntu and Windows. The full build, transformer tests, Rust tests, native library build, JNI differential smoke test, benchmark, compatibility fallback, and dedicated-server lifecycle all passed.

The primitive-argument experiment did not remove the JNI bottleneck. At 32,768 AABBs, median results were:

| OS | Java ns/batch | JNI/Rust ns/batch | JNI slowdown |
|---|---:|---:|---:|
| Ubuntu Linux | 158,482.8 | 317,463.5 | 2.00x |
| Windows Server 2025 | 122,303.5 | 247,213.5 | 2.02x |

JNI was slower at every tested batch size (1 through 32,768) on both operating systems. At batch size 1, the JNI path cost roughly 7–12 times as much as Java. The primitive query arguments did not materially improve the end-to-end result.

These are shared-runner directional measurements, not production benchmarks. The result is sufficient to reject this particular JNI AABB bridge as a gameplay optimization in its current form.

## Decision

- Keep Java as the only selected implementation for this AABB operation.
- Retain native geometry only as an experimental correctness/interop test.
- Do not add a runtime batch-size threshold; neither OS showed a crossover.
- Stop spending time shaving individual JNI array transfers for this operation.
- For the next Rust candidate, choose a coarser-grained workload that performs substantial work per native call and returns compact results, such as a spatial-index query over a reusable immutable snapshot. Benchmark snapshot construction, query, and result application separately.
