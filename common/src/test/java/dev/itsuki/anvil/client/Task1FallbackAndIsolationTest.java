package dev.itsuki.anvil.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.renderpearl.api.pipeline.IndexType;
import dev.itsuki.anvil.client.batch.AnvilBatchPacker;
import dev.itsuki.anvil.client.chunkrender.AnvilCachedLayerSlice;
import dev.itsuki.anvil.client.chunkrender.AnvilRenderSectionFastAccess;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.lang.reflect.Field;
import java.util.Map;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

final class Task1FallbackAndIsolationTest {
    @Test
    void vanillaCompiledMeshFallbackBuildsNonEmptySnapshotWithoutMixinInterface() throws Exception {
        SectionCompiler.Results results = new SectionCompiler.Results();
        CompiledSectionMesh vanillaMesh = new CompiledSectionMesh(
            TranslucencyPointOfView.of(Vec3.ZERO, 0L),
            results,
            0L
        );
        Field drawsField = CompiledSectionMesh.class.getDeclaredField("draws");
        drawsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<ChunkSectionLayer, SectionMesh.SectionDraw> draws =
            (Map<ChunkSectionLayer, SectionMesh.SectionDraw>) drawsField.get(vanillaMesh);
        draws.put(ChunkSectionLayer.SOLID, new SectionMesh.SectionDraw(24, IndexType.SHORT, false));
        draws.put(ChunkSectionLayer.TRANSLUCENT, new SectionMesh.SectionDraw(12, IndexType.SHORT, true));

        int expectedMask = (1 << ChunkSectionLayer.SOLID.ordinal()) | (1 << ChunkSectionLayer.TRANSLUCENT.ordinal());
        assertEquals(expectedMask, AnvilCachedLayerSlice.computeVanillaLayerMask(vanillaMesh));

        AnvilRenderSectionFastAccess.Snapshot snap = AnvilCachedLayerSlice.buildSectionSnapshot(vanillaMesh);
        assertEquals(expectedMask, snap.renderableLayerMask());
        assertEquals(vanillaMesh, snap.compiledMesh());
        assertNotNull(snap.layerSlices());
        assertEquals(3, snap.layerSlices().length);
    }

    @Test
    void batchImmediateHonorsForceJavaFallbackPropertyAtRuntime() {
        String prevProp = System.getProperty("anvil.forceJavaFallback");
        ModuleRegistry global = ModuleRegistry.global();
        try {
            global.activateRuntime(true, "test", true);
            global.setForceFallbackOverride(false);
            global.setModuleDispatchFallbackOverride(AnvilModuleId.BATCH_IMMEDIATE, false);

            System.clearProperty("anvil.forceJavaFallback");
            assertTrue(AnvilBatchPacker.isBatchImmediateActive());
            assertTrue(ModuleRegistry.isModuleActive(AnvilModuleId.BATCH_IMMEDIATE));

            System.setProperty("anvil.forceJavaFallback", "true");
            assertFalse(AnvilBatchPacker.isBatchImmediateActive());
            assertFalse(ModuleRegistry.isModuleActive(AnvilModuleId.BATCH_IMMEDIATE));
        } finally {
            if (prevProp == null) {
                System.clearProperty("anvil.forceJavaFallback");
            } else {
                System.setProperty("anvil.forceJavaFallback", prevProp);
            }
            global.setForceFallbackOverride(false);
            global.setModuleDispatchFallbackOverride(AnvilModuleId.BATCH_IMMEDIATE, false);
        }
    }
}
