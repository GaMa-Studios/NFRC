# Dedicated Server Smoke-Test Results

Branch: `nfrc-004-server-startup-smoke`

Workflow run:
https://github.com/GaMa-Studios/NFRC/actions/runs/51565655103

Commit under test:
`92d3738dfe60181f76ede12deb1b41b571965386`

Both GitHub Actions jobs passed:
- Ubuntu latest
- Windows latest

Each job completed:
1. NeoForge 21.1.268 mod build.
2. Rust workspace tests.
3. Rust release native-library build.
4. JNI library-load and ABI-probe test.
5. Java compatibility-fallback test.
6. Dedicated-server startup to the normal ready message.
7. Graceful server shutdown through the test-only RCON channel.

The test accepts the EULA only for a disposable CI world and writes an isolated RCON password into the disposable run directory. The RCON listener is used only by the CI smoke test; it is not enabled by NFRC production defaults.

## Verified

- A dedicated NeoForge 1.21.1 server starts with the NFRC mod on both supported CI operating systems.
- The server reaches the ready state and accepts a controlled shutdown.
- Native loading and the explicit Compatibility-mode path both pass independently.

## Not yet verified

- Loading the native library from a packaged production server installation.
- A real modpack with third-party mods.
- Client connection and gameplay.
- Long-running stability, load testing, or performance gains.
- Any Rust implementation of a Minecraft server subsystem.
