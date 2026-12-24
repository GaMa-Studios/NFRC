# Geometry Benchmark Methodology

## Purpose

Measure the complete Java-to-Rust JNI batch call against a Java reference implementation with the same public input validation and output contract. The native measurement intentionally includes JNI array transfer, Rust-side validation, native temporary allocations, and output transfer. It is not a kernel-only comparison.

## Workloads

The benchmark uses deterministic, pre-generated AABB snapshots with batch sizes 1, 8, 32, 128, 512, 2048, 8192, and 32768. Each batch is compared against the same query box. Inputs and output arrays are reused between iterations so the measured call does not include workload generation.

For each batch size:
- Java and native results are compared before timing.
- Both paths receive warm-up iterations.
- Five samples are collected for each implementation, alternating measurement order.
- Warm-up is scaled by batch size, targeting at least 1000 calls per path and up to roughly ten million candidate checks.
- The median nanoseconds per batch is reported.
- A Java/native time ratio is printed as descriptive data only.

There is no CI pass/fail threshold based on timing. Shared GitHub-hosted runners are noisy and are not suitable for accepting or rejecting an optimization based on a single run.

## Correctness gate

The JNI smoke test also compares the Java and native paths over 4096 deterministic randomized AABBs, and covers face-touching boxes, invalid non-finite coordinates, and output-array tail preservation. The same smoke test runs with native loading enabled and with the Java compatibility fallback.

## Interpretation

- `java_ns_op`: median time for one Java batch call.
- `native_jni_ns_op`: median time for one full JNI/Rust batch call.
- `java_over_native`: Java median divided by native median. Values above 1 indicate the measured native path was faster in that run; values below 1 indicate it was slower.

A result is not a production performance claim. Repeat on dedicated, otherwise idle hardware with multiple JVM forks, longer warm-up, representative server snapshots, and allocation/GC profiling before deciding whether to route gameplay work through JNI. In particular, tiny batches may be dominated by JNI and copying overhead.

## Current scope

This benchmark only measures the AABB batch primitive. It does not establish performance for Minecraft collision, entity tracking, pathfinding, chunk processing, or any live gameplay subsystem.

## Initial CI observation

A five-sample run on Java 21 compared the two implementations on GitHub-hosted Windows Server 2025 and Linux runners. Java was faster at all tested batch sizes (1 through 32,768). At 32,768 boxes, the full native call was about 1.12x slower on Linux and 1.49x slower on Windows; the gap widened considerably for smaller batches.

The native implementation uses bounded per-thread transfer buffers to reduce repeated allocations; this narrowed some earlier differences but did not make it faster overall. These figures are a directional observation from shared CI hardware, not portable performance guarantees. They justify keeping the Rust path experimental and Java as the default. The benchmark is retained so later algorithmic changes can be evaluated against the same end-to-end contract.
