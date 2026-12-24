# NFRC-006 — NeoForge 1.21.1 transformer discovery audit

Status: discovery mechanism confirmed from the FancyModLoader 1.21.1 source branch; NFRC runtime registration still requires an integration test.

## Confirmed loading path

NeoForge 1.21.1 does not require a separate FML library mod solely to expose a ModLauncher transformation service. FancyModLoader's early discovery pipeline scans JARs in the game mods/ directory and admits a JAR to the ModLauncher SERVICE layer when its module/JAR metadata declares one of the supported service providers.

Sources:
- [TransformerDiscovererConstants.java](https://github.com/neoforged/FancyModLoader/blob/1.21.1/loader/src/main/java/net/neoforged/fml/loading/TransformerDiscovererConstants.java)
- [ModDirTransformerDiscoverer.java](https://github.com/neoforged/FancyModLoader/blob/1.21.1/loader/src/main/java/net/neoforged/fml/loading/ModDirTransformerDiscoverer.java)
- [ClasspathTransformerDiscoverer.java](https://github.com/neoforged/FancyModLoader/blob/1.21.1/loader/src/main/java/net/neoforged/fml/loading/ClasspathTransformerDiscoverer.java)

TransformerDiscovererConstants.SERVICES explicitly includes cpw.mods.modlauncher.api.ITransformationService. ModDirTransformerDiscoverer scans regular, non-empty JARs directly under mods/ and uses JarMetadata provider declarations to decide whether they belong in the SERVICE layer. Therefore a JAR in mods/ that declares an ITransformationService provider is eligible for early service discovery. The service declaration must be present in the JAR metadata in the form recognized by SecureJar/ModuleFinder (normally META-INF/services/cpw.mods.modlauncher.api.ITransformationService).

The development path is separate: ClasspathTransformerDiscoverer scans service resources on the classpath and grouped mod folders for dev launch targets. Production and development discovery are intentionally different and both need CI coverage.

ModLauncher then loads ITransformationService implementations with ServiceLoader from its SERVICE module layer. Its API contract explicitly describes service implementations as Java ServiceLoader providers:
- [ITransformationService API](https://github.com/McModLauncher/modlauncher/blob/main/src/main/java/cpw/mods/modlauncher/api/ITransformationService.java)
- [TransformationServicesHandler](https://github.com/McModLauncher/modlauncher/blob/main/src/main/java/cpw/mods/modlauncher/TransformationServicesHandler.java)

## Important distinction: Java CoreMods

FancyModLoader's FMLServiceProvider.transformers() also loads Java ICoreMod implementations through ServiceLoaderUtil.loadServices(launchContext, ICoreMod.class). It then obtains each provider's transformers and returns them to ModLauncher.

Sources:
- [FMLServiceProvider.java](https://github.com/neoforged/FancyModLoader/blob/1.21.1/loader/src/main/java/net/neoforged/fml/loading/FMLServiceProvider.java)
- [ServiceLoaderUtil.java](https://github.com/neoforged/FancyModLoader/blob/1.21.1/loader/src/main/java/net/neoforged/fml/util/ServiceLoaderUtil.java)

This is not the same mechanism as declaring a custom ITransformationService. The current source shows that the FML service itself is responsible for enumerating Java CoreMods after launch context setup. The precise packaging/discovery behavior for an NFRC ICoreMod provider must be verified against the exact 4.0.45 runtime before choosing that route.

## NFRC decision

Preferred first prototype: implement the FML SPI `net.neoforged.neoforgespi.coremod.ICoreMod` in the ordinary NFRC mod JAR and register it through `META-INF/services/net.neoforged.neoforgespi.coremod.ICoreMod`. The 1.21.1 `LaunchContext.loadServices` implementation iterates the available module layers, and `FMLServiceProvider.transformers()` calls that loader for `ICoreMod` after mod discovery. This makes the GAME-layer mod JAR a viable provider location without adding a separate custom transformation service. Keep the CoreMod implementation isolated and return only a narrowly targeted transformer.

Do not yet implement the DamageContainer patch. The following are still unverified:

1. The exact ICoreMod service metadata emitted by the current Gradle/ModDevGradle packaging and visible to the GAME-layer ServiceLoader in NeoForge 21.1.268.
2. That the NFRC mod JAR's ICoreMod provider is visible exactly once in production server and development server launches.
3. That the service is instantiated exactly once and its transformer is registered before LivingEntity is defined.
4. The exact class/method name, descriptor, and instruction sequence at the actual transformation stage for NeoForge 21.1.268.
5. Compatibility with other transformers and fail-closed behavior when the target method differs.

The prototype must log its discovery/initialization, expose a deterministic test marker, and fail closed without modifying bytecode if the expected class/method structure is absent or ambiguous. No transformation should be enabled in production until the server smoke test proves the service is loaded and regression tests cover cancellation, normal damage, invulnerability cooldown, nested damage, and exceptional exits.

## Conclusion

A normal mod JAR can provide an ICoreMod implementation: FML's launch context enumerates services across module layers, and FMLServiceProvider explicitly asks it for ICoreMod providers when assembling transformers. A separate FMLModType=LIBRARY JAR is therefore not required by the inspected loading path, although some mods may choose that packaging to isolate the coremod implementation. NFRC's exact service metadata and runtime registration have not yet been tested, so the integration is not marked complete.
