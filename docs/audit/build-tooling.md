# Build Tooling Decision — NFRC-001

Status: selected for the initial prototype; must be verified by CI before being treated as a working build.

## Decision

Use the official NeoForge 1.21.1 ModDevGradle MDK as the starting point for the Java/NeoForge integration project, rather than copying the internal NeoForge source repository's own build.

Reasons:
- NFRC is an add-on/runtime integration project that must load as a NeoForge mod.
- The official 1.21.1 MDK is designed for mod development against the matching NeoForge artifact.
- The MDK provides dedicated-server and GameTest run configurations.
- It pins Java toolchain 21 and exposes the NeoForge version as a project property.

## Reference template inspected

Repository:
https://github.com/NeoForgeMDKs/MDK-1.21.1-ModDevGradle

Files inspected:
- `build.gradle`
- `settings.gradle`
- `gradle.properties`
- `gradle/wrapper/gradle-wrapper.properties`
- `src/main/java/com/example/examplemod/ExampleMod.java`

The inspected template currently declares:
- ModDevGradle plugin `net.neoforged.moddev` version `2.0.151`
- Minecraft `1.21.1`
- NeoForge `21.1.268`
- Java toolchain `21`
- Gradle wrapper distribution `9.2.1-bin`
- Server and GameTest Server run configurations

The upstream NeoForge source repository's own Gradle wrapper version is a separate build concern; it must not be copied blindly into the NFRC mod project. NFRC will use the MDK wrapper/tooling appropriate to the mod build.

## Build verification gate

Before merging the scaffold:
1. Resolve the plugin and NeoForge dependencies in CI.
2. Compile the Java sources.
3. Run the dedicated-server launch task in a controlled test environment.
4. Confirm the mod is loaded by NeoForge 21.1.268.
5. Record the exact Gradle, plugin, JDK, and NeoForge versions from the successful build log.

The MDK template's current values are references, not proof that the NFRC repository already builds.
