# JNI Transfer Overhead Experiment

## Change

The experimental AABB JNI entrypoint now receives the six query-box coordinates as primitive double arguments instead of copying a second six-element double array into Rust. Candidate boxes and result flags remain batch arrays. Java still validates every coordinate before entering JNI, and Rust validates the query box independently before reading candidate data.

This preserves the public Java method and numeric contract. Only the package-private native ABI changed; the native library and Java classes are built and shipped together.

## Why

The prior end-to-end CI benchmark showed JNI slower than Java at every measured batch size on both Windows and Linux. The native call copied both the packed candidate array and query array, then copied result flags back. This experiment removes one small transfer and JNI array-region operation. It is a narrow optimization, not evidence that JNI is now faster.

## Evaluation

The cross-platform CI benchmark and differential smoke tests must pass. Compare the new run with baseline commit d6628a9b29dba9b8bdd7376902c8550cdd986afd. CI timing remains informational only. Dedicated hardware benchmarking is required before gameplay integration.

## Decision rule

- Keep Java as the default regardless of a single CI timing result.
- Do not add a size-based runtime threshold from shared CI runners.
- If primitive arguments do not produce a repeatable improvement, stop optimizing this narrow AABB bridge and evaluate larger-grain native work that amortizes JNI crossing.
- Never pass live Minecraft objects or mutate world state from Rust.
