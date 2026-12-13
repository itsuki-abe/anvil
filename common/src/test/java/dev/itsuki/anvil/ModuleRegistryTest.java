package dev.itsuki.anvil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.ModuleState;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModuleRegistryTest {
    @Test
    void yieldsToEveryDeclaredConflictModBeforeMixinInjection() {
        Set<String> loaded = Set.of("lithium", "c2me", "ferritecore", "krypton", "sodium", "entityculling");
        ModuleRegistry registry = new ModuleRegistry();
        registry.evaluateEarly(loaded::contains, k -> null);

        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.OFFHEAP_CORE));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.ENTITY_SPATIAL));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.WORLDGEN_IO));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.LIGHTING_REDSTONE));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.CLIENT_CULLING));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.NETWORK_CODEC));
        assertEquals(ModuleState.UNINITIALIZED, registry.state(AnvilModuleId.ASSET_STARTUP));

        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.EntityMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.spatial.EntityCollisionMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.worldgen.PerlinNoiseMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.lightredstone.BlockLightEngineMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.network.CompressionEncoderMixin"));
        assertTrue(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.asset.StrictJsonParserMixin"));

        registry.activateRuntime(true, "loaded");
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.ENTITY_SPATIAL));
        assertFalse(registry.isEntitySpatialNativeActive());
        assertFalse(registry.isModuleNativeActive(AnvilModuleId.WORLDGEN_IO));
        assertTrue(registry.isModuleNativeActive(AnvilModuleId.ASSET_STARTUP));
    }

    @Test
    void entitycullingAloneYieldsClientCullingWithoutDisablingHeadlessNativeModules() {
        ModuleRegistry registry = new ModuleRegistry();
        registry.evaluateEarly(Set.of("entityculling")::contains, k -> null);
        registry.activateRuntime(true, "loaded");

        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.CLIENT_CULLING));
        assertTrue(registry.descriptor(AnvilModuleId.CLIENT_CULLING).detail().contains("entityculling"));

        for (AnvilModuleId id : List.of(
            AnvilModuleId.OFFHEAP_CORE,
            AnvilModuleId.ENTITY_SPATIAL,
            AnvilModuleId.WORLDGEN_IO,
            AnvilModuleId.LIGHTING_REDSTONE,
            AnvilModuleId.ASSET_STARTUP,
            AnvilModuleId.NETWORK_CODEC
        )) {
            assertEquals(ModuleState.ACTIVE_NATIVE, registry.state(id));
            assertTrue(registry.isModuleNativeActive(id));
            assertTrue(registry.isModuleDispatchNativeActive(id));
        }
    }

    @Test
    void clientCullingStaysFallbackWithGpuRequiredDetailAndGenericDispatchOverridesAreIndependent() {
        ModuleRegistry registry = new ModuleRegistry();
        registry.evaluateEarly(id -> false, k -> null);
        registry.activateRuntime(true, "loaded");

        assertEquals(ModuleState.FALLBACK_JAVA, registry.state(AnvilModuleId.CLIENT_CULLING));
        assertEquals("gpu client required", registry.descriptor(AnvilModuleId.CLIENT_CULLING).detail());
        assertFalse(registry.isModuleNativeActive(AnvilModuleId.CLIENT_CULLING));
        assertFalse(registry.isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING));

        assertEquals(AnvilModuleId.WORLDGEN_IO, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.worldgen.PerlinNoiseMixin"));
        assertEquals(AnvilModuleId.LIGHTING_REDSTONE, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.lightredstone.LightEngineMixin"));
        assertEquals(AnvilModuleId.ASSET_STARTUP, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.asset.StrictJsonParserMixin"));
        assertEquals(AnvilModuleId.NETWORK_CODEC, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.network.CompressionEncoderMixin"));
        assertEquals(AnvilModuleId.ENTITY_SPATIAL, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.spatial.EntityCollisionMixin"));
        assertEquals(AnvilModuleId.ENTITY_SPATIAL, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.EntityMixin"));
        assertNull(ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.AnvilMixinPlugin"));

        registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, true);
        assertTrue(registry.isModuleNativeActive(AnvilModuleId.WORLDGEN_IO));
        assertFalse(registry.isModuleDispatchNativeActive(AnvilModuleId.WORLDGEN_IO));
        assertEquals(ModuleState.FALLBACK_JAVA, registry.state(AnvilModuleId.WORLDGEN_IO));
        assertTrue(registry.isModuleDispatchNativeActive(AnvilModuleId.NETWORK_CODEC));
        assertTrue(registry.isEntitySpatialQueryNativeActive());

        registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, false);
        assertTrue(registry.isModuleDispatchNativeActive(AnvilModuleId.WORLDGEN_IO));
        assertEquals(ModuleState.ACTIVE_NATIVE, registry.state(AnvilModuleId.WORLDGEN_IO));

        registry.setForceFallbackOverride(true);
        for (AnvilModuleId id : AnvilModuleId.values()) {
            assertFalse(registry.isModuleNativeActive(id));
            assertFalse(registry.isModuleDispatchNativeActive(id));
        }
        registry.setForceFallbackOverride(false);
        assertTrue(registry.isModuleDispatchNativeActive(AnvilModuleId.WORLDGEN_IO));
    }

    @Test
    void unifiedJvmFlagsDisableGlobalOrPerModuleMixinsAndSupportJavaFallback() {
        ModuleRegistry globalDisabled = new ModuleRegistry();
        globalDisabled.evaluateEarly(id -> false, Map.of("anvil.disable", "true")::get);
        for (AnvilModuleId id : AnvilModuleId.values()) {
            assertEquals(ModuleState.DISABLED_CONFIG, globalDisabled.state(id));
        }
        assertFalse(globalDisabled.shouldApplyMixin("dev.itsuki.anvil.mixin.EntitySectionStorageMixin"));
        assertFalse(globalDisabled.shouldApplyMixin("dev.itsuki.anvil.mixin.worldgen.PerlinNoiseMixin"));

        ModuleRegistry singleDisabled = new ModuleRegistry();
        singleDisabled.evaluateEarly(id -> false, Map.of("anvil.module.worldgen_io", "false")::get);
        assertEquals(ModuleState.DISABLED_CONFIG, singleDisabled.state(AnvilModuleId.WORLDGEN_IO));
        assertEquals(ModuleState.UNINITIALIZED, singleDisabled.state(AnvilModuleId.OFFHEAP_CORE));
        assertFalse(singleDisabled.shouldApplyMixin("dev.itsuki.anvil.mixin.worldgen.PerlinNoiseMixin"));
        assertTrue(singleDisabled.shouldApplyMixin("dev.itsuki.anvil.mixin.network.CompressionEncoderMixin"));
        singleDisabled.activateRuntime(true, "loaded");
        assertEquals(ModuleState.ACTIVE_NATIVE, singleDisabled.state(AnvilModuleId.OFFHEAP_CORE));
        assertFalse(singleDisabled.isModuleNativeActive(AnvilModuleId.WORLDGEN_IO));
        assertTrue(singleDisabled.isModuleNativeActive(AnvilModuleId.NETWORK_CODEC));

        ModuleRegistry fallback = new ModuleRegistry();
        fallback.evaluateEarly(id -> false, k -> null);
        assertTrue(fallback.shouldApplyMixin("dev.itsuki.anvil.mixin.EntitySectionStorageMixin"));
        fallback.activateRuntime(false, "forced by anvil.forceJavaFallback");
        assertEquals(ModuleState.FALLBACK_JAVA, fallback.state(AnvilModuleId.OFFHEAP_CORE));
        assertEquals(ModuleState.FALLBACK_JAVA, fallback.state(AnvilModuleId.ENTITY_SPATIAL));
        assertFalse(fallback.isEntitySpatialNativeActive());
    }

    @Test
    void mixinPluginDiscoversManifestAndCandidateMixinsWhileRespectingModuleGating(@TempDir Path tempDir) throws Exception {
        Path mixinBase = tempDir.resolve("dev/itsuki/anvil/mixin");
        Files.createDirectories(mixinBase.resolve("worldgen"));
        Files.createDirectories(mixinBase.resolve("network"));
        Files.createDirectories(mixinBase.resolve("asset"));
        Files.createDirectories(tempDir.resolve("META-INF/anvil-mixins"));

        Files.write(mixinBase.resolve("worldgen/CustomNoiseHelperMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("worldgen/PerlinNoiseMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("network/CompressionEncoderMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("asset/CustomAssetMixin.class"), new byte[]{0});

        Files.writeString(
            tempDir.resolve("META-INF/anvil-mixins/worldgen.txt"),
            "\nworldgen.CustomNoiseHelperMixin\n\nworldgen.PerlinNoiseMixin\n",
            StandardCharsets.UTF_8
        );
        Files.writeString(
            tempDir.resolve("META-INF/anvil-mixins/asset.txt"),
            "CustomAssetMixin\n",
            StandardCharsets.UTF_8
        );

        try (URLClassLoader loader = new URLClassLoader(new URL[]{tempDir.toUri().toURL()}, null)) {
            ModuleRegistry allEnabled = new ModuleRegistry();
            allEnabled.evaluateEarly(id -> false, k -> null);
            List<String> discovered = allEnabled.discoverDynamicMixins(loader, null);
            assertEquals(
                List.of(
                    "worldgen.CustomNoiseHelperMixin",
                    "worldgen.PerlinNoiseMixin",
                    "asset.CustomAssetMixin",
                    "network.CompressionEncoderMixin"
                ),
                discovered
            );

            ModuleRegistry worldgenYielded = new ModuleRegistry();
            worldgenYielded.evaluateEarly(Set.of("c2me")::contains, k -> null);
            List<String> filtered = worldgenYielded.discoverDynamicMixins(loader, null);
            assertEquals(
                List.of(
                    "asset.CustomAssetMixin",
                    "network.CompressionEncoderMixin"
                ),
                filtered
            );
        }
    }
}
