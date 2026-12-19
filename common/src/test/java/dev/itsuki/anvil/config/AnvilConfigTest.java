package dev.itsuki.anvil.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnvilConfigTest {
    @Test
    void jsonRoundTripPreservesAllFields() {
        AnvilConfig original = AnvilConfig.builder()
            .showFpsOverlay(true)
            .showCoordinatesOverlay(true)
            .renderClouds(false)
            .cloudHeightOffset(42)
            .renderWeather(false)
            .renderVignette(false)
            .leavesQuality(AnvilConfig.LeavesQuality.FAST)
            .cullInteriorLeaves(true)
            .chunkUpdateThreads(8)
            .deferChunkUpdates(AnvilConfig.DeferMode.NEARBY)
            .useBlockFaceCulling(false)
            .useFogOcclusion(true)
            .useEntityCulling(false)
            .entityCullingMaxDistance(256)
            .animateOnlyVisibleTextures(false)
            .translucentFaceSorting(false)
            .translucentSortCameraDelta(0.75F)
            .enhancedBlockEntities(false)
            .cullParticles(false)
            .particlePercent(55)
            .signTextCullDistance(48)
            .itemFrameCullDistance(32)
            .cacheLightmap(false)
            .skipIdleDebugRenderers(false)
            .dynamicFpsEnabled(false)
            .unfocusedFps(25)
            .minimizedFps(5)
            .hoveredFps(90)
            .unfocusedVolumePercent(30)
            .fastQuitEnabled(false)
            .shadersEnabled(false)
            .selectedShaderpack("ComplementaryReimagined.zip")
            .maxShadowDistance(192)
            .entityShadowsInShader(false)
            .blockEntityShadowsInShader(false)
            .optimizeHoppers(false)
            .optimizeMobAiAndPoi(false)
            .optimizeScheduledTicks(false)
            .nativeExplosionRaycast(false)
            .directPaletteWorldgen(false)
            .nativeAquifer(false)
            .nativeRegionCompression(false)
            .clumpXpOrbs(true)
            .entityActivationRangeEnabled(true)
            .monsterActivationRange(48)
            .animalActivationRange(36)
            .miscActivationRange(20)
            .build();

        AnvilConfig restored = AnvilConfig.fromJson(original.toJson());
        assertEquals(original, restored);
    }

    @Test
    void clampsOutOfRangeAndInvalidJsonValuesSafely() {
        String corrupted = """
            {
              "cloudHeightOffset": 999,
              "leavesQuality": "ULTRA_BROKEN",
              "chunkUpdateThreads": -5,
              "deferChunkUpdates": "UNKNOWN",
              "entityCullingMaxDistance": 1,
              "translucentSortCameraDelta": 9.5,
              "particlePercent": 150,
              "signTextCullDistance": 1000,
              "itemFrameCullDistance": -10,
              "unfocusedFps": 0,
              "minimizedFps": 999,
              "hoveredFps": 500,
              "unfocusedVolumePercent": -20,
              "maxShadowDistance": 2048,
              "monsterActivationRange": 2,
              "animalActivationRange": 500,
              "miscActivationRange": 1
            }
            """;

        AnvilConfig cfg = AnvilConfig.fromJson(corrupted);
        assertEquals(128, cfg.cloudHeightOffset());
        assertEquals(AnvilConfig.LeavesQuality.DEFAULT, cfg.leavesQuality());
        assertEquals(0, cfg.chunkUpdateThreads());
        assertEquals(AnvilConfig.DeferMode.NEVER, cfg.deferChunkUpdates());
        assertEquals(16, cfg.entityCullingMaxDistance());
        assertEquals(2.0F, cfg.translucentSortCameraDelta());
        assertEquals(100, cfg.particlePercent());
        assertEquals(256, cfg.signTextCullDistance());
        assertEquals(8, cfg.itemFrameCullDistance());
        assertEquals(1, cfg.unfocusedFps());
        assertEquals(60, cfg.minimizedFps());
        assertEquals(260, cfg.hoveredFps());
        assertEquals(0, cfg.unfocusedVolumePercent());
        assertEquals(512, cfg.maxShadowDistance());
        assertEquals(8, cfg.monsterActivationRange());
        assertEquals(128, cfg.animalActivationRange());
        assertEquals(4, cfg.miscActivationRange());
        assertTrue(cfg.renderClouds());
    }

    @Test
    void initializesSavesAtomicallyNotifiesListenersAndAppliesPropertyOverrides(@TempDir Path tempDir) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<AnvilConfig> seen = new AtomicReference<>();
        java.util.function.Consumer<AnvilConfig> listener = cfg -> {
            calls.incrementAndGet();
            seen.set(cfg);
        };

        AnvilConfigHolder.addListener(listener);
        try {
            long gen0 = AnvilConfigHolder.generation();
            Map<String, String> props = Map.of(
                "anvil.shaderpack", "BSL_v8.zip",
                "anvil.client.unfocusedFps", "10",
                "anvil.client.minimizedFps", "2",
                "anvil.client.disableDynamicFps", "true",
                "anvil.client.disableFastQuit", "true"
            );

            AnvilConfigHolder.initialize(tempDir, props::get);
            Path configFile = tempDir.resolve("config").resolve("anvil.json");
            assertTrue(Files.isRegularFile(configFile));
            assertEquals(gen0 + 1L, AnvilConfigHolder.generation());
            assertEquals(1, calls.get());

            AnvilConfig current = AnvilConfigHolder.get();
            assertEquals("BSL_v8.zip", current.selectedShaderpack());
            assertEquals(10, current.unfocusedFps());
            assertEquals(2, current.minimizedFps());
            assertFalse(current.dynamicFpsEnabled());
            assertFalse(current.fastQuitEnabled());

            AnvilConfig updated = AnvilConfigHolder.updateAndSave(cfg -> cfg.toBuilder()
                .showFpsOverlay(true)
                .particlePercent(40)
                .build());
            assertEquals(gen0 + 2L, AnvilConfigHolder.generation());
            assertEquals(2, calls.get());
            assertEquals(updated, seen.get());
            assertTrue(updated.showFpsOverlay());
            assertEquals(40, updated.particlePercent());

            String diskJson = Files.readString(configFile, StandardCharsets.UTF_8);
            AnvilConfig diskCfg = AnvilConfig.fromJson(diskJson);
            assertTrue(diskCfg.showFpsOverlay());
            assertEquals(40, diskCfg.particlePercent());

            AnvilConfigHolder.setCurrentForTest(AnvilConfig.defaults());
            assertEquals(gen0 + 3L, AnvilConfigHolder.generation());
            assertEquals(3, calls.get());
            assertFalse(AnvilConfigHolder.get().showFpsOverlay());
        } finally {
            AnvilConfigHolder.removeListener(listener);
            AnvilConfigHolder.setCurrentForTest(AnvilConfig.defaults());
        }
    }
}
