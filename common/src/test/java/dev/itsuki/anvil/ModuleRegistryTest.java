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
        Set<String> loaded = Set.of(
            "lithium",
            "c2me",
            "ferritecore",
            "krypton",
            "sodium",
            "entityculling",
            "immediatelyfast",
            "iris"
        );
        ModuleRegistry registry = new ModuleRegistry();
        registry.evaluateEarly(loaded::contains, k -> null);

        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.OFFHEAP_CORE));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.ENTITY_SPATIAL));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.WORLDGEN_IO));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.LIGHTING_REDSTONE));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.NETWORK_CODEC));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.CHUNK_RENDER));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.CLIENT_CULLING));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.BATCH_IMMEDIATE));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.SHADER_PIPELINE));
        assertEquals(ModuleState.UNINITIALIZED, registry.state(AnvilModuleId.ASSET_STARTUP));

        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.EntityMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.spatial.EntityCollisionMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.worldgen.PerlinNoiseMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.lightredstone.LightEngineMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.network.CompressionEncoderMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.chunkrender.VisGraphMixin", true));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.LevelExtractorMixin", true));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.batch.BufferBuilderMixin", true));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.shader.ShaderManagerMixin", true));
        assertTrue(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.asset.StrictJsonParserMixin"));

        registry.activateRuntime(true, "loaded", true);
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.ENTITY_SPATIAL));
        assertFalse(registry.isEntitySpatialNativeActive());
        assertFalse(registry.isModuleNativeActive(AnvilModuleId.WORLDGEN_IO));
        assertTrue(registry.isModuleNativeActive(AnvilModuleId.ASSET_STARTUP));
    }

    @Test
    void sodiumCoexistenceYieldsOnlyChunkRenderLeavingOtherNineModulesActiveOnClient() {
        assertEquals(10, AnvilModuleId.values().length);

        ModuleRegistry registry = new ModuleRegistry();
        registry.evaluateEarly(Set.of("sodium")::contains, k -> null);
        registry.activateRuntime(true, "loaded", true);

        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.CHUNK_RENDER));
        assertEquals("yielded to sodium", registry.descriptor(AnvilModuleId.CHUNK_RENDER).detail());
        assertFalse(registry.isModuleNativeActive(AnvilModuleId.CHUNK_RENDER));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.chunkrender.VisGraphMixin", true));

        for (AnvilModuleId id : AnvilModuleId.values()) {
            if (id == AnvilModuleId.CHUNK_RENDER) {
                continue;
            }
            assertEquals(ModuleState.ACTIVE_NATIVE, registry.state(id), () -> "Expected ACTIVE_NATIVE for " + id);
            assertTrue(registry.isModuleNativeActive(id));
            assertTrue(registry.isModuleDispatchNativeActive(id));
        }

        assertTrue(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.LevelExtractorMixin", true));
        assertTrue(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.batch.BufferBuilderMixin", true));
        assertTrue(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.shader.ShaderManagerMixin", true));
    }

    @Test
    void secondaryClientConflictModsIsolateIndividualSlices() {
        ModuleRegistry embeddiumOnly = new ModuleRegistry();
        embeddiumOnly.evaluateEarly(Set.of("embeddium")::contains, k -> null);
        embeddiumOnly.activateRuntime(true, "loaded", true);
        assertEquals(ModuleState.YIELDED_CONFLICT, embeddiumOnly.state(AnvilModuleId.CHUNK_RENDER));
        assertEquals(ModuleState.ACTIVE_NATIVE, embeddiumOnly.state(AnvilModuleId.CLIENT_CULLING));

        ModuleRegistry morecullingOnly = new ModuleRegistry();
        morecullingOnly.evaluateEarly(Set.of("moreculling")::contains, k -> null);
        morecullingOnly.activateRuntime(true, "loaded", true);
        assertEquals(ModuleState.YIELDED_CONFLICT, morecullingOnly.state(AnvilModuleId.CLIENT_CULLING));
        assertEquals(ModuleState.ACTIVE_NATIVE, morecullingOnly.state(AnvilModuleId.CHUNK_RENDER));

        ModuleRegistry oculusAndOptifine = new ModuleRegistry();
        oculusAndOptifine.evaluateEarly(Set.of("oculus")::contains, k -> null);
        oculusAndOptifine.activateRuntime(true, "loaded", true);
        assertEquals(ModuleState.YIELDED_CONFLICT, oculusAndOptifine.state(AnvilModuleId.SHADER_PIPELINE));
        assertEquals(ModuleState.ACTIVE_NATIVE, oculusAndOptifine.state(AnvilModuleId.BATCH_IMMEDIATE));
    }

    @Test
    void dedicatedServerKeepsAllFourClientModulesInFallbackWhileClientActivatesAllTen() {
        ModuleRegistry serverRegistry = new ModuleRegistry();
        serverRegistry.evaluateEarly(id -> false, k -> null);
        serverRegistry.activateRuntime(true, "loaded", false);

        for (AnvilModuleId id : AnvilModuleId.values()) {
            if (id.clientOnly()) {
                assertEquals(ModuleState.FALLBACK_JAVA, serverRegistry.state(id));
                assertEquals("gpu client required", serverRegistry.descriptor(id).detail());
                assertFalse(serverRegistry.isModuleNativeActive(id));
                assertFalse(serverRegistry.isModuleDispatchNativeActive(id));
            } else {
                assertEquals(ModuleState.ACTIVE_NATIVE, serverRegistry.state(id));
                assertTrue(serverRegistry.isModuleNativeActive(id));
                assertTrue(serverRegistry.isModuleDispatchNativeActive(id));
            }
        }

        assertFalse(serverRegistry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.chunkrender.VisGraphMixin", false));
        assertFalse(serverRegistry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.LevelExtractorMixin", false));
        assertFalse(serverRegistry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.batch.BufferBuilderMixin", false));
        assertFalse(serverRegistry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.shader.ShaderManagerMixin", false));

        assertEquals(AnvilModuleId.WORLDGEN_IO, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.worldgen.PerlinNoiseMixin"));
        assertEquals(AnvilModuleId.LIGHTING_REDSTONE, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.lightredstone.LightEngineMixin"));
        assertEquals(AnvilModuleId.ASSET_STARTUP, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.asset.StrictJsonParserMixin"));
        assertEquals(AnvilModuleId.NETWORK_CODEC, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.network.CompressionEncoderMixin"));
        assertEquals(AnvilModuleId.ENTITY_SPATIAL, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.spatial.EntityCollisionMixin"));
        assertEquals(AnvilModuleId.ENTITY_SPATIAL, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.EntityMixin"));
        assertEquals(AnvilModuleId.CHUNK_RENDER, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.client.chunkrender.VisGraphMixin"));
        assertEquals(AnvilModuleId.CLIENT_CULLING, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.client.culling.LevelExtractorMixin"));
        assertEquals(AnvilModuleId.CLIENT_CULLING, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.culling.LegacyCullMixin"));
        assertEquals(AnvilModuleId.BATCH_IMMEDIATE, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.client.batch.BufferBuilderMixin"));
        assertEquals(AnvilModuleId.SHADER_PIPELINE, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.client.shader.ShaderManagerMixin"));
        assertNull(ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.AnvilMixinPlugin"));

        ModuleRegistry clientRegistry = new ModuleRegistry();
        clientRegistry.evaluateEarly(id -> false, k -> null);
        clientRegistry.activateRuntime(true, "loaded", true);
        for (AnvilModuleId id : AnvilModuleId.values()) {
            assertEquals(ModuleState.ACTIVE_NATIVE, clientRegistry.state(id));
            assertTrue(clientRegistry.isModuleNativeActive(id));
            assertTrue(clientRegistry.isModuleDispatchNativeActive(id));
        }

        clientRegistry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, true);
        assertTrue(clientRegistry.isModuleNativeActive(AnvilModuleId.CHUNK_RENDER));
        assertFalse(clientRegistry.isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER));
        assertEquals(ModuleState.FALLBACK_JAVA, clientRegistry.state(AnvilModuleId.CHUNK_RENDER));
        assertTrue(clientRegistry.isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING));

        clientRegistry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, false);
        assertTrue(clientRegistry.isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER));
        assertEquals(ModuleState.ACTIVE_NATIVE, clientRegistry.state(AnvilModuleId.CHUNK_RENDER));

        clientRegistry.setForceFallbackOverride(true);
        for (AnvilModuleId id : AnvilModuleId.values()) {
            assertFalse(clientRegistry.isModuleNativeActive(id));
            assertFalse(clientRegistry.isModuleDispatchNativeActive(id));
        }
        clientRegistry.setForceFallbackOverride(false);
        assertTrue(clientRegistry.isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE));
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
        assertFalse(globalDisabled.shouldApplyMixin("dev.itsuki.anvil.mixin.client.batch.BufferBuilderMixin", true));

        ModuleRegistry singleDisabled = new ModuleRegistry();
        singleDisabled.evaluateEarly(id -> false, Map.of("anvil.module.chunk_render", "false")::get);
        assertEquals(ModuleState.DISABLED_CONFIG, singleDisabled.state(AnvilModuleId.CHUNK_RENDER));
        assertEquals(ModuleState.UNINITIALIZED, singleDisabled.state(AnvilModuleId.CLIENT_CULLING));
        assertFalse(singleDisabled.shouldApplyMixin("dev.itsuki.anvil.mixin.client.chunkrender.VisGraphMixin", true));
        assertTrue(singleDisabled.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.LevelExtractorMixin", true));
        singleDisabled.activateRuntime(true, "loaded", true);
        assertEquals(ModuleState.ACTIVE_NATIVE, singleDisabled.state(AnvilModuleId.CLIENT_CULLING));
        assertFalse(singleDisabled.isModuleNativeActive(AnvilModuleId.CHUNK_RENDER));
        assertTrue(singleDisabled.isModuleNativeActive(AnvilModuleId.SHADER_PIPELINE));

        ModuleRegistry fallback = new ModuleRegistry();
        fallback.evaluateEarly(id -> false, k -> null);
        assertTrue(fallback.shouldApplyMixin("dev.itsuki.anvil.mixin.EntitySectionStorageMixin"));
        fallback.activateRuntime(false, "forced by anvil.forceJavaFallback", true);
        for (AnvilModuleId id : AnvilModuleId.values()) {
            assertEquals(ModuleState.FALLBACK_JAVA, fallback.state(id));
        }
        assertFalse(fallback.isEntitySpatialNativeActive());
    }

    @Test
    void mixinPluginDiscoversCommonAndClientManifestsOnlyOnMatchingSide(@TempDir Path tempDir) throws Exception {
        Path mixinBase = tempDir.resolve("dev/itsuki/anvil/mixin");
        Files.createDirectories(mixinBase.resolve("worldgen"));
        Files.createDirectories(mixinBase.resolve("network"));
        Files.createDirectories(mixinBase.resolve("asset"));
        Files.createDirectories(mixinBase.resolve("client/chunkrender"));
        Files.createDirectories(mixinBase.resolve("client/culling"));
        Files.createDirectories(mixinBase.resolve("client/batch"));
        Files.createDirectories(mixinBase.resolve("client/shader"));
        Files.createDirectories(tempDir.resolve("META-INF/anvil-mixins"));
        Files.createDirectories(tempDir.resolve("META-INF/anvil-client-mixins"));

        Files.write(mixinBase.resolve("worldgen/CustomNoiseHelperMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("worldgen/PerlinNoiseMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("network/CompressionEncoderMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("asset/CustomAssetMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("client/chunkrender/VisGraphMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("client/culling/LevelExtractorMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("client/batch/BufferBuilderMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("client/shader/ShaderManagerMixin.class"), new byte[]{0});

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
        Files.writeString(
            tempDir.resolve("META-INF/anvil-client-mixins/chunkrender.txt"),
            "client.chunkrender.VisGraphMixin\n",
            StandardCharsets.UTF_8
        );
        Files.writeString(
            tempDir.resolve("META-INF/anvil-client-mixins/culling.txt"),
            "LevelExtractorMixin\n",
            StandardCharsets.UTF_8
        );
        Files.writeString(
            tempDir.resolve("META-INF/anvil-client-mixins/batch.txt"),
            "batch.BufferBuilderMixin\n",
            StandardCharsets.UTF_8
        );
        Files.writeString(
            tempDir.resolve("META-INF/anvil-client-mixins/shader.txt"),
            "dev.itsuki.anvil.mixin.client.shader.ShaderManagerMixin\n",
            StandardCharsets.UTF_8
        );

        try (URLClassLoader loader = new URLClassLoader(new URL[]{tempDir.toUri().toURL()}, null)) {
            ModuleRegistry serverSide = new ModuleRegistry();
            serverSide.evaluateEarly(id -> false, k -> null);
            List<String> serverDiscovered = serverSide.discoverDynamicMixins(loader, null, false);
            assertEquals(
                List.of(
                    "worldgen.CustomNoiseHelperMixin",
                    "worldgen.PerlinNoiseMixin",
                    "asset.CustomAssetMixin",
                    "network.CompressionEncoderMixin"
                ),
                serverDiscovered
            );

            ModuleRegistry clientAllEnabled = new ModuleRegistry();
            clientAllEnabled.evaluateEarly(id -> false, k -> null);
            List<String> clientDiscovered = clientAllEnabled.discoverDynamicMixins(loader, null, true);
            assertEquals(
                List.of(
                    "worldgen.CustomNoiseHelperMixin",
                    "worldgen.PerlinNoiseMixin",
                    "asset.CustomAssetMixin",
                    "network.CompressionEncoderMixin",
                    "client.chunkrender.VisGraphMixin",
                    "client.culling.LevelExtractorMixin",
                    "client.batch.BufferBuilderMixin",
                    "client.shader.ShaderManagerMixin"
                ),
                clientDiscovered
            );

            ModuleRegistry sodiumAndC2meYielded = new ModuleRegistry();
            sodiumAndC2meYielded.evaluateEarly(Set.of("c2me", "sodium")::contains, k -> null);
            List<String> filteredClient = sodiumAndC2meYielded.discoverDynamicMixins(loader, null, true);
            assertEquals(
                List.of(
                    "asset.CustomAssetMixin",
                    "network.CompressionEncoderMixin",
                    "client.culling.LevelExtractorMixin",
                    "client.batch.BufferBuilderMixin",
                    "client.shader.ShaderManagerMixin"
                ),
                filteredClient
            );
        }
    }
}
