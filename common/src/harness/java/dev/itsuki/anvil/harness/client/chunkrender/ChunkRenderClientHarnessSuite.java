package dev.itsuki.anvil.harness.client.chunkrender;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PulledFormats;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.itsuki.anvil.client.chunkrender.AnvilChunkRenderBridge;
import dev.itsuki.anvil.client.chunkrender.ChunkRenderLayouts;
import dev.itsuki.anvil.client.chunkrender.ChunkRenderStatsSnapshot;
import dev.itsuki.anvil.client.chunkrender.TerrainMesherStatsSnapshot;
import dev.itsuki.anvil.harness.client.ClientSliceSuite;
import dev.itsuki.anvil.harness.client.DeterministicClientScene;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator.ParityMetrics;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ChunkRenderClientHarnessSuite implements ClientSliceSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("ChunkRenderClientHarnessSuite");
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final ChunkSectionLayer[] LAYERS = ChunkSectionLayer.values();

    private static final int WARMUP_PAIRS = 3;
    private static final int MEASURED_PAIRS = 7;

    private static final int MAX_CAPTURED_WORLD_SECTIONS = 40;
    private static final int SECTION_COMPILE_REPEATS_PER_PASS = 4;
    private static final int MAX_REBUILD_POLL_TICKS = 160;
    private static final int STABLE_TICKS_REQUIRED = 4;

    public ChunkRenderClientHarnessSuite() {}

    @Override
    public String sliceName() {
        return "chunkrender";
    }

    @Override
    public AnvilModuleId moduleId() {
        return AnvilModuleId.CHUNK_RENDER;
    }

    @Override
    public void verifyAndBenchmark(Context context) throws Exception {
        ModuleRegistry registry = ModuleRegistry.global();
        if (context.vanillaReferenceScreenshot() == null) {
            throw new AssertionError("Expected non-null spine vanillaReferenceScreenshot for chunkrender slice");
        }

        ParityMetrics cleanParity;
        ParityMetrics flatFullbrightAoFault;
        ParityMetrics invertSortFault;
        ParityMetrics clearVisGraphFault;
        ChunkRenderStatsSnapshot liveCompileStats;
        TerrainMesherStatsSnapshot liveMesherStats;
        NativeImage chunkVanillaRef = null;

        AnvilChunkRenderBridge.setFaultModeOverride(ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE);
        AnvilChunkRenderBridge.setMeshFaultModeOverride(ChunkRenderLayouts.ANVIL_MESH_FAULT_NONE);
        AnvilChunkRenderBridge.resetRecordedStats();
        AnvilChunkRenderBridge.setRecordStats(true);

        try {
            registry.setForceFallbackOverride(false);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, true);
            AnvilChunkRenderBridge.resetRecordedStats();
            int fallbackVisibleSections = rebuildAllSectionsAndAwait(context, 4);
            ChunkRenderStatsSnapshot fallbackStats = AnvilChunkRenderBridge.snapshotRecordedStats();
            TerrainMesherStatsSnapshot fallbackMesherStats = AnvilChunkRenderBridge.snapshotRecordedMesherStats();
            if (fallbackVisibleSections <= 0) {
                throw new AssertionError("Expected compiled visible sections during Vanilla fallback reference capture");
            }
            if (fallbackStats.visgraphsResolved() != 0L
                || fallbackStats.sortBatchesExecuted() != 0L
                || fallbackMesherStats.sectionsCompiled() != 0L) {
                throw new AssertionError(
                    "Expected zero native chunkrender calls in fallback mode, got "
                        + fallbackStats + " / " + fallbackMesherStats
                );
            }
            chunkVanillaRef = context.captureScreenshot("chunkrender-fallback-java");

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, false);
            AnvilChunkRenderBridge.resetRecordedStats();
            int nativeVisibleSections = rebuildAllSectionsAndAwait(context, 4);
            liveCompileStats = AnvilChunkRenderBridge.snapshotRecordedStats();
            liveMesherStats = AnvilChunkRenderBridge.snapshotRecordedMesherStats();
            if (nativeVisibleSections != fallbackVisibleSections) {
                throw new AssertionError(
                    "Visible section count mismatch between fallback (" + fallbackVisibleSections
                        + ") and active native (" + nativeVisibleSections + ")"
                );
            }
            if (liveMesherStats.sectionsCompiled() <= 0L || liveMesherStats.quadsEmitted() <= 0L) {
                throw new AssertionError(
                    "Expected positive live TerrainMesherStatsSnapshot during chunk compile, got " + liveMesherStats
                );
            }
            if (liveCompileStats.visgraphsResolved() <= 0L) {
                throw new AssertionError(
                    "Expected positive live visgraphsResolved during chunk compile, got " + liveCompileStats
                );
            }
            if (liveCompileStats.sortBatchesExecuted() <= 0L || liveCompileStats.quadsSorted() <= 0L) {
                throw new AssertionError(
                    "Expected positive live translucent quad sorts during chunk compile, got " + liveCompileStats
                );
            }

            try (NativeImage activeImg = context.captureScreenshot("chunkrender-active-native")) {
                cleanParity = ScreenshotParityValidator.assertExactParity(
                    chunkVanillaRef,
                    activeImg,
                    "chunkrender-active-" + context.requestedBackend()
                );
            }
            context.assertScreenshotEquals(chunkVanillaRef);

            AnvilChunkRenderBridge.setMeshFaultModeOverride(ChunkRenderLayouts.ANVIL_MESH_FAULT_FLAT_FULLBRIGHT_AO);
            rebuildAllSectionsAndAwait(context, 4);
            try (NativeImage faultImg = context.captureScreenshot("chunkrender-fault-flat-fullbright-ao")) {
                flatFullbrightAoFault = ScreenshotParityValidator.assertVisualDifference(
                    chunkVanillaRef,
                    faultImg,
                    "chunkrender-flat-fullbright-ao-" + context.requestedBackend()
                );
            }
            AnvilChunkRenderBridge.setMeshFaultModeOverride(ChunkRenderLayouts.ANVIL_MESH_FAULT_NONE);

            AnvilChunkRenderBridge.setFaultModeOverride(ChunkRenderLayouts.ANVIL_CHUNK_FAULT_INVERT_SORT_ORDER);
            rebuildAllSectionsAndAwait(context, 4);
            try (NativeImage faultImg = context.captureScreenshot("chunkrender-fault-invert-sort")) {
                invertSortFault = ScreenshotParityValidator.assertVisualDifference(
                    chunkVanillaRef,
                    faultImg,
                    "chunkrender-invert-sort-" + context.requestedBackend()
                );
            }

            AnvilChunkRenderBridge.setFaultModeOverride(ChunkRenderLayouts.ANVIL_CHUNK_FAULT_CLEAR_VISGRAPH);
            rebuildAllSectionsAndAwait(context, 4);
            try (NativeImage faultImg = context.captureScreenshot("chunkrender-fault-clear-visgraph")) {
                clearVisGraphFault = ScreenshotParityValidator.assertVisualDifference(
                    chunkVanillaRef,
                    faultImg,
                    "chunkrender-clear-visgraph-" + context.requestedBackend()
                );
            }

            AnvilChunkRenderBridge.setFaultModeOverride(ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE);
            AnvilChunkRenderBridge.setMeshFaultModeOverride(ChunkRenderLayouts.ANVIL_MESH_FAULT_NONE);
            rebuildAllSectionsAndAwait(context, 4);
            try (NativeImage recoveredImg = context.captureScreenshot("chunkrender-recovered-native")) {
                ScreenshotParityValidator.assertExactParity(
                    chunkVanillaRef,
                    recoveredImg,
                    "chunkrender-recovered-" + context.requestedBackend()
                );
            }
            context.assertScreenshotEquals(chunkVanillaRef);
        } finally {
            if (chunkVanillaRef != null && !chunkVanillaRef.isClosed()) {
                chunkVanillaRef.close();
            }
            AnvilChunkRenderBridge.setFaultModeOverride(ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE);
            AnvilChunkRenderBridge.setMeshFaultModeOverride(ChunkRenderLayouts.ANVIL_MESH_FAULT_NONE);
            registry.setForceFallbackOverride(false);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, false);
        }

        WorldCompileBenchFixture fixture = captureWorldCompileFixture(context);
        if (fixture.sections.isEmpty()) {
            throw new AssertionError("Expected non-empty captured world RenderSectionRegions for chunkrender benchmark");
        }

        double[] fallbackSamples = new double[MEASURED_PAIRS];
        double[] nativeSamples = new double[MEASURED_PAIRS];
        int[] errorBox = {0};
        boolean[] checksumBox = {true};

        context.computeOnClient(mc -> {
            try (SectionBufferBuilderPack packA = new SectionBufferBuilderPack();
                 SectionBufferBuilderPack packB = new SectionBufferBuilderPack()) {
                verifyExactByteParityAcrossWorldSections(fixture, packA, packB, registry);

                for (int pair = 0; pair < WARMUP_PAIRS; pair++) {
                    boolean reverse = (pair & 1) == 1;
                    long fbHash;
                    long natHash;
                    if (!reverse) {
                        fbHash = executeSectionCompilePass(fixture, packA, registry, true).checksum;
                        natHash = executeSectionCompilePass(fixture, packA, registry, false).checksum;
                    } else {
                        natHash = executeSectionCompilePass(fixture, packA, registry, false).checksum;
                        fbHash = executeSectionCompilePass(fixture, packA, registry, true).checksum;
                    }
                    if (fbHash != natHash) {
                        checksumBox[0] = false;
                        errorBox[0]++;
                    }
                }

                AnvilChunkRenderBridge.resetRecordedStats();
                AnvilChunkRenderBridge.setRecordStats(true);

                for (int pair = 0; pair < MEASURED_PAIRS; pair++) {
                    boolean reverse = (pair & 1) == 1;
                    PassOutcome fb;
                    PassOutcome nat;
                    if (!reverse) {
                        fb = executeSectionCompilePass(fixture, packA, registry, true);
                        nat = executeSectionCompilePass(fixture, packA, registry, false);
                    } else {
                        nat = executeSectionCompilePass(fixture, packA, registry, false);
                        fb = executeSectionCompilePass(fixture, packA, registry, true);
                    }
                    fallbackSamples[pair] = fb.elapsedMs;
                    nativeSamples[pair] = nat.elapsedMs;
                    if (fb.checksum != nat.checksum) {
                        checksumBox[0] = false;
                        errorBox[0]++;
                    }
                }
            } finally {
                registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, false);
                AnvilChunkRenderBridge.setRecordStats(false);
            }
            return null;
        });

        int errorCount = errorBox[0];
        boolean checksumMatched = checksumBox[0];

        ChunkRenderStatsSnapshot benchStats = AnvilChunkRenderBridge.snapshotRecordedStats();
        TerrainMesherStatsSnapshot benchMesherStats = AnvilChunkRenderBridge.snapshotRecordedMesherStats();
        AnvilChunkRenderBridge.resetRecordedStats();

        if (errorCount != 0 || !checksumMatched) {
            throw new AssertionError(
                "ChunkRender benchmark parity failed: errorCount=" + errorCount + " checksumMatched=" + checksumMatched
            );
        }
        if (benchMesherStats.sectionsCompiled() <= 0L
            || benchMesherStats.quadsInput() <= 0L
            || benchMesherStats.quadsEmitted() <= 0L
            || benchMesherStats.aoQuadsLit() <= 0L
            || benchStats.visgraphsResolved() <= 0L
            || benchStats.bfsVoxelsVisited() <= 0L
            || benchStats.sortBatchesExecuted() <= 0L
            || benchStats.quadsSorted() <= 0L) {
            throw new AssertionError(
                "Expected positive native ChunkRender and TerrainMesher work counters, got "
                    + benchStats + " / " + benchMesherStats
            );
        }

        double fbMedian = median(fallbackSamples);
        double natMedian = median(nativeSamples);
        double fbMin = min(fallbackSamples);
        double fbMax = max(fallbackSamples);
        double natMin = min(nativeSamples);
        double natMax = max(nativeSamples);
        double ratio = natMedian > 0.0 ? round4(fbMedian / natMedian) : 1.0;

        Path outPath = context.reportPath(sliceName());
        if (outPath.getParent() != null) {
            Files.createDirectories(outPath.getParent());
        }

        String json = "{\n"
            + "  \"slice\": \"chunkrender\",\n"
            + "  \"loader\": \"fabric\",\n"
            + "  \"backend\": \"" + escapeJson(context.requestedBackend()) + "\",\n"
            + "  \"active_backend\": \"" + escapeJson(context.activeBackendName()) + "\",\n"
            + "  \"device_name\": \"" + escapeJson(context.deviceName()) + "\",\n"
            + "  \"driver_info\": \"" + escapeJson(context.driverInfo()) + "\",\n"
            + "  \"error_count\": " + errorCount + ",\n"
            + "  \"checksum_matched\": " + checksumMatched + ",\n"
            + "  \"screenshot_width\": " + cleanParity.width() + ",\n"
            + "  \"screenshot_height\": " + cleanParity.height() + ",\n"
            + "  \"screenshot_mse\": " + formatDouble(cleanParity.mse()) + ",\n"
            + "  \"flat_fullbright_ao_fault_mse\": " + formatDouble(flatFullbrightAoFault.mse()) + ",\n"
            + "  \"invert_sort_fault_mse\": " + formatDouble(invertSortFault.mse()) + ",\n"
            + "  \"clear_visgraph_fault_mse\": " + formatDouble(clearVisGraphFault.mse()) + ",\n"
            + "  \"fault_controls_passed\": 3,\n"
            + "  \"measured_pairs\": " + MEASURED_PAIRS + ",\n"
            + "  \"fallback_java_ms\": {\n"
            + "    \"median\": " + formatDouble(round4(fbMedian)) + ",\n"
            + "    \"min\": " + formatDouble(round4(fbMin)) + ",\n"
            + "    \"max\": " + formatDouble(round4(fbMax)) + ",\n"
            + "    \"samples\": " + formatArray(fallbackSamples) + "\n"
            + "  },\n"
            + "  \"active_native_ms\": {\n"
            + "    \"median\": " + formatDouble(round4(natMedian)) + ",\n"
            + "    \"min\": " + formatDouble(round4(natMin)) + ",\n"
            + "    \"max\": " + formatDouble(round4(natMax)) + ",\n"
            + "    \"samples\": " + formatArray(nativeSamples) + "\n"
            + "  },\n"
            + "  \"speedup_ratio\": " + formatDouble(ratio) + ",\n"
            + "  \"work_counters\": {\n"
            + "    \"live_sections_compiled\": " + liveMesherStats.sectionsCompiled() + ",\n"
            + "    \"live_quads_input\": " + liveMesherStats.quadsInput() + ",\n"
            + "    \"live_quads_culled\": " + liveMesherStats.quadsCulled() + ",\n"
            + "    \"live_quads_emitted\": " + liveMesherStats.quadsEmitted() + ",\n"
            + "    \"live_ao_quads_lit\": " + liveMesherStats.aoQuadsLit() + ",\n"
            + "    \"live_mesh_simd_batches_evaluated\": " + liveMesherStats.simdBatchesEvaluated() + ",\n"
            + "    \"live_visgraphs_resolved\": " + liveCompileStats.visgraphsResolved() + ",\n"
            + "    \"live_bfs_voxels_visited\": " + liveCompileStats.bfsVoxelsVisited() + ",\n"
            + "    \"live_sort_batches_executed\": " + liveCompileStats.sortBatchesExecuted() + ",\n"
            + "    \"live_quads_sorted\": " + liveCompileStats.quadsSorted() + ",\n"
            + "    \"sections_compiled\": " + benchMesherStats.sectionsCompiled() + ",\n"
            + "    \"quads_input\": " + benchMesherStats.quadsInput() + ",\n"
            + "    \"quads_culled\": " + benchMesherStats.quadsCulled() + ",\n"
            + "    \"quads_emitted\": " + benchMesherStats.quadsEmitted() + ",\n"
            + "    \"ao_quads_lit\": " + benchMesherStats.aoQuadsLit() + ",\n"
            + "    \"mesh_simd_batches_evaluated\": " + benchMesherStats.simdBatchesEvaluated() + ",\n"
            + "    \"visgraphs_resolved\": " + benchStats.visgraphsResolved() + ",\n"
            + "    \"bfs_voxels_visited\": " + benchStats.bfsVoxelsVisited() + ",\n"
            + "    \"sort_batches_executed\": " + benchStats.sortBatchesExecuted() + ",\n"
            + "    \"quads_sorted\": " + benchStats.quadsSorted() + ",\n"
            + "    \"pixels_verified\": " + cleanParity.totalPixels() + "\n"
            + "  }\n"
            + "}\n";

        writeAtomically(outPath, json);
        LOGGER.info(
            "Wrote chunkrender report to {} (backend={}, mse={}, aoFaultMse={}, invertFaultMse={}, clearVisFaultMse={}, Java {} ms -> Zig {} ms, {}x)",
            outPath.toAbsolutePath(),
            context.activeBackendName(),
            cleanParity.mse(),
            flatFullbrightAoFault.mse(),
            invertSortFault.mse(),
            clearVisGraphFault.mse(),
            formatDouble(fbMedian),
            formatDouble(natMedian),
            formatDouble(ratio)
        );
    }

    private record CapturedSectionTarget(
        SectionPos sectionPos,
        RenderSectionRegion region,
        VertexSorting sorting
    ) {}

    private record WorldCompileBenchFixture(
        SectionCompiler compiler,
        List<CapturedSectionTarget> sections
    ) {}

    private record PassOutcome(double elapsedMs, long checksum) {}

    private static WorldCompileBenchFixture captureWorldCompileFixture(Context context) throws Exception {
        return context.computeOnClient(mc -> {
            if (mc.level == null) {
                throw new IllegalStateException("Expected active ClientLevel for chunkrender fixture capture");
            }
            SectionCompiler compiler = new SectionCompiler(
                mc.options.ambientOcclusion().get(),
                mc.options.cutoutLeaves().get(),
                mc.getModelManager().getBlockStateModelSet(),
                mc.getModelManager().getFluidStateModelSet(),
                mc.getBlockColors()
            );
            RenderRegionCache cache = new RenderRegionCache();
            List<CapturedSectionTarget> targets = new ArrayList<>(MAX_CAPTURED_WORLD_SECTIONS);

            int camSecX = SectionPos.blockToSectionCoord((int) Math.floor(DeterministicClientScene.CAMERA_X));
            int camSecY = SectionPos.blockToSectionCoord((int) Math.floor(DeterministicClientScene.CAMERA_EYE_Y));
            int camSecZ = SectionPos.blockToSectionCoord((int) Math.floor(DeterministicClientScene.CAMERA_Z));

            outer:
            for (int radius = 0; radius <= 3; radius++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                            continue;
                        }
                        int sx = camSecX + dx;
                        int sz = camSecZ + dz;
                        if (!mc.level.hasChunk(sx, sz)) {
                            continue;
                        }
                        LevelChunk chunk = mc.level.getChunk(sx, sz);
                        LevelChunkSection[] chunkSections = chunk.getSections();
                        for (int dy = -3; dy <= 2; dy++) {
                            int sy = camSecY + dy;
                            int secIdx = chunk.getSectionIndexFromSectionY(sy);
                            if (secIdx < 0 || secIdx >= chunkSections.length) {
                                continue;
                            }
                            if (chunkSections[secIdx].hasOnlyAir()) {
                                continue;
                            }
                            SectionPos sp = SectionPos.of(sx, sy, sz);
                            RenderSectionRegion region = cache.createRegion(mc.level, sp.asLong());
                            float ox = (float) (DeterministicClientScene.CAMERA_X - (double) sp.minBlockX());
                            float oy = (float) (DeterministicClientScene.CAMERA_EYE_Y - (double) sp.minBlockY());
                            float oz = (float) (DeterministicClientScene.CAMERA_Z - (double) sp.minBlockZ());
                            VertexSorting sorting = VertexSorting.byDistance(ox, oy, oz);
                            targets.add(new CapturedSectionTarget(sp, region, sorting));
                            if (targets.size() >= MAX_CAPTURED_WORLD_SECTIONS) {
                                break outer;
                            }
                        }
                    }
                }
            }
            return new WorldCompileBenchFixture(compiler, targets);
        });
    }

    private static void verifyExactByteParityAcrossWorldSections(
        WorldCompileBenchFixture fixture,
        SectionBufferBuilderPack packFb,
        SectionBufferBuilderPack packNat,
        ModuleRegistry registry
    ) {
        for (int i = 0; i < fixture.sections.size(); i++) {
            CapturedSectionTarget target = fixture.sections.get(i);
            packFb.clearAll();
            packNat.clearAll();

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, true);
            SectionCompiler.Results fbRes = fixture.compiler.compile(target.sectionPos, target.region, target.sorting, packFb);

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, false);
            SectionCompiler.Results natRes = fixture.compiler.compile(target.sectionPos, target.region, target.sorting, packNat);

            try {
                long fbVis = extractVisibilityMask(fbRes.visibilitySet);
                long natVis = extractVisibilityMask(natRes.visibilitySet);
                if (fbVis != natVis) {
                    throw new AssertionError("VisibilitySet mismatch at " + target.sectionPos + ": fb=" + fbVis + " nat=" + natVis);
                }
                if (fbRes.blockEntities.size() != natRes.blockEntities.size()) {
                    throw new AssertionError("BlockEntity count mismatch at " + target.sectionPos);
                }
                for (int b = 0; b < fbRes.blockEntities.size(); b++) {
                    BlockPos p1 = fbRes.blockEntities.get(b).getBlockPos();
                    BlockPos p2 = natRes.blockEntities.get(b).getBlockPos();
                    if (!p1.equals(p2)) {
                        throw new AssertionError("BlockEntity order mismatch at " + target.sectionPos + ": " + p1 + " vs " + p2);
                    }
                }

                for (ChunkSectionLayer layer : LAYERS) {
                    MeshData fbMesh = fbRes.renderedLayers.get(layer);
                    MeshData natMesh = natRes.renderedLayers.get(layer);
                    if ((fbMesh == null) != (natMesh == null)) {
                        throw new AssertionError("Layer presence mismatch on " + layer + " at " + target.sectionPos);
                    }
                    if (fbMesh == null) {
                        continue;
                    }
                    if (!fbMesh.drawState().equals(natMesh.drawState())) {
                        throw new AssertionError(
                            "DrawState mismatch on " + layer + " at " + target.sectionPos
                                + ": fb=" + fbMesh.drawState() + " nat=" + natMesh.drawState()
                        );
                    }
                    assertPulledSectionBufferExactParity(
                        fbMesh.vertexBuffer(),
                        natMesh.vertexBuffer(),
                        fbMesh.drawState().vertexCount() / 4,
                        target.sectionPos,
                        layer
                    );
                    ByteBuffer fbIdx = fbMesh.indexBuffer();
                    ByteBuffer natIdx = natMesh.indexBuffer();
                    if ((fbIdx == null) != (natIdx == null)) {
                        throw new AssertionError("IndexBuffer presence mismatch on " + layer + " at " + target.sectionPos);
                    }
                    if (fbIdx != null) {
                        if (fbIdx.remaining() != natIdx.remaining()) {
                            throw new AssertionError("IndexBuffer size mismatch on " + layer + " at " + target.sectionPos);
                        }
                        long fbIdxAddr = MemoryUtil.memAddress(fbIdx);
                        long natIdxAddr = MemoryUtil.memAddress(natIdx);
                        int rem = fbIdx.remaining();
                        for (int off = 0; off < rem; off++) {
                            byte b1 = MemoryUtil.memGetByte(fbIdxAddr + off);
                            byte b2 = MemoryUtil.memGetByte(natIdxAddr + off);
                            if (b1 != b2) {
                                throw new AssertionError(
                                    "Sorted IndexBuffer byte mismatch on " + layer + " at " + target.sectionPos + " off=" + off
                                );
                            }
                        }
                    }
                }
            } finally {
                fbRes.release();
                natRes.release();
            }
        }
    }

    private static void assertPulledSectionBufferExactParity(
        ByteBuffer fbBuf,
        ByteBuffer natBuf,
        int faceCount,
        SectionPos sectionPos,
        ChunkSectionLayer layer
    ) {
        if (fbBuf.remaining() != natBuf.remaining()) {
            throw new AssertionError(
                "VertexBuffer size mismatch on " + layer + " at " + sectionPos
                    + ": fb=" + fbBuf.remaining() + " nat=" + natBuf.remaining()
            );
        }
        long fbAddr = MemoryUtil.memAddress(fbBuf);
        long natAddr = MemoryUtil.memAddress(natBuf);
        int faceStride = PulledFormats.TERRAIN_FACE_SIZE;
        int faceBytes = faceCount * faceStride;
        int total = fbBuf.remaining();
        int vertStride = PulledFormats.TERRAIN_BAKED_QUAD_VERTEX_SIZE;
        int quadBytes = vertStride * 4;
        int trailerBytes = total - faceBytes;
        if (trailerBytes < 0 || (trailerBytes % quadBytes) != 0) {
            throw new AssertionError("Invalid BakedQuad trailer size " + trailerBytes + " on " + layer + " " + sectionPos);
        }
        int uniqueQuads = trailerBytes / quadBytes;

        if (layer == ChunkSectionLayer.TRANSLUCENT) {
            for (int f = 0; f < faceCount; f++) {
                long o = (long) f * faceStride;
                if (MemoryUtil.memGetInt(fbAddr + o) != MemoryUtil.memGetInt(natAddr + o)) {
                    throw new AssertionError("Face position mismatch at face " + f + " on " + layer + " " + sectionPos);
                }
                for (int c = 5; c < 8; c++) {
                    if (MemoryUtil.memGetByte(fbAddr + o + c) != MemoryUtil.memGetByte(natAddr + o + c)) {
                        throw new AssertionError("Face RGB tint mismatch at face " + f + " on " + layer + " " + sectionPos);
                    }
                }
                if (MemoryUtil.memGetInt(fbAddr + o + 8L) != MemoryUtil.memGetInt(natAddr + o + 8L)) {
                    throw new AssertionError("Face AO brightness mismatch at face " + f + " on " + layer + " " + sectionPos);
                }
                if (MemoryUtil.memGetLong(fbAddr + o + 12L) != MemoryUtil.memGetLong(natAddr + o + 12L)) {
                    throw new AssertionError("Face lightmap mismatch at face " + f + " on " + layer + " " + sectionPos);
                }
                if (MemoryUtil.memGetInt(fbAddr + o + 20L) != MemoryUtil.memGetInt(natAddr + o + 20L)) {
                    throw new AssertionError("Face bakedQuadIndex mismatch at face " + f + " on " + layer + " " + sectionPos);
                }
                if (MemoryUtil.memGetLong(natAddr + o + 24L) != 0L) {
                    throw new AssertionError("Expected zeroed +24..31 padding at face " + f + " on " + layer + " " + sectionPos);
                }
            }
            for (int off = faceBytes; off < total; off += vertStride) {
                for (int b = 0; b < 24; b += 4) {
                    if (MemoryUtil.memGetInt(fbAddr + off + b) != MemoryUtil.memGetInt(natAddr + off + b)) {
                        throw new AssertionError(
                            "BakedQuad trailer vertex mismatch at off=" + (off + b) + " on " + layer + " " + sectionPos
                        );
                    }
                }
            }
            return;
        }

        byte[][] fbResolved = new byte[faceCount][115];
        byte[][] natResolved = new byte[faceCount][115];
        for (int f = 0; f < faceCount; f++) {
            long o = (long) f * faceStride;
            if (MemoryUtil.memGetLong(natAddr + o + 24L) != 0L) {
                throw new AssertionError("Expected zeroed +24..31 padding at face " + f + " on " + layer + " " + sectionPos);
            }
            extractResolvedFaceRecord(fbAddr, faceBytes, vertStride, quadBytes, uniqueQuads, f, fbResolved[f], layer, sectionPos);
            extractResolvedFaceRecord(natAddr, faceBytes, vertStride, quadBytes, uniqueQuads, f, natResolved[f], layer, sectionPos);
        }
        java.util.Arrays.sort(fbResolved, java.util.Arrays::compareUnsigned);
        java.util.Arrays.sort(natResolved, java.util.Arrays::compareUnsigned);
        for (int f = 0; f < faceCount; f++) {
            if (!java.util.Arrays.equals(fbResolved[f], natResolved[f])) {
                throw new AssertionError("Resolved bucketed face mismatch at sorted index " + f + " on " + layer + " " + sectionPos);
            }
        }
    }

    private static void extractResolvedFaceRecord(
        long baseAddr,
        int faceBytes,
        int vertStride,
        int quadBytes,
        int uniqueQuads,
        int faceIndex,
        byte[] dst,
        ChunkSectionLayer layer,
        SectionPos sectionPos
    ) {
        long o = (long) faceIndex * PulledFormats.TERRAIN_FACE_SIZE;
        for (int i = 0; i < 4; i++) {
            dst[i] = MemoryUtil.memGetByte(baseAddr + o + i);
        }
        for (int i = 0; i < 15; i++) {
            dst[4 + i] = MemoryUtil.memGetByte(baseAddr + o + 5L + i);
        }
        int quadIdx = MemoryUtil.memGetInt(baseAddr + o + 20L);
        if (quadIdx < 0 || quadIdx >= uniqueQuads) {
            throw new AssertionError(
                "Out-of-range bakedQuadIndex " + quadIdx + " (unique=" + uniqueQuads + ") on " + layer + " " + sectionPos
            );
        }
        long qBase = baseAddr + faceBytes + (long) quadIdx * quadBytes;
        int out = 19;
        for (int corner = 0; corner < 4; corner++) {
            long cAddr = qBase + (long) corner * vertStride;
            for (int b = 0; b < 24; b++) {
                dst[out++] = MemoryUtil.memGetByte(cAddr + b);
            }
        }
    }

    private static long extractVisibilityMask(VisibilitySet set) {
        long mask = 0L;
        for (Direction d1 : DIRECTIONS) {
            for (Direction d2 : DIRECTIONS) {
                if (set.visibilityBetween(d1, d2)) {
                    mask |= (1L << (d1.ordinal() + d2.ordinal() * 6));
                }
            }
        }
        return mask;
    }

    private static PassOutcome executeSectionCompilePass(
        WorldCompileBenchFixture fixture,
        SectionBufferBuilderPack pack,
        ModuleRegistry registry,
        boolean fallbackJava
    ) {
        registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, fallbackJava);
        long checksum = 0x9E3779B97F4A7C15L;
        long t0 = System.nanoTime();

        List<CapturedSectionTarget> targets = fixture.sections;
        int targetCount = targets.size();

        for (int rep = 0; rep < SECTION_COMPILE_REPEATS_PER_PASS; rep++) {
            for (int i = 0; i < targetCount; i++) {
                CapturedSectionTarget target = targets.get(i);
                pack.clearAll();
                SectionCompiler.Results res = fixture.compiler.compile(
                    target.sectionPos,
                    target.region,
                    target.sorting,
                    pack
                );
                try {
                    long visMask = extractVisibilityMask(res.visibilitySet);
                    checksum = Long.rotateLeft(checksum ^ visMask, 11) * 0xBF58476D1CE4E5B9L;
                    checksum ^= ((long) res.blockEntities.size() * 0x94D049BB133111EBL);

                    for (ChunkSectionLayer layer : LAYERS) {
                        MeshData mesh = res.renderedLayers.get(layer);
                        if (mesh == null) {
                            continue;
                        }
                        int vCount = mesh.drawState().vertexCount();
                        int faceCount = vCount >>> 2;
                        ByteBuffer vb = mesh.vertexBuffer();
                        long addr = MemoryUtil.memAddress(vb);
                        checksum = Long.rotateLeft(checksum ^ vCount ^ vb.remaining(), 7) + 0x9E3779B97F4A7C15L;

                        if (faceCount > 0) {
                            long faceSum = 0L;
                            long faceXor = 0L;
                            for (int f = 0; f < faceCount; f++) {
                                long fOff = (long) f * PulledFormats.TERRAIN_FACE_SIZE;
                                long wPos = Integer.toUnsignedLong(MemoryUtil.memGetInt(addr + fOff));
                                long wRgb = Byte.toUnsignedLong(MemoryUtil.memGetByte(addr + fOff + 5L))
                                    | (Byte.toUnsignedLong(MemoryUtil.memGetByte(addr + fOff + 6L)) << 8)
                                    | (Byte.toUnsignedLong(MemoryUtil.memGetByte(addr + fOff + 7L)) << 16);
                                long wBrt = Integer.toUnsignedLong(MemoryUtil.memGetInt(addr + fOff + 8L));
                                long wLgt = MemoryUtil.memGetLong(addr + fOff + 12L);
                                long h = (wPos ^ (wRgb << 24) ^ (wBrt << 32) ^ Long.rotateLeft(wLgt, 17)) * 0xBF58476D1CE4E5B9L;
                                h = (h ^ (h >>> 30)) * 0x94D049BB133111EBL;
                                h ^= (h >>> 31);
                                faceSum += h;
                                faceXor ^= h;
                            }
                            checksum = Long.rotateLeft(checksum ^ faceSum, 9) ^ faceXor;
                        }

                        ByteBuffer ib = mesh.indexBuffer();
                        if (ib != null && ib.remaining() >= 8) {
                            long iAddr = MemoryUtil.memAddress(ib);
                            long firstWord = MemoryUtil.memGetLong(iAddr);
                            long lastWord = MemoryUtil.memGetLong(iAddr + ib.remaining() - 8);
                            checksum = Long.rotateLeft(checksum ^ firstWord, 5) ^ lastWord;
                        }
                    }
                } finally {
                    res.release();
                }
            }
        }

        long elapsedNs = System.nanoTime() - t0;
        return new PassOutcome((double) elapsedNs / 1_000_000.0, checksum);
    }

    private static int rebuildAllSectionsAndAwait(Context context, int settleTicks) throws Exception {
        context.runOnServer(mcServer -> {
            ServerLevel overworld = mcServer.overworld();
            overworld.dimensionType().defaultClock().ifPresent(clock -> {
                mcServer.clockManager().setPaused(clock, true);
                mcServer.clockManager().setTotalTicks(clock, 6000L);
            });
            overworld.setRainLevel(0.0f);
            overworld.setThunderLevel(0.0f);
        });
        context.syncPackets();
        context.runOnClient(mc -> {
            DeterministicClientScene.configureClientOptions(mc);
            mc.levelExtractor.allChanged();
        });
        context.waitTicks(2);

        int prevVisibleCount = -1;
        int stableTicks = 0;
        for (int poll = 0; poll < MAX_REBUILD_POLL_TICKS; poll++) {
            context.waitTick();
            int readyVisibleCount = context.computeOnClient(mc -> {
                if (mc.level == null) {
                    return -1;
                }
                SectionRenderDispatcher dispatcher = mc.levelRenderer.sectionRenderDispatcher();
                if (dispatcher == null || !dispatcher.isQueueEmpty() || !mc.levelRenderer.hasRenderedAllSections()) {
                    return -1;
                }
                var visible = mc.levelRenderer.visibleSections();
                if (visible.isEmpty()) {
                    return -1;
                }
                for (int i = 0; i < visible.size(); i++) {
                    SectionRenderDispatcher.RenderSection rs = visible.get(i);
                    if (rs.getSectionMesh() == CompiledSectionMesh.UNCOMPILED
                        || rs.hasCompileTaskScheduled()
                        || rs.transparencyResortingScheduled()) {
                        return -1;
                    }
                }
                return visible.size();
            });

            if (readyVisibleCount > 0 && readyVisibleCount == prevVisibleCount) {
                stableTicks++;
                if (stableTicks >= STABLE_TICKS_REQUIRED) {
                    break;
                }
            } else {
                prevVisibleCount = readyVisibleCount;
                stableTicks = readyVisibleCount > 0 ? 1 : 0;
            }

            if (poll == MAX_REBUILD_POLL_TICKS - 1) {
                throw new AssertionError("Timed out awaiting chunk section rebuild convergence");
            }
        }

        if (settleTicks > 0) {
            context.waitTicks(settleTicks);
        }
        return prevVisibleCount;
    }

    private static void writeAtomically(Path target, String content) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private static double median(double[] values) {
        double[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        return copy[copy.length / 2];
    }

    private static double min(double[] values) {
        double best = values[0];
        for (int i = 1; i < values.length; i++) {
            if (values[i] < best) {
                best = values[i];
            }
        }
        return best;
    }

    private static double max(double[] values) {
        double best = values[0];
        for (int i = 1; i < values.length; i++) {
            if (values[i] > best) {
                best = values[i];
            }
        }
        return best;
    }

    private static double round4(double v) {
        return Math.round(v * 10_000.0) / 10_000.0;
    }

    private static String formatDouble(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static String formatArray(double[] values) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(formatDouble(round4(values[i])));
        }
        sb.append("]");
        return sb.toString();
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
