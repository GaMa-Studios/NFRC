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

FancyModLoader's FMLServiceProvider.transformers() also loads Java ICoreMod implementations through ServiceLoaderUtil.loadServices(launchContext, ICoreMod.class). LaunchContext.loadServices iterates the available module layers, including the GAME layer. This makes ICoreMod providers discoverable from normal production mod modules.

However, the development classpath path has a limitation: ClasspathTransformerDiscoverer scans service resources only for TransformerDiscovererConstants.SERVICES. That explicit set includes ITransformationService but does not include ICoreMod. The development classpath scan therefore does not make a plain ICoreMod service file available through the same mechanism. Our first CI probe confirmed this: the ordinary ICoreMod provider was not queried during ModDevGradle's forgeserverdev launch.

Sources:
- [FMLServiceProvider.java](https://github.com/neoforged/FancyModLoader/blob/1.21.1/loader/src/main/java/net/neoforged/fml/loading/FMLServiceProvider.java)
- [ServiceLoaderUtil.java](https://github.com/neoforged/FancyModLoader/blob/1.21.1/loader/src/main/java/net/neoforged/fml/util/ServiceLoaderUtil.java)
- [LaunchContext.java](https://github.com/neoforged/FancyModLoader/blob/1.21.1/loader/src/main/java/net/neoforged/fml/loading/LaunchContext.java)
- [ClasspathTransformerDiscoverer.java](https://github.com/neoforged/FancyModLoader/blob/1.21.1/loader/src/main/java/net/neoforged/fml/loading/ClasspathTransformerDiscoverer.java)

## NFRC decision

Use a small ModLauncher ITransformationService provider registered in the NFRC mod JAR through META-INF/services/cpw.mods.modlauncher.api.ITransformationService. This service type is explicitly in TransformerDiscovererConstants.SERVICES, so it is eligible for both production mods-directory discovery and development classpath discovery. Keep the bootstrap class isolated from Minecraft/FML game classes and use only the ModLauncher/ASM API surface available to the SERVICE layer.

A no-op service probe has now been added. It prints a unique marker from onLoad and initialize, and the server smoke test requires that marker before accepting server readiness. The service now returns a non-mutating class-level probe transformer for `net.minecraft.world.entity.LivingEntity`. The transformer logs when ModLauncher actually invokes it and returns the original ASM ClassNode unchanged. CI run [51609330694](https://github.com/GaMa-Studios/NFRC/actions/runs/51609330694) passed on Ubuntu and Windows. Both dedicated-server jobs observed service discovery, initialization, and the LivingEntity transformer invocation exactly once, then reached ready state and shut down cleanly. This proves the NFRC transformer executes against the named LivingEntity class in the 21.1.268 dev server; it does not yet prove the target `hurt` method bytecode shape.

Remaining verification:
1. Confirm the service is discovered exactly once on Linux and Windows dev-server launches.
2. Add a production-style packaged-JAR test, because the current server smoke test launches the ModDevGradle development target.
3. Confirm transformer registration happens before LivingEntity is defined.
4. Inspect the exact LivingEntity method name, descriptor, and instruction sequence at the actual transformation stage for NeoForge 21.1.268. The class-level probe confirms the class name is visible at the transform stage.
5. Test compatibility with other transformers and fail-closed behavior when the target structure differs.

Do not enable the DamageContainer transformation until discovery and target-bytecode checks are complete, and regression tests cover cancelled damage, normal damage, invulnerability cooldown, nested damage, and exceptional exits.

## Conclusion

A normal mod JAR can provide an ITransformationService when its service metadata is visible to the ModLauncher SERVICE layer. The inspected FancyModLoader source supports this in production and development discovery paths. ICoreMod is also loaded from module layers in production, but the current development classpath scanner does not explicitly discover ICoreMod service declarations. NFRC therefore uses ITransformationService for consistent dev/prod discovery. Runtime registration remains under CI verification.
