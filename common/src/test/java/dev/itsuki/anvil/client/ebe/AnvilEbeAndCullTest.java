package dev.itsuki.anvil.client.ebe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AnvilEbeAndCullTest {
    @BeforeEach
    void setUp() {
        AnvilEbeController.clear();
        AnvilEbeBakedMeshEmitter.clear();
        AnvilParticleCuller.resetStats();
    }

    @Test
    void ebeGameTestGuardAndConfigTruthTable() {
        assertTrue(AnvilEbeController.isActive(true, false, false, false));
        assertFalse(AnvilEbeController.isActive(false, false, false, false));
        assertFalse(AnvilEbeController.isActive(true, true, false, false));
        assertTrue(AnvilEbeController.isActive(true, true, true, false));
        assertFalse(AnvilEbeController.isActive(true, false, false, true));
        assertFalse(AnvilEbeController.isActive(true, true, true, true));
    }

    @Test
    void ebeAnimationPredicates() {
        assertTrue(AnvilEbeController.isClosedLid(0.0F, 0.0F));
        assertFalse(AnvilEbeController.isClosedLid(0.1F, 0.0F));
        assertFalse(AnvilEbeController.isClosedLid(0.0F, 0.25F));

        assertTrue(AnvilEbeController.isIdleBell(false, false));
        assertFalse(AnvilEbeController.isIdleBell(true, false));
        assertFalse(AnvilEbeController.isIdleBell(false, true));
        assertFalse(AnvilEbeController.isIdleBell(true, true));

        assertTrue(AnvilEbeController.isIdleDecoratedPot(0L, false, 100L, 10));
        assertTrue(AnvilEbeController.isIdleDecoratedPot(0L, true, 100L, 10));
        assertFalse(AnvilEbeController.isIdleDecoratedPot(50L, true, 55L, 10));
        assertTrue(AnvilEbeController.isIdleDecoratedPot(50L, true, 60L, 10));
        assertTrue(AnvilEbeController.isIdleDecoratedPot(50L, true, 75L, 10));
        assertFalse(AnvilEbeController.isIdleDecoratedPot(50L, true, 49L, 10));
    }

    @Test
    void ebeDynamicHandoffLifecycle() {
        BlockPos pos = new BlockPos(10, 64, -20);

        assertTrue(AnvilEbeController.evaluateStaticDispatch(pos, true, false));
        assertFalse(AnvilEbeController.isInDynamicHandoff(pos));
        assertEquals(0L, AnvilEbeController.dynamicHandoffs());
        assertEquals(0L, AnvilEbeController.sectionRebuildsRequested());

        assertFalse(AnvilEbeController.evaluateStaticDispatch(pos, false, false));
        assertTrue(AnvilEbeController.isInDynamicHandoff(pos));
        assertEquals(1L, AnvilEbeController.dynamicHandoffs());
        assertEquals(1L, AnvilEbeController.sectionRebuildsRequested());

        assertFalse(AnvilEbeController.evaluateStaticDispatch(pos, false, false));
        assertEquals(1L, AnvilEbeController.dynamicHandoffs());
        assertEquals(1L, AnvilEbeController.sectionRebuildsRequested());

        assertTrue(AnvilEbeController.evaluateStaticDispatch(pos, true, false));
        assertFalse(AnvilEbeController.isInDynamicHandoff(pos));
        assertEquals(1L, AnvilEbeController.staticReturns());
        assertEquals(2L, AnvilEbeController.sectionRebuildsRequested());

        assertFalse(AnvilEbeController.evaluateStaticDispatch(pos, true, true));
        assertTrue(AnvilEbeController.isInDynamicHandoff(pos));
        assertEquals(2L, AnvilEbeController.dynamicHandoffs());
        assertEquals(3L, AnvilEbeController.sectionRebuildsRequested());
    }

    @Test
    void ebeBlocksAtlasJsonContainsRequiredEntitySources() throws IOException {
        try (InputStream in = AnvilEbeAndCullTest.class.getResourceAsStream("/assets/minecraft/atlases/blocks.json")) {
            assertNotNull(in);
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(json.contains("entity/chest/"));
            assertTrue(json.contains("entity/shulker/"));
            assertTrue(json.contains("entity/decorated_pot/"));
        }
    }

    @Test
    void ebeQuadBuilderEmitsExactCuboidsAndSpriteBoundedUvs() {
        float su0 = 0.25F;
        float sv0 = 0.125F;
        float su1 = 0.5F;
        float sv1 = 0.375F;

        List<BakedQuad> single = AnvilEbeQuadBuilder.buildChestQuads(ChestType.SINGLE, Direction.NORTH, null, su0, sv0, su1, sv1);
        assertEquals(18, single.size());
        assertUvsInside(single, su0, sv0, su1, sv1);

        List<BakedQuad> left = AnvilEbeQuadBuilder.buildChestQuads(ChestType.LEFT, Direction.EAST, null, su0, sv0, su1, sv1);
        assertEquals(15, left.size());
        assertUvsInside(left, su0, sv0, su1, sv1);

        List<BakedQuad> right = AnvilEbeQuadBuilder.buildChestQuads(ChestType.RIGHT, Direction.WEST, null, su0, sv0, su1, sv1);
        assertEquals(15, right.size());
        assertUvsInside(right, su0, sv0, su1, sv1);

        for (Direction dir : Direction.values()) {
            List<BakedQuad> shulker = AnvilEbeQuadBuilder.buildShulkerQuads(dir, null, su0, sv0, su1, sv1);
            assertEquals(12, shulker.size());
            assertUvsInside(shulker, su0, sv0, su1, sv1);
        }

        List<BakedQuad> bell = AnvilEbeQuadBuilder.buildBellQuads(Direction.SOUTH, null, su0, sv0, su1, sv1);
        assertEquals(12, bell.size());
        assertUvsInside(bell, su0, sv0, su1, sv1);

        List<BakedQuad> pot = AnvilEbeQuadBuilder.buildDecoratedPotQuads(Direction.NORTH, null, su0, sv0, su1, sv1, null, su0, sv0, su1, sv1);
        assertEquals(12, pot.size());
        assertUvsInside(pot, su0, sv0, su1, sv1);

        assertEquals(Identifier.withDefaultNamespace("entity/chest/normal"), AnvilEbeQuadBuilder.chestSpriteId(AnvilEbeQuadBuilder.ChestVariant.NORMAL, ChestType.SINGLE));
        assertEquals(Identifier.withDefaultNamespace("entity/chest/trapped_left"), AnvilEbeQuadBuilder.chestSpriteId(AnvilEbeQuadBuilder.ChestVariant.TRAPPED, ChestType.LEFT));
        assertEquals(Identifier.withDefaultNamespace("entity/chest/ender"), AnvilEbeQuadBuilder.chestSpriteId(AnvilEbeQuadBuilder.ChestVariant.ENDER, ChestType.SINGLE));
        assertEquals(Identifier.withDefaultNamespace("entity/shulker/shulker"), AnvilEbeQuadBuilder.shulkerSpriteId(null));
        assertEquals(Identifier.withDefaultNamespace("entity/shulker/shulker_red"), AnvilEbeQuadBuilder.shulkerSpriteId(DyeColor.RED));
    }

    @Test
    void ebeAtlasSafetyAndBakedEntryFlag() {
        assertTrue(AnvilEbeBakedMeshEmitter.canEmitIntoSectionBlocksAtlas(AnvilEbeBakedMeshEmitter.AtlasBucket.BLOCKS));
        assertTrue(AnvilEbeBakedMeshEmitter.canEmitIntoSectionBlocksAtlas(AnvilEbeBakedMeshEmitter.AtlasBucket.CHEST));
        assertTrue(AnvilEbeBakedMeshEmitter.canEmitIntoSectionBlocksAtlas(AnvilEbeBakedMeshEmitter.AtlasBucket.SHULKER));
        assertTrue(AnvilEbeBakedMeshEmitter.canEmitIntoSectionBlocksAtlas(AnvilEbeBakedMeshEmitter.AtlasBucket.DECORATED_POT));

        Identifier blocks = Identifier.withDefaultNamespace("textures/atlas/blocks.png");
        assertTrue(AnvilEbeBakedMeshEmitter.hasSheetMatch(AnvilEbeBakedMeshEmitter.AtlasBucket.BLOCKS, blocks));
        assertTrue(AnvilEbeBakedMeshEmitter.hasSheetMatch(AnvilEbeBakedMeshEmitter.AtlasBucket.CHEST, blocks));
        assertTrue(AnvilEbeBakedMeshEmitter.hasSheetMatch(AnvilEbeBakedMeshEmitter.AtlasBucket.SHULKER, blocks));
        assertTrue(AnvilEbeBakedMeshEmitter.hasSheetMatch(AnvilEbeBakedMeshEmitter.AtlasBucket.DECORATED_POT, blocks));

        BlockPos pos = new BlockPos(4, 65, 8);
        AnvilEbeBakedMeshEmitter.recordEntry(pos, AnvilEbeBakedMeshEmitter.AtlasBucket.CHEST, true);
        AnvilEbeBakedMeshEmitter.BakedBlockEntityEntry entry = AnvilEbeBakedMeshEmitter.lookup(pos);
        assertNotNull(entry);
        assertTrue(entry.bakedOnMatchingAtlas());
    }

    @Test
    void particlePercentageBudgetIsExactOverOneHundredSamples() {
        int[] percentages = {0, 1, 25, 50, 75, 99, 100};
        for (int pct : percentages) {
            int kept = 0;
            for (long i = 0L; i < 100L; i++) {
                if (AnvilParticleCuller.shouldSpawnParticle(pct, i)) {
                    kept++;
                }
            }
            assertEquals(pct, kept, "percent=" + pct);
        }
    }

    @Test
    void lightmapDirtyCacheTracksAllFieldsBitExactly() {
        AnvilLightmapCache cache = new AnvilLightmapCache();
        Vector3f blockTint = new Vector3f(1.0F, 0.9F, 0.8F);
        Vector3f skyColor = new Vector3f(0.5F, 0.6F, 1.0F);
        Vector3f ambient = new Vector3f(0.2F, 0.2F, 0.25F);
        Vector3f nvColor = new Vector3f(1.0F, 1.0F, 1.0F);

        assertFalse(cache.shouldSkipRender(true, false, 1.0F, 0.5F, 0.0F, 0.0F, 0.0F, 1.0F, blockTint, skyColor, ambient, nvColor));
        assertFalse(cache.isValid());
        assertEquals(0L, cache.renderedCount());

        assertFalse(cache.shouldSkipRender(true, true, 1.0F, 0.5F, 0.0F, 0.0F, 0.0F, 1.0F, blockTint, skyColor, ambient, nvColor));
        assertTrue(cache.isValid());
        assertEquals(1L, cache.renderedCount());

        assertTrue(cache.shouldSkipRender(true, true, 1.0F, 0.5F, 0.0F, 0.0F, 0.0F, 1.0F, blockTint, skyColor, ambient, nvColor));
        assertEquals(1L, cache.skippedCount());

        assertFalse(cache.shouldSkipRender(false, true, 1.0F, 0.5F, 0.0F, 0.0F, 0.0F, 1.0F, blockTint, skyColor, ambient, nvColor));
        assertEquals(2L, cache.renderedCount());

        assertFalse(cache.shouldSkipRender(true, true, 1.0F, 0.5F, -0.0F, 0.0F, 0.0F, 1.0F, blockTint, skyColor, ambient, nvColor));
        assertEquals(3L, cache.renderedCount());

        assertTrue(cache.shouldSkipRender(true, true, 1.0F, 0.5F, -0.0F, 0.0F, 0.0F, 1.0F, blockTint, skyColor, ambient, nvColor));
        assertEquals(2L, cache.skippedCount());

        Vector3f skyColorMut = new Vector3f(0.5F, 0.61F, 1.0F);
        assertFalse(cache.shouldSkipRender(true, true, 1.0F, 0.5F, -0.0F, 0.0F, 0.0F, 1.0F, blockTint, skyColorMut, ambient, nvColor));
        assertEquals(4L, cache.renderedCount());

        cache.invalidate();
        assertFalse(cache.shouldSkipRender(true, true, 1.0F, 0.5F, -0.0F, 0.0F, 0.0F, 1.0F, blockTint, skyColorMut, ambient, nvColor));
        assertEquals(5L, cache.renderedCount());
    }

    @Test
    void moreCullingDistanceBoundaries() {
        assertFalse(AnvilMoreCulling.shouldCullByDistance(64.0D * 64.0D, 64));
        assertTrue(AnvilMoreCulling.shouldCullByDistance(64.0D * 64.0D + 0.01D, 64));
        assertTrue(AnvilMoreCulling.shouldCullByDistance(0.0D, 0));

        assertFalse(AnvilMoreCulling.shouldCullByDistance(32.0D * 32.0D, 32));
        assertTrue(AnvilMoreCulling.shouldCullByDistance(32.0D * 32.0D + 0.01D, 32));
        assertTrue(AnvilMoreCulling.shouldCullByDistance(0.0D, -1));
    }

    private static void assertUvsInside(List<BakedQuad> quads, float su0, float sv0, float su1, float sv1) {
        for (BakedQuad q : quads) {
            for (int v = 0; v < 4; v++) {
                long packed = q.packedUV(v);
                float u = UVPair.unpackU(packed);
                float vv = UVPair.unpackV(packed);
                assertTrue(u >= su0 - 1e-6F && u <= su1 + 1e-6F);
                assertTrue(vv >= sv0 - 1e-6F && vv <= sv1 + 1e-6F);
            }
        }
    }

    @Test
    void ebeAtlasIdAndNonBooleanGameTestProperty() {
        assertEquals(Identifier.withDefaultNamespace("blocks"), AtlasIds.BLOCKS);
        String prevTest = System.getProperty("fabric.client.gametest");
        String prevForce = System.getProperty("anvil.ebe.forceInGameTest");
        try {
            System.setProperty("fabric.client.gametest", "1");
            System.clearProperty("anvil.ebe.forceInGameTest");
            assertFalse(AnvilEbeController.isActive());
            System.setProperty("fabric.client.gametest", "");
            assertFalse(AnvilEbeController.isActive());
            System.setProperty("anvil.ebe.forceInGameTest", "true");
            assertTrue(AnvilEbeController.isActive());
        } finally {
            if (prevTest == null) {
                System.clearProperty("fabric.client.gametest");
            } else {
                System.setProperty("fabric.client.gametest", prevTest);
            }
            if (prevForce == null) {
                System.clearProperty("anvil.ebe.forceInGameTest");
            } else {
                System.setProperty("anvil.ebe.forceInGameTest", prevForce);
            }
        }
    }
}
