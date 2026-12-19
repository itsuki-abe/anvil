package dev.itsuki.anvil.client.ebe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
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

        assertFalse(AnvilEbeController.evaluateStaticDispatch(pos, false, false));
        assertTrue(AnvilEbeController.isInDynamicHandoff(pos));
        assertEquals(1L, AnvilEbeController.dynamicHandoffs());

        assertFalse(AnvilEbeController.evaluateStaticDispatch(pos, false, false));
        assertEquals(1L, AnvilEbeController.dynamicHandoffs());

        assertTrue(AnvilEbeController.evaluateStaticDispatch(pos, true, false));
        assertFalse(AnvilEbeController.isInDynamicHandoff(pos));
        assertEquals(1L, AnvilEbeController.staticReturns());

        assertFalse(AnvilEbeController.evaluateStaticDispatch(pos, true, true));
        assertTrue(AnvilEbeController.isInDynamicHandoff(pos));
        assertEquals(2L, AnvilEbeController.dynamicHandoffs());
    }

    @Test
    void ebeAtlasSafetyChecks() {
        assertTrue(AnvilEbeBakedMeshEmitter.canEmitIntoSectionBlocksAtlas(AnvilEbeBakedMeshEmitter.AtlasBucket.BLOCKS));
        assertFalse(AnvilEbeBakedMeshEmitter.canEmitIntoSectionBlocksAtlas(AnvilEbeBakedMeshEmitter.AtlasBucket.CHEST));
        assertFalse(AnvilEbeBakedMeshEmitter.canEmitIntoSectionBlocksAtlas(AnvilEbeBakedMeshEmitter.AtlasBucket.SHULKER));
        assertFalse(AnvilEbeBakedMeshEmitter.canEmitIntoSectionBlocksAtlas(AnvilEbeBakedMeshEmitter.AtlasBucket.DECORATED_POT));

        Identifier blocks = Identifier.withDefaultNamespace("textures/atlas/blocks.png");
        Identifier chest = Identifier.withDefaultNamespace("textures/atlas/chest.png");
        Identifier shulker = Identifier.withDefaultNamespace("textures/atlas/shulker_boxes.png");
        Identifier pot = Identifier.withDefaultNamespace("textures/atlas/decorated_pot.png");

        assertTrue(AnvilEbeBakedMeshEmitter.hasSheetMatch(AnvilEbeBakedMeshEmitter.AtlasBucket.BLOCKS, blocks));
        assertFalse(AnvilEbeBakedMeshEmitter.hasSheetMatch(AnvilEbeBakedMeshEmitter.AtlasBucket.CHEST, blocks));
        assertTrue(AnvilEbeBakedMeshEmitter.hasSheetMatch(AnvilEbeBakedMeshEmitter.AtlasBucket.CHEST, chest));
        assertTrue(AnvilEbeBakedMeshEmitter.hasSheetMatch(AnvilEbeBakedMeshEmitter.AtlasBucket.SHULKER, shulker));
        assertTrue(AnvilEbeBakedMeshEmitter.hasSheetMatch(AnvilEbeBakedMeshEmitter.AtlasBucket.DECORATED_POT, pot));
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
        assertFalse(AnvilMoreCulling.shouldCullSignText(64.0D * 64.0D, 64));
        assertTrue(AnvilMoreCulling.shouldCullSignText(64.0D * 64.0D + 0.01D, 64));
        assertTrue(AnvilMoreCulling.shouldCullSignText(0.0D, 0));

        assertFalse(AnvilMoreCulling.shouldCullItemFrame(32.0D * 32.0D, 32));
        assertTrue(AnvilMoreCulling.shouldCullItemFrame(32.0D * 32.0D + 0.01D, 32));
        assertTrue(AnvilMoreCulling.shouldCullItemFrame(0.0D, -1));
    }
}
