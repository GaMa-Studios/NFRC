# NFRC-001 — Baseline Audit

Status: initial source/version baseline recorded; full source audit and runtime verification remain open.

## Target platform

| Item | Recorded baseline |
|---|---|
| Minecraft | 1.21.1 |
| NeoForge | 21.1.268 |
| Java | 21 |
| NeoForge branch | `1.21.1` |
| NeoForge source HEAD | `2ffbdab6d4ef41bce895fbeb14cca0795af239f0` |
| Source HEAD date | 2026-11-26 |
| NeoForm | `20240808.144430` |
| Gradle wrapper | 9.8.1 |
| Deployment target | Dedicated server |
| OS targets | Windows and Linux |

NeoForge release metadata endpoint:
`https://maven.neoforged.net/api/maven/latest/version/releases/net/neoforged/neoforge?filter=21.1.`

Recorded response:
`{"isSnapshot":false,"version":"21.1.268"}`

Changelog:
`https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.268/neoforge-21.1.268-changelog.txt`

Source commit:
`https://github.com/neoforged/NeoForge/commit/2ffbdab6d4ef41bce895fbeb14cca0795af239f0`

The source HEAD was matched to the 21.1.268 changelog by the presence of the corresponding fix entry (#3770). Revalidate the Maven release and source commit immediately before pinning build dependencies.

## Upstream layout observed

The NeoForge source tree includes:
- `src/main/java`
- `patches`
- `projects/base`
- `projects/neoforge`
- `coremods`
- `testframework`
- `tests`

The NeoForge project build defines client, server, game-test-server, and data runs. NFRC's first build should use the NeoDev/NeoForm toolchain appropriate to this baseline rather than inventing a parallel Minecraft remapping pipeline.

## Initial subsystem map

| Area | Representative vanilla/NeoForge integration points | Initial assessment |
|---|---|---|
| Main server tick | `MinecraftServer` | Keep Java-owned; do not port wholesale |
| Worlds/dimensions | `ServerLevel`, `Level` | Mixed; audit before selecting work |
| Entities | `Entity`, `LivingEntity` | Potentially high, but integration-heavy |
| AI | `Mob`, goal/navigation APIs | Potentially high; preserve goal/event semantics |
| Pathfinding | `PathNavigation` and path evaluators | Strong candidate for isolated calculations |
| Collision | entity/level collision and shape APIs | Strong candidate only after shape/hook audit |
| Chunks | `ServerChunkCache`, `ChunkMap` | Potentially high; high concurrency/lifecycle risk |
| World generation | worldgen pipeline | Mixed; deterministic random and mod hooks matter |
| Natural spawning | `NaturalSpawner` | Mixed; event and mod integration matter |
| Storage | chunk/world storage paths | Mixed; durability and ordering are critical |
| Networking | connections and packet handlers | Mixed; protocol and thread semantics must remain |
| Event dispatch | NeoForge event bus | Poor initial Rust target; keep Java |

This is a prioritization hypothesis, not measured performance data. No speedup claims are made.

## Audit acceptance criteria

NFRC-001 is not complete until:
- The exact NeoForge dependency and mappings/toolchain are pinned in the build.
- A minimal Java/NeoForge dedicated-server project builds on Java 21.
- A minimal Rust native library builds for Windows and Linux.
- JNI loading and a small deterministic round-trip test pass on both platforms.
- A no-native/Compatibility mode starts successfully.
- A baseline server test and profiler capture are reproducible.
- The known upstream issue recorded in `known-issues.md` is either fixed, proven inapplicable, or explicitly tracked as unresolved.

## Verification status

The version metadata and source references above were inspected during the initial research. The NFRC repository has not yet been built or run. No CI, integration test, benchmark, or platform binary has been produced at this stage.
