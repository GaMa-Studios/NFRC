# Bootstrap Scaffold Status

Branch: `nfrc-002-bootstrap-scaffold`

Status: source scaffold committed; build and runtime validation are pending.

## Added

- Gradle project using the official NeoForge 1.21.1 ModDevGradle approach.
- Java 21 toolchain and NeoForge 21.1.268 pin.
- Gradle 9.2.1 wrapper scripts and wrapper JAR.
- Minimal server-side mod entrypoint (`nfrc`).
- Mod metadata template expanded during resource processing.
- Rust workspace and `nfrc-native` JNI `cdylib`.
- Initial JNI ABI probe (version 1).
- Safe native-load fallback: absent library, ABI mismatch, or explicit `-Dnfrc.native.disable=true` leaves NFRC in compatibility mode.
- GitHub Actions build matrix for Ubuntu and Windows.

## Deliberate limitations

- The JNI ABI probe transfers no Minecraft objects or game state.
- Native library discovery currently uses the JVM library path via `System.loadLibrary`; packaging/extraction and platform-specific deployment are not implemented.
- No Minecraft subsystem has been moved to Rust.
- No performance claims are made.
- The current CI workflow has been committed, but no successful workflow run has yet been observed.
- No local Gradle, dedicated-server, or Rust build has been executed in this development session.

## Required next checks

1. Run `./gradlew build` (Windows: `gradlew.bat build`).
2. Run `cargo test --workspace` and `cargo build --workspace --release`.
3. Resolve any Gradle DSL, dependency, or compiler errors before extending the architecture.
4. Run the dedicated server with the native library absent and confirm compatibility-mode startup.
5. Build the native library and verify the JNI ABI probe on Windows and Linux.
6. Add the native library packaging/loading strategy only after both platform checks pass.

Do not merge this branch into `main` until the build and smoke-test gates above have passed.
