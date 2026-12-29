# JNI Smoke-Test Results

Branch: `nfrc-003-jni-smoke-tests`

## Verified by GitHub Actions

Workflow run:
https://github.com/GaMa-Studios/NFRC/actions/runs/51564126409

Commit:
`7ec067a9d7f7ed3564384f25326eabcdf01e7f82`

Both jobs completed successfully:

- Ubuntu latest
- Windows latest

Each job passed:
1. NeoForge mod build on Java 21.
2. Rust workspace tests.
3. Release build of the Rust native library.
4. A fresh-JVM JNI smoke test that loads the platform-native library and calls `NativeBridge.nativeAbiVersion()` through `NativeBridge.initialize()`.
5. A fresh-JVM compatibility test with `-Dnfrc.native.disable=true`, asserting native execution remains unavailable.

The test runs in a fresh JVM so the native library path is established before the JVM starts. This validates the JNI symbol name, calling convention, native library naming, and ABI probe on both operating systems.

## Scope and limits

This validates only the minimal JNI ABI probe. It does not yet validate:
- Native library extraction/packaging inside a distributable server installation.
- Loading from paths containing unusual characters or restrictive permissions.
- Native calls under server shutdown/reload conditions.
- Any transfer of Minecraft objects or game state.
- Actual dedicated-server startup with NFRC loaded.

No Minecraft server subsystem has been moved to Rust.
