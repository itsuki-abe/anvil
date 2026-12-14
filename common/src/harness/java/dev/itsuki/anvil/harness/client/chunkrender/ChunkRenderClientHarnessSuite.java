package dev.itsuki.anvil.harness.client.chunkrender;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.IndexType;
import dev.itsuki.anvil.client.chunkrender.AnvilChunkRenderBridge;
import dev.itsuki.anvil.client.chunkrender.ChunkRenderLayouts;
import dev.itsuki.anvil.client.chunkrender.ChunkRenderStatsSnapshot;
import dev.itsuki.anvil.harness.client.ClientSliceSuite;
import dev.itsuki.anvil.harness.client.DeterministicClientScene;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator.ParityMetrics;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ChunkRenderClientHarnessSuite implements ClientSliceSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("ChunkRenderClientHarnessSuite");
    private static final Direction[] DIRECTIONS = Direction.values();

    private static final int WARMUP_PAIRS = 3;
    private static final int MEASURED_PAIRS = 7;

    private static final int VISGRAPH_TEMPLATE_COUNT = 64;
    private static final int VISGRAPH_REPEATS_PER_PASS = 8;
    private static final int MESH_SECTION_COUNT = 32;
    private static final int VIEWPOINTS_PER_PASS = 4;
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
        ParityMetrics invertSortFault;
        ParityMetrics clearVisGraphFault;
        ChunkRenderStatsSnapshot liveCompileStats;
        NativeImage chunkVanillaRef = null;

        AnvilChunkRenderBridge.setFaultModeOverride(ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE);
        AnvilChunkRenderBridge.resetRecordedStats();
        AnvilChunkRenderBridge.setRecordStats(true);

        try {
            registry.setForceFallbackOverride(false);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, true);
            AnvilChunkRenderBridge.resetRecordedStats();
            int fallbackVisibleSections = rebuildAllSectionsAndAwait(context, 4);
            ChunkRenderStatsSnapshot fallbackStats = AnvilChunkRenderBridge.snapshotRecordedStats();
            if (fallbackVisibleSections <= 0) {
                throw new AssertionError("Expected compiled visible sections during Vanilla fallback reference capture");
            }
            if (fallbackStats.visgraphsResolved() != 0L || fallbackStats.sortBatchesExecuted() != 0L) {
                throw new AssertionError("Expected zero native chunkrender calls in fallback mode, got " + fallbackStats);
            }
            chunkVanillaRef = context.captureScreenshot("chunkrender-fallback-java");

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, false);
            AnvilChunkRenderBridge.resetRecordedStats();
            int nativeVisibleSections = rebuildAllSectionsAndAwait(context, 4);
            liveCompileStats = AnvilChunkRenderBridge.snapshotRecordedStats();
            if (nativeVisibleSections != fallbackVisibleSections) {
                throw new AssertionError(
                    "Visible section count mismatch between fallback (" + fallbackVisibleSections
                        + ") and active native (" + nativeVisibleSections + ")"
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
            registry.setForceFallbackOverride(false);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, false);
        }

        BenchFixture fixture = buildBenchFixture();
        double[] fallbackSamples = new double[MEASURED_PAIRS];
        double[] nativeSamples = new double[MEASURED_PAIRS];
        int errorCount = 0;
        boolean checksumMatched = true;

        try (ByteBufferBuilder indexBuilder = new ByteBufferBuilder(262_144)) {
            for (int pair = 0; pair < WARMUP_PAIRS; pair++) {
                boolean reverse = (pair & 1) == 1;
                long fbHash;
                long natHash;
                if (!reverse) {
                    fbHash = executeWorkloadPass(fixture, indexBuilder, registry, true).checksum;
                    natHash = executeWorkloadPass(fixture, indexBuilder, registry, false).checksum;
                } else {
                    natHash = executeWorkloadPass(fixture, indexBuilder, registry, false).checksum;
                    fbHash = executeWorkloadPass(fixture, indexBuilder, registry, true).checksum;
                }
                if (fbHash != natHash) {
                    checksumMatched = false;
                    errorCount++;
                }
            }

            AnvilChunkRenderBridge.resetRecordedStats();
            AnvilChunkRenderBridge.setRecordStats(true);

            for (int pair = 0; pair < MEASURED_PAIRS; pair++) {
                boolean reverse = (pair & 1) == 1;
                PassOutcome fb;
                PassOutcome nat;
                if (!reverse) {
                    fb = executeWorkloadPass(fixture, indexBuilder, registry, true);
                    nat = executeWorkloadPass(fixture, indexBuilder, registry, false);
                } else {
                    nat = executeWorkloadPass(fixture, indexBuilder, registry, false);
                    fb = executeWorkloadPass(fixture, indexBuilder, registry, true);
                }
                fallbackSamples[pair] = fb.elapsedMs;
                nativeSamples[pair] = nat.elapsedMs;
                if (fb.checksum != nat.checksum) {
                    checksumMatched = false;
                    errorCount++;
                }
            }
        } finally {
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, false);
            AnvilChunkRenderBridge.setRecordStats(false);
        }

        ChunkRenderStatsSnapshot benchStats = AnvilChunkRenderBridge.snapshotRecordedStats();
        AnvilChunkRenderBridge.resetRecordedStats();

        if (errorCount != 0 || !checksumMatched) {
            throw new AssertionError(
                "ChunkRender benchmark parity failed: errorCount=" + errorCount + " checksumMatched=" + checksumMatched
            );
        }
        if (benchStats.visgraphsResolved() <= 0L
            || benchStats.bfsVoxelsVisited() <= 0L
            || benchStats.sortBatchesExecuted() <= 0L
            || benchStats.quadsSorted() <= 0L) {
            throw new AssertionError("Expected positive native ChunkRender work counters, got " + benchStats);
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
            + "  \"invert_sort_fault_mse\": " + formatDouble(invertSortFault.mse()) + ",\n"
            + "  \"clear_visgraph_fault_mse\": " + formatDouble(clearVisGraphFault.mse()) + ",\n"
            + "  \"fault_controls_passed\": 2,\n"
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
            + "    \"live_visgraphs_resolved\": " + liveCompileStats.visgraphsResolved() + ",\n"
            + "    \"live_bfs_voxels_visited\": " + liveCompileStats.bfsVoxelsVisited() + ",\n"
            + "    \"live_sort_batches_executed\": " + liveCompileStats.sortBatchesExecuted() + ",\n"
            + "    \"live_quads_sorted\": " + liveCompileStats.quadsSorted() + ",\n"
            + "    \"visgraphs_resolved\": " + benchStats.visgraphsResolved() + ",\n"
            + "    \"bfs_voxels_visited\": " + benchStats.bfsVoxelsVisited() + ",\n"
            + "    \"sort_batches_executed\": " + benchStats.sortBatchesExecuted() + ",\n"
            + "    \"quads_sorted\": " + benchStats.quadsSorted() + ",\n"
            + "    \"pixels_verified\": " + cleanParity.totalPixels() + "\n"
            + "  }\n"
            + "}\n";

        writeAtomically(outPath, json);
        LOGGER.info(
            "Wrote chunkrender report to {} (backend={}, mse={}, invertFaultMse={}, clearVisFaultMse={}, Java {} ms -> Zig {} ms, {}x)",
            outPath.toAbsolutePath(),
            context.activeBackendName(),
            cleanParity.mse(),
            invertSortFault.mse(),
            clearVisGraphFault.mse(),
            formatDouble(fbMedian),
            formatDouble(natMedian),
            formatDouble(ratio)
        );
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

    private record SectionMeshFixture(
        ByteBuffer pulledSectionBuffer,
        int quadCount,
        IndexType indexType
    ) {}

    private record BenchFixture(
        List<BlockPos[]> visGraphOpaqueLists,
        List<SectionMeshFixture> meshSections,
        VertexSorting[] sortings
    ) {}

    private record PassOutcome(double elapsedMs, long checksum) {}

    private static BenchFixture buildBenchFixture() {
        Random rng = new Random(0x2604_C400_BEEFL);
        List<BlockPos[]> visTemplates = new ArrayList<>(VISGRAPH_TEMPLATE_COUNT);

        BlockPos[] posPool = new BlockPos[4096];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    posPool[(y << 8) | (z << 4) | x] = new BlockPos(x, y, z);
                }
            }
        }

        for (int s = 0; s < VISGRAPH_TEMPLATE_COUNT; s++) {
            List<BlockPos> blocks = new ArrayList<>(2048);
            int archetype = s % 4;
            if (archetype == 0) {
                int splitY = 6 + (s % 6);
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            boolean tunnel = (x >= 6 && x <= 9 && z >= 5 && z <= 10);
                            if (y < splitY && !tunnel && rng.nextDouble() < 0.92) {
                                blocks.add(posPool[(y << 8) | (z << 4) | x]);
                            }
                        }
                    }
                }
            } else if (archetype == 1) {
                double density = 0.42 + (s % 5) * 0.08;
                for (int idx = 0; idx < 4096; idx++) {
                    if (rng.nextDouble() < density) {
                        blocks.add(posPool[idx]);
                    }
                }
            } else if (archetype == 2) {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            boolean shaftX = (y >= 4 && y <= 7 && z >= 6 && z <= 9);
                            boolean shaftZ = (y >= 8 && y <= 11 && x >= 5 && x <= 8);
                            boolean riser = (x >= 6 && x <= 8 && z >= 6 && z <= 8);
                            if (!shaftX && !shaftZ && !riser) {
                                blocks.add(posPool[(y << 8) | (z << 4) | x]);
                            }
                        }
                    }
                }
            } else {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            if (((x * 3 + y * 5 + z * 7 + s) % 5) != 0) {
                                blocks.add(posPool[(y << 8) | (z << 4) | x]);
                            }
                        }
                    }
                }
            }
            visTemplates.add(blocks.toArray(BlockPos[]::new));
        }

        int faceStride = ChunkSectionLayer.TRANSLUCENT.vertexBufferFaceSize();
        int bakedStride = ChunkSectionLayer.TRANSLUCENT.vertexBufferBakedFaceSize();
        int vertStride = bakedStride / 4;

        List<SectionMeshFixture> meshes = new ArrayList<>(MESH_SECTION_COUNT);
        for (int m = 0; m < MESH_SECTION_COUNT; m++) {
            int quadCount = 256 + (m % 8) * 96;
            int uniqueBaked = 24;
            int byteSize = quadCount * faceStride + uniqueBaked * bakedStride;
            ByteBuffer buf = ByteBuffer.allocateDirect(byteSize).order(ByteOrder.nativeOrder());
            long baseAddr = MemoryUtil.memAddress(buf);

            for (int q = 0; q < quadCount; q++) {
                int px = 7 + (q % 16) * 15;
                int py = 7 + ((q / 16) % 16) * 15;
                int pz = 7 + ((q * 7 + m) % 16) * 15;
                int packed = (px & 0xFF) | ((py & 0xFF) << 8) | ((pz & 0xFF) << 16);
                long fAddr = baseAddr + (long) q * faceStride;
                MemoryUtil.memPutInt(fAddr, packed);
                MemoryUtil.memPutInt(fAddr + 20L, q % uniqueBaked);
            }

            long bakedBase = baseAddr + (long) quadCount * faceStride;
            for (int b = 0; b < uniqueBaked; b++) {
                long bAddr = bakedBase + (long) b * bakedStride;
                float x0 = (rng.nextFloat()) * 0.25f;
                float y0 = (rng.nextFloat()) * 0.25f;
                float z0 = (rng.nextFloat()) * 0.25f;
                for (int v = 0; v < 4; v++) {
                    long vAddr = bAddr + (long) v * vertStride;
                    float dx = (v == 2 || v == 3) ? 1.0f : 0.0f;
                    float dy = (v == 1 || v == 2) ? 1.0f : 0.0f;
                    float dz = ((b & 1) == 0 && v >= 2) ? 1.0f : 0.0f;
                    MemoryUtil.memPutFloat(vAddr, x0 + dx);
                    MemoryUtil.memPutFloat(vAddr + 4L, y0 + dy);
                    MemoryUtil.memPutFloat(vAddr + 8L, z0 + dz);
                }
            }
            meshes.add(new SectionMeshFixture(buf, quadCount, IndexType.SHORT));
        }

        VertexSorting[] sortings = new VertexSorting[VIEWPOINTS_PER_PASS];
        sortings[0] = VertexSorting.byDistance(8.5f, 2.0f, -4.25f);
        sortings[1] = VertexSorting.byDistance(-3.75f, 14.5f, 19.125f);
        sortings[2] = VertexSorting.byDistance(16.25f, 8.0f, 8.5f);
        sortings[3] = VertexSorting.ORTHOGRAPHIC_Z;

        return new BenchFixture(visTemplates, meshes, sortings);
    }

    private static PassOutcome executeWorkloadPass(
        BenchFixture fixture,
        ByteBufferBuilder indexBuilder,
        ModuleRegistry registry,
        boolean fallbackJava
    ) {
        registry.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, fallbackJava);
        long checksum = 0x9E3779B97F4A7C15L;
        long t0 = System.nanoTime();

        for (int rep = 0; rep < VISGRAPH_REPEATS_PER_PASS; rep++) {
            for (int i = 0; i < fixture.visGraphOpaqueLists.size(); i++) {
                BlockPos[] opaquePositions = fixture.visGraphOpaqueLists.get(i);
                VisGraph vg = new VisGraph();
                for (int p = 0; p < opaquePositions.length; p++) {
                    vg.setOpaque(opaquePositions[p]);
                }
                VisibilitySet set = vg.resolve();
                long mask = 0L;
                for (Direction d1 : DIRECTIONS) {
                    for (Direction d2 : DIRECTIONS) {
                        if (set.visibilityBetween(d1, d2)) {
                            mask |= (1L << (d1.ordinal() + d2.ordinal() * 6));
                        }
                    }
                }
                checksum = Long.rotateLeft(checksum ^ mask, 13) * 0xBF58476D1CE4E5B9L;
            }
        }

        for (int m = 0; m < fixture.meshSections.size(); m++) {
            SectionMeshFixture sec = fixture.meshSections.get(m);
            CompactVectorArray centroids = new CompactVectorArray(sec.quadCount);
            MeshData.decodeQuadCentroidsFromPerFaceData(
                sec.pulledSectionBuffer,
                sec.quadCount * 4,
                ChunkSectionLayer.TRANSLUCENT,
                centroids,
                0
            );
            MeshData.SortState state = new MeshData.SortState(centroids, sec.indexType);
            for (int v = 0; v < fixture.sortings.length; v++) {
                try (ByteBufferBuilder.Result idxRes = state.buildSortedIndexBuffer(indexBuilder, fixture.sortings[v])) {
                    if (idxRes != null) {
                        ByteBuffer bb = idxRes.byteBuffer();
                        long addr = MemoryUtil.memAddress(bb);
                        int rem = bb.remaining();
                        int pos = 0;
                        while (pos + 8 <= rem) {
                            long word = MemoryUtil.memGetLong(addr + pos);
                            checksum = Long.rotateLeft(checksum ^ word, 7) + 0x9E3779B97F4A7C15L;
                            pos += 8;
                        }
                        while (pos < rem) {
                            int b = MemoryUtil.memGetByte(addr + pos) & 0xFF;
                            checksum = Long.rotateLeft(checksum ^ b, 5) + 1L;
                            pos++;
                        }
                    }
                }
            }
        }

        long elapsedNs = System.nanoTime() - t0;
        return new PassOutcome((double) elapsedNs / 1_000_000.0, checksum);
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
