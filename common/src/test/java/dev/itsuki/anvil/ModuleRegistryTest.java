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
            "scalablelux",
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
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.LevelMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.spatial.EntityCollisionMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.worldgen.PerlinNoiseMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.lightredstone.LightEngineMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.network.CompressionEncoderMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.chunkrender.VisGraphMixin", true));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.LevelExtractorMixin", true));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.CompiledSectionMeshMixin", true));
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
    void lithiumYieldsOnlyEntitySpatialKeepingLightingRedstoneAndLevelMixinActive() {
        assertEquals(
            List.of("scalablelux", "starlight", "alternate-current", "alternate_current"),
            AnvilModuleId.LIGHTING_REDSTONE.conflictingModIds()
        );

        ModuleRegistry withLithium = new ModuleRegistry();
        withLithium.evaluateEarly(Set.of("lithium")::contains, k -> null);
        assertEquals(ModuleState.YIELDED_CONFLICT, withLithium.state(AnvilModuleId.ENTITY_SPATIAL));
        assertEquals(ModuleState.UNINITIALIZED, withLithium.state(AnvilModuleId.LIGHTING_REDSTONE));
        assertFalse(withLithium.shouldApplyMixin("dev.itsuki.anvil.mixin.EntityMixin"));
        assertTrue(withLithium.shouldApplyMixin("dev.itsuki.anvil.mixin.LevelMixin"));
        assertTrue(withLithium.shouldApplyMixin("dev.itsuki.anvil.mixin.lightredstone.LightEngineMixin"));

        withLithium.activateRuntime(true, "loaded", false);
        assertEquals(ModuleState.ACTIVE_NATIVE, withLithium.state(AnvilModuleId.LIGHTING_REDSTONE));

        for (String lightConflict : List.of("scalablelux", "starlight", "alternate-current", "alternate_current")) {
            ModuleRegistry reg = new ModuleRegistry();
            reg.evaluateEarly(Set.of(lightConflict)::contains, k -> null);
            assertEquals(ModuleState.YIELDED_CONFLICT, reg.state(AnvilModuleId.LIGHTING_REDSTONE));
            assertEquals(ModuleState.UNINITIALIZED, reg.state(AnvilModuleId.ENTITY_SPATIAL));
            assertTrue(reg.shouldApplyMixin("dev.itsuki.anvil.mixin.LevelMixin"));
        }

        ModuleRegistry entityDisabledOnly = new ModuleRegistry();
        entityDisabledOnly.evaluateEarly(id -> false, Map.of("anvil.module.entity_spatial", "false")::get);
        assertTrue(entityDisabledOnly.shouldApplyMixin("dev.itsuki.anvil.mixin.LevelMixin"));

        ModuleRegistry bothDisabled = new ModuleRegistry();
        bothDisabled.evaluateEarly(
            id -> false,
            Map.of("anvil.module.entity_spatial", "false", "anvil.module.lighting_redstone", "false")::get
        );
        assertFalse(bothDisabled.shouldApplyMixin("dev.itsuki.anvil.mixin.LevelMixin"));
    }

    @Test
    void compiledSectionMeshMixinAppliesWheneverChunkRenderOrClientCullingIsActive() {
        ModuleRegistry cullingYielded = new ModuleRegistry();
        cullingYielded.evaluateEarly(Set.of("moreculling")::contains, k -> null);
        assertEquals(ModuleState.YIELDED_CONFLICT, cullingYielded.state(AnvilModuleId.CLIENT_CULLING));
        assertEquals(ModuleState.UNINITIALIZED, cullingYielded.state(AnvilModuleId.CHUNK_RENDER));
        assertFalse(cullingYielded.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.VisibilitySetDataAccessor", true));
        assertTrue(cullingYielded.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.CompiledSectionMeshMixin", true));
        assertFalse(cullingYielded.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.CompiledSectionMeshMixin", false));

        ModuleRegistry cullingPropDisabled = new ModuleRegistry();
        cullingPropDisabled.evaluateEarly(id -> false, Map.of("anvil.module.client_culling", "false")::get);
        assertTrue(cullingPropDisabled.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.CompiledSectionMeshMixin", true));

        ModuleRegistry chunkYielded = new ModuleRegistry();
        chunkYielded.evaluateEarly(Set.of("sodium")::contains, k -> null);
        assertTrue(chunkYielded.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.CompiledSectionMeshMixin", true));

        ModuleRegistry bothYielded = new ModuleRegistry();
        bothYielded.evaluateEarly(Set.of("sodium", "entityculling")::contains, k -> null);
        assertFalse(bothYielded.shouldApplyMixin("dev.itsuki.anvil.mixin.client.culling.CompiledSectionMeshMixin", true));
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
        Files.write(mixinBase.resolve("client/culling/CompiledSectionMeshMixin.class"), new byte[]{0});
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
            "LevelExtractorMixin\nCompiledSectionMeshMixin\n",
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
                    "client.culling.CompiledSectionMeshMixin",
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
                    "client.culling.CompiledSectionMeshMixin",
                    "client.batch.BufferBuilderMixin",
                    "client.shader.ShaderManagerMixin"
                ),
                filteredClient
            );

            ModuleRegistry morecullingYielded = new ModuleRegistry();
            morecullingYielded.evaluateEarly(Set.of("moreculling")::contains, k -> null);
            List<String> morecullingClient = morecullingYielded.discoverDynamicMixins(loader, null, true);
            assertTrue(morecullingClient.contains("client.culling.CompiledSectionMeshMixin"));
            assertFalse(morecullingClient.contains("client.culling.LevelExtractorMixin"));
        }
    }

    @Test
    void phase6DisjointManifestSlotsRespectSideAndModuleGating(@TempDir Path tempDir) throws Exception {
        Path mixinBase = tempDir.resolve("dev/itsuki/anvil/mixin");
        Files.createDirectories(mixinBase.resolve("server_tick"));
        Files.createDirectories(mixinBase.resolve("worldgen_pipeline"));
        Files.createDirectories(mixinBase.resolve("client/gui_config"));
        Files.createDirectories(mixinBase.resolve("client/render_ebe"));
        Files.createDirectories(mixinBase.resolve("client/model_memory"));
        Files.createDirectories(tempDir.resolve("META-INF/anvil-mixins"));
        Files.createDirectories(tempDir.resolve("META-INF/anvil-client-mixins"));

        Files.write(mixinBase.resolve("server_tick/HopperOptMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("worldgen_pipeline/AquiferOptMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("client/gui_config/AnvilOptionsScreenMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("client/render_ebe/ChestEbeMixin.class"), new byte[]{0});
        Files.write(mixinBase.resolve("client/model_memory/BakedModelCacheMixin.class"), new byte[]{0});

        Files.writeString(tempDir.resolve("META-INF/anvil-mixins/server_tick.txt"), "HopperOptMixin\n", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("META-INF/anvil-mixins/worldgen_pipeline.txt"), "AquiferOptMixin\n", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("META-INF/anvil-client-mixins/gui_config.txt"), "AnvilOptionsScreenMixin\n", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("META-INF/anvil-client-mixins/render_ebe.txt"), "ChestEbeMixin\n", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("META-INF/anvil-client-mixins/model_memory.txt"), "BakedModelCacheMixin\n", StandardCharsets.UTF_8);

        try (URLClassLoader loader = new URLClassLoader(new URL[]{tempDir.toUri().toURL()}, null)) {
            ModuleRegistry server = new ModuleRegistry();
            server.evaluateEarly(id -> false, k -> null);
            List<String> serverList = server.discoverDynamicMixins(loader, null, false);
            assertEquals(List.of("worldgen_pipeline.AquiferOptMixin", "server_tick.HopperOptMixin"), serverList);

            ModuleRegistry clientAll = new ModuleRegistry();
            clientAll.evaluateEarly(id -> false, k -> null);
            List<String> clientList = clientAll.discoverDynamicMixins(loader, null, true);
            assertEquals(
                List.of(
                    "worldgen_pipeline.AquiferOptMixin",
                    "server_tick.HopperOptMixin",
                    "client.render_ebe.ChestEbeMixin",
                    "client.model_memory.BakedModelCacheMixin",
                    "client.gui_config.AnvilOptionsScreenMixin"
                ),
                clientList
            );

            ModuleRegistry sodiumLoaded = new ModuleRegistry();
            sodiumLoaded.evaluateEarly(Set.of("sodium")::contains, k -> null);
            List<String> sodiumClient = sodiumLoaded.discoverDynamicMixins(loader, null, true);
            assertTrue(sodiumClient.contains("client.gui_config.AnvilOptionsScreenMixin"));
            assertTrue(sodiumClient.contains("client.render_ebe.ChestEbeMixin"));

            ModuleRegistry cullingOnlyYielded = new ModuleRegistry();
            cullingOnlyYielded.evaluateEarly(Set.of("entityculling")::contains, k -> null);
            assertTrue(cullingOnlyYielded.discoverDynamicMixins(loader, null, true).contains("client.render_ebe.ChestEbeMixin"));

            ModuleRegistry bothRenderYielded = new ModuleRegistry();
            bothRenderYielded.evaluateEarly(Set.of("sodium", "entityculling")::contains, k -> null);
            assertFalse(bothRenderYielded.discoverDynamicMixins(loader, null, true).contains("client.render_ebe.ChestEbeMixin"));
            assertTrue(bothRenderYielded.discoverDynamicMixins(loader, null, true).contains("client.gui_config.AnvilOptionsScreenMixin"));

            ModuleRegistry offheapYielded = new ModuleRegistry();
            offheapYielded.evaluateEarly(Set.of("ferritecore")::contains, k -> null);
            assertFalse(offheapYielded.discoverDynamicMixins(loader, null, true).contains("client.model_memory.BakedModelCacheMixin"));

            ModuleRegistry disabled = new ModuleRegistry();
            disabled.evaluateEarly(id -> false, Map.of("anvil.disable", "true")::get);
            assertTrue(disabled.isGloballyDisabled());
            assertNull(disabled.discoverDynamicMixins(loader, null, true));
        }
    }

    @Test
    void allRealPhase6ManifestEntriesResolveOwnerAndRespectGating() throws Exception {
        ModuleRegistry defaultReg = new ModuleRegistry();
        defaultReg.evaluateEarly(id -> false, k -> null);

        ModuleRegistry disabledReg = new ModuleRegistry();
        disabledReg.evaluateEarly(id -> false, Map.of("anvil.disable", "true")::get);

        ClassLoader cl = ModuleRegistry.class.getClassLoader();
        List<String> clientManifests = List.of("gui_config", "shader", "render_ebe", "model_memory");
        for (String slice : clientManifests) {
            Path path = Path.of("src/main/resources/META-INF/anvil-client-mixins/" + slice + ".txt");
            assertTrue(Files.exists(path), "Missing manifest: " + path);
            for (String raw : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                String entry = raw.trim();
                if (entry.isEmpty()) {
                    continue;
                }
                String rel = entry.indexOf('.') < 0 ? "client." + slice + "." + entry : entry;
                String fqn = ModuleRegistry.MIXIN_PACKAGE_PREFIX + rel;
                if ("gui_config".equals(slice)) {
                    assertNull(ModuleRegistry.resolveMixinOwner(fqn), fqn);
                } else {
                    AnvilModuleId expected = switch (slice) {
                        case "shader" -> AnvilModuleId.SHADER_PIPELINE;
                        case "render_ebe" -> AnvilModuleId.CLIENT_CULLING;
                        case "model_memory" -> AnvilModuleId.OFFHEAP_CORE;
                        default -> throw new AssertionError(slice);
                    };
                    assertEquals(expected, ModuleRegistry.resolveMixinOwner(fqn), fqn);
                }
                assertTrue(defaultReg.shouldApplyMixin(fqn, true), "Expected client apply: " + fqn);
                assertFalse(defaultReg.shouldApplyMixin(fqn, false), "Expected server skip: " + fqn);
                assertFalse(disabledReg.shouldApplyMixin(fqn, true), "Expected disabled skip: " + fqn);
            }
        }

        List<String> commonManifests = List.of("offheap", "server_tick", "worldgen_pipeline");
        for (String slice : commonManifests) {
            Path path = Path.of("src/main/resources/META-INF/anvil-mixins/" + slice + ".txt");
            assertTrue(Files.exists(path), "Missing manifest: " + path);
            for (String raw : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                String entry = raw.trim();
                if (entry.isEmpty()) {
                    continue;
                }
                String rel = entry.indexOf('.') < 0 ? slice + "." + entry : entry;
                String fqn = ModuleRegistry.MIXIN_PACKAGE_PREFIX + rel;
                AnvilModuleId expected = switch (slice) {
                    case "offheap" -> AnvilModuleId.OFFHEAP_CORE;
                    case "server_tick" -> AnvilModuleId.ENTITY_SPATIAL;
                    case "worldgen_pipeline" -> AnvilModuleId.WORLDGEN_IO;
                    default -> throw new AssertionError(slice);
                };
                assertEquals(expected, ModuleRegistry.resolveMixinOwner(fqn), fqn);
                assertTrue(defaultReg.shouldApplyMixin(fqn, false), "Expected server apply: " + fqn);
                assertTrue(defaultReg.shouldApplyMixin(fqn, true), "Expected client apply: " + fqn);
                assertFalse(disabledReg.shouldApplyMixin(fqn, false), "Expected disabled skip: " + fqn);
                assertFalse(disabledReg.shouldApplyMixin(fqn, true), "Expected disabled skip: " + fqn);
            }
        }
        assertTrue(cl != null);
        List<String> serverDiscovered = defaultReg.discoverDynamicMixins(cl, ModuleRegistry.class, false);
        List<String> clientDiscovered = defaultReg.discoverDynamicMixins(cl, ModuleRegistry.class, true);
        assertEquals(45, serverDiscovered.size(), "Expected all 45 server dynamic mixins discovered");
        assertEquals(120, clientDiscovered.size(), "Expected all 120 client dynamic mixins discovered");
    }

    @Test
    void modConflictYieldingSkipsCollidingMixins() {
        ModuleRegistry sodium = new ModuleRegistry();
        sodium.evaluateEarly("sodium"::equals, k -> null);
        assertFalse(sodium.shouldApplyMixin(ModuleRegistry.MIXIN_PACKAGE_PREFIX + "client.gui.LevelRendererDeferChunkMixin", true));
        assertFalse(sodium.shouldApplyMixin(ModuleRegistry.MIXIN_PACKAGE_PREFIX + "client.gui.LeavesBlockMixin", true));
        assertFalse(sodium.shouldApplyMixin(ModuleRegistry.MIXIN_PACKAGE_PREFIX + "client.ebe.SectionCompilerEbeMixin", true));
        assertTrue(sodium.shouldApplyMixin(ModuleRegistry.MIXIN_PACKAGE_PREFIX + "client.gui.VideoSettingsScreenMixin", true));

        ModuleRegistry moreCulling = new ModuleRegistry();
        moreCulling.evaluateEarly("moreculling"::equals, k -> null);
        assertFalse(moreCulling.shouldApplyMixin(ModuleRegistry.MIXIN_PACKAGE_PREFIX + "client.ebe.AbstractSignRendererMixin", true));
        assertFalse(moreCulling.shouldApplyMixin(ModuleRegistry.MIXIN_PACKAGE_PREFIX + "client.ebe.EntityRendererMixin", true));
        assertFalse(moreCulling.shouldApplyMixin(ModuleRegistry.MIXIN_PACKAGE_PREFIX + "client.ebe.BeaconRendererMixin", true));

        ModuleRegistry particleCore = new ModuleRegistry();
        particleCore.evaluateEarly("particle_core"::equals, k -> null);
        assertFalse(particleCore.shouldApplyMixin(ModuleRegistry.MIXIN_PACKAGE_PREFIX + "client.ebe.ParticleEngineMixin", true));
        assertFalse(particleCore.shouldApplyMixin(ModuleRegistry.MIXIN_PACKAGE_PREFIX + "client.ebe.QuadParticleGroupMixin", true));

        ModuleRegistry clumps = new ModuleRegistry();
        clumps.evaluateEarly("clumps"::equals, k -> null);
        assertFalse(clumps.shouldApplyMixin(ModuleRegistry.MIXIN_PACKAGE_PREFIX + "server.tick.ExperienceOrbMixin", false));

        ModuleRegistry noisium = new ModuleRegistry();
        noisium.evaluateEarly("noisium"::equals, k -> null);
        assertFalse(noisium.shouldApplyMixin(ModuleRegistry.MIXIN_PACKAGE_PREFIX + "worldgen.pipeline.ChunkTerrainBuilderMixin", false));
    }
}
