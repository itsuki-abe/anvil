package dev.itsuki.anvil.client.chunkrender;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PulledFormats;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.IndexType;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import dev.itsuki.anvil.spatial.v2.SpatialV2Native;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryUtil;

class ChunkRenderFfmParityTest {
    private static final Direction[] DIRECTIONS = Direction.values();

    private static int visIndex(int x, int y, int z) {
        return (x & 15) | ((z & 15) << 4) | ((y & 15) << 8);
    }

    private static void markVoxel(VisGraph vanilla, long[] words, int x, int y, int z) {
        vanilla.setOpaque(new BlockPos(x, y, z));
        int idx = visIndex(x, y, z);
        words[idx >>> 6] |= (1L << (idx & 63));
    }

    private static long extractVanillaVisibilityMask36(VisibilitySet set) {
        long mask = 0L;
        for (Direction d1 : DIRECTIONS) {
            for (Direction d2 : DIRECTIONS) {
                if (set.visibilityBetween(d1, d2)) {
                    int bit = d1.ordinal() + d2.ordinal() * 6;
                    mask |= (1L << bit);
                }
            }
        }
        return mask;
    }

    private static byte[] buildVanillaIndexBytes(
        CompactVectorArray centroids,
        IndexType indexType,
        VertexSorting sorting
    ) {
        MeshData.SortState state = new MeshData.SortState(centroids, indexType);
        try (ByteBufferBuilder builder = new ByteBufferBuilder(Math.max(256, centroids.size() * 6 * indexType.bytes))) {
            try (ByteBufferBuilder.Result res = state.buildSortedIndexBuffer(builder, sorting)) {
                if (res == null) {
                    return new byte[0];
                }
                ByteBuffer bb = res.byteBuffer();
                byte[] out = new byte[bb.remaining()];
                bb.duplicate().get(out);
                return out;
            }
        }
    }

    @Test
    void visGraphBitboardFloodFillMatchesVanillaAcrossAllTopologiesAndFaultModes(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, ChunkRenderFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        ChunkRenderNative bindings = ChunkRenderNative.bind(loaded.lookup());
        assertEquals(AnvilLayouts.ANVIL_ABI_VERSION, bindings.abiVersion());

        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        assertEquals(0L, scratch.opaqueWordsSegment().address() & 63L);
        assertEquals(0L, scratch.visGraphConfigSegment().address() & 63L);
        assertEquals(0L, scratch.visibilityMaskSegment().address() & 63L);
        assertEquals(0L, scratch.statsSegment().address() & 63L);

        {
            VisGraph empty = new VisGraph();
            long[] words = new long[64];
            long exp = extractVanillaVisibilityMask36(empty.resolve());
            long act = AnvilChunkRenderBridge.resolveVisGraphMaskBoundOrThrow(
                bindings,
                words,
                ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
            );
            assertEquals(ChunkRenderLayouts.FULL_VISIBILITY_MASK, exp);
            assertEquals(exp, act);
        }

        for (int targetCount : new int[]{1, 127, 255, 256, 257, 4095, 4096}) {
            VisGraph vg = new VisGraph();
            long[] words = new long[64];
            int placed = 0;
            outer:
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (placed >= targetCount) {
                            break outer;
                        }
                        markVoxel(vg, words, x, y, z);
                        placed++;
                    }
                }
            }
            long exp = extractVanillaVisibilityMask36(vg.resolve());
            long act = AnvilChunkRenderBridge.resolveVisGraphMaskBoundOrThrow(
                bindings,
                words,
                ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
            );
            assertEquals(exp, act, "Threshold mismatch at count=" + targetCount);
        }

        {
            VisGraph pinhole = new VisGraph();
            long[] words = new long[64];
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        boolean tunnel = (y == 7 && z == 9);
                        if (!tunnel) {
                            markVoxel(pinhole, words, x, y, z);
                        }
                    }
                }
            }
            long exp = extractVanillaVisibilityMask36(pinhole.resolve());
            long act = AnvilChunkRenderBridge.resolveVisGraphMaskBoundOrThrow(
                bindings,
                words,
                ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
            );
            assertEquals(exp, act);
            int west = Direction.WEST.ordinal();
            int east = Direction.EAST.ordinal();
            long expectedTunnel = (1L << (west + west * 6))
                | (1L << (east + east * 6))
                | (1L << (west + east * 6))
                | (1L << (east + west * 6));
            assertEquals(expectedTunnel, act);

            long faulted = AnvilChunkRenderBridge.resolveVisGraphMaskBoundOrThrow(
                bindings,
                words,
                ChunkRenderLayouts.ANVIL_CHUNK_FAULT_CLEAR_VISGRAPH
            );
            assertEquals(0L, faulted);
            assertNotEquals(exp, faulted);
        }

        {
            VisGraph checker = new VisGraph();
            long[] words = new long[64];
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (((x + y + z) & 1) == 0) {
                            markVoxel(checker, words, x, y, z);
                        }
                    }
                }
            }
            long exp = extractVanillaVisibilityMask36(checker.resolve());
            long act = AnvilChunkRenderBridge.resolveVisGraphMaskBoundOrThrow(
                bindings,
                words,
                ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
            );
            assertEquals(exp, act);
        }

        {
            VisGraph maze = new VisGraph();
            long[] words = new long[64];
            boolean[][][] air = new boolean[16][16][16];
            int cx = 0;
            int cy = 2;
            int cz = 3;
            while (cx < 15) {
                air[cx][cy][cz] = true;
                cx++;
            }
            while (cy < 14) {
                air[14][cy][cz] = true;
                cy++;
            }
            while (cz < 16) {
                air[14][13][cz] = true;
                cz++;
            }
            air[5][0][5] = true;
            air[5][1][5] = true;

            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (!air[x][y][z]) {
                            markVoxel(maze, words, x, y, z);
                        }
                    }
                }
            }
            long exp = extractVanillaVisibilityMask36(maze.resolve());
            long act = AnvilChunkRenderBridge.resolveVisGraphMaskBoundOrThrow(
                bindings,
                words,
                ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
            );
            assertEquals(exp, act);
        }

        Random rng = new Random(0x2604_A11CE_01L);
        double[] densities = new double[]{0.07, 0.15, 0.35, 0.55, 0.72, 0.88, 0.96};
        for (double density : densities) {
            for (int trial = 0; trial < 20; trial++) {
                VisGraph vg = new VisGraph();
                long[] words = new long[64];
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            if (rng.nextDouble() < density) {
                                markVoxel(vg, words, x, y, z);
                            }
                        }
                    }
                }
                long exp = extractVanillaVisibilityMask36(vg.resolve());
                long act = AnvilChunkRenderBridge.resolveVisGraphMaskBoundOrThrow(
                    bindings,
                    words,
                    ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
                );
                assertEquals(exp, act, "Mismatch at density=" + density + " trial=" + trial);
            }
        }

        assertEquals(
            AnvilLayouts.ANVIL_ERR_INVALID_ARG,
            bindings.visgraphResolveRaw(
                MemorySegment.NULL,
                scratch.visGraphConfigSegment(),
                scratch.visibilityMaskSegment(),
                MemorySegment.NULL
            )
        );
        AnvilChunkRenderBridge.writeVisGraphConfig(scratch.visGraphConfigSegment(), 99, 0);
        assertEquals(
            AnvilLayouts.ANVIL_ERR_INVALID_ARG,
            bindings.visgraphResolveRaw(
                scratch.opaqueWordsSegment(),
                scratch.visGraphConfigSegment(),
                scratch.visibilityMaskSegment(),
                MemorySegment.NULL
            )
        );
    }

    @Test
    void pulledCentroidDecodeAndStableQuadSortMatchVanillaAtZeroDiffAcrossSimdAndEdgeCases(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, ChunkRenderFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        ChunkRenderNative bindings = ChunkRenderNative.bind(loaded.lookup());
        SpatialV2Native simdCtl = SpatialV2Native.bind(loaded.lookup());

        int faceStride = ChunkSectionLayer.TRANSLUCENT.vertexBufferFaceSize();
        int bakedStride = ChunkSectionLayer.TRANSLUCENT.vertexBufferBakedFaceSize();
        assertEquals(PulledFormats.TERRAIN_FACE_SIZE, faceStride);
        assertEquals(PulledFormats.TERRAIN_BAKED_QUAD_SIZE, bakedStride);

        Random rng = new Random(0x2604_5047_BEEFL);
        for (int quadCount : new int[]{1, 7, 32, 65, 257, 1024}) {
            int uniqueBaked = Math.max(1, quadCount / 3);
            int prefixPad = 64;
            int totalBytes = prefixPad + quadCount * faceStride + uniqueBaked * bakedStride;
            ByteBuffer backing = ByteBuffer.allocateDirect(totalBytes);
            backing.position(prefixPad);
            ByteBuffer raw = backing.slice().order(ByteOrder.nativeOrder());

            long baseAddr = MemoryUtil.memAddress(raw);
            for (int q = 0; q < quadCount; q++) {
                int bx = rng.nextInt(256);
                int by = rng.nextInt(256);
                int bz = rng.nextInt(256);
                int packedPos = bx | (by << 8) | (bz << 16);
                int bakedIdx = rng.nextInt(uniqueBaked);
                long faceAddr = baseAddr + (long) q * faceStride;
                MemoryUtil.memPutInt(faceAddr, packedPos);
                MemoryUtil.memPutInt(faceAddr + 20L, bakedIdx);
            }

            int vertStride = bakedStride / 4;
            long bakedBaseAddr = baseAddr + (long) quadCount * faceStride;
            for (int b = 0; b < uniqueBaked; b++) {
                long bAddr = bakedBaseAddr + (long) b * bakedStride;
                for (int v = 0; v < 4; v++) {
                    long vAddr = bAddr + (long) v * vertStride;
                    MemoryUtil.memPutFloat(vAddr, (rng.nextFloat() - 0.25f) * 3.0f);
                    MemoryUtil.memPutFloat(vAddr + 4L, (rng.nextFloat() - 0.25f) * 3.0f);
                    MemoryUtil.memPutFloat(vAddr + 8L, (rng.nextFloat() - 0.25f) * 3.0f);
                }
            }

            CompactVectorArray vanillaCentroids = new CompactVectorArray(quadCount);
            MeshData.decodeQuadCentroidsFromPerFaceData(
                raw,
                quadCount * 4,
                ChunkSectionLayer.TRANSLUCENT,
                vanillaCentroids,
                0
            );

            float[] nativeCentroids = new float[quadCount * 3];
            AnvilChunkRenderBridge.decodePulledCentroidsBoundOrThrow(
                bindings,
                raw,
                quadCount * 4,
                faceStride,
                bakedStride,
                nativeCentroids,
                0
            );

            for (int q = 0; q < quadCount; q++) {
                assertEquals(
                    Float.floatToRawIntBits(vanillaCentroids.getX(q)),
                    Float.floatToRawIntBits(nativeCentroids[q * 3]),
                    "Centroid X mismatch at q=" + q
                );
                assertEquals(
                    Float.floatToRawIntBits(vanillaCentroids.getY(q)),
                    Float.floatToRawIntBits(nativeCentroids[q * 3 + 1]),
                    "Centroid Y mismatch at q=" + q
                );
                assertEquals(
                    Float.floatToRawIntBits(vanillaCentroids.getZ(q)),
                    Float.floatToRawIntBits(nativeCentroids[q * 3 + 2]),
                    "Centroid Z mismatch at q=" + q
                );
            }
        }

        int hwSimd = simdCtl.hardwareSimdLevel();
        List<Integer> simdOverrides = new ArrayList<>();
        simdOverrides.add(1);
        if (hwSimd == 1) {
            simdOverrides.add(2);
        }
        simdOverrides.add(0);

        try {
            for (int overrideMode : simdOverrides) {
                assertEquals(AnvilLayouts.ANVIL_OK, simdCtl.setSimdOverrideRaw(overrideMode));

                for (int quadCount : new int[]{0, 1, 8, 15, 64, 65, 255, 1024, 17000}) {
                    IndexType idxType = quadCount * 4 > 65535 ? IndexType.INT : IndexType.SHORT;
                    CompactVectorArray cva = new CompactVectorArray(quadCount);
                    float[] flat = new float[quadCount * 3];
                    for (int q = 0; q < quadCount; q++) {
                        float x;
                        float y;
                        float z;
                        int mod = q % 16;
                        if (mod == 0) {
                            x = 4.0f;
                            y = 4.0f;
                            z = 4.0f;
                        } else if (mod == 1) {
                            x = 4.0f;
                            y = 4.0f;
                            z = 4.0f;
                        } else if (mod == 2) {
                            x = 1.0f;
                            y = 2.0f;
                            z = 0.0f;
                        } else if (mod == 3) {
                            x = 1.0f;
                            y = 2.0f;
                            z = -0.0f;
                        } else if (mod == 4) {
                            x = Float.NaN;
                            y = 1.0f;
                            z = 1.0f;
                        } else if (mod == 5) {
                            x = Float.intBitsToFloat(0xFFC01234);
                            y = 2.0f;
                            z = Float.NaN;
                        } else {
                            x = (rng.nextFloat() - 0.5f) * 32.0f;
                            y = (rng.nextFloat() - 0.5f) * 32.0f;
                            z = (rng.nextFloat() - 0.5f) * 32.0f;
                        }
                        cva.set(q, x, y, z);
                        flat[q * 3] = x;
                        flat[q * 3 + 1] = y;
                        flat[q * 3 + 2] = z;
                    }

                    float ox = 8.25f;
                    float oy = -1.75f;
                    float oz = 12.125f;
                    byte[] expDist = buildVanillaIndexBytes(cva, idxType, VertexSorting.byDistance(ox, oy, oz));
                    byte[] actDist = AnvilChunkRenderBridge.sortTranslucentQuadsBoundOrThrow(
                        bindings,
                        flat,
                        quadCount,
                        ChunkRenderLayouts.ANVIL_SORT_DISTANCE_SQ,
                        ox,
                        oy,
                        oz,
                        idxType,
                        ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
                    );
                    assertArrayEquals(expDist, actDist, "Distance sort mismatch at N=" + quadCount + " simd=" + overrideMode);

                    byte[] expOrtho = buildVanillaIndexBytes(cva, idxType, VertexSorting.ORTHOGRAPHIC_Z);
                    byte[] actOrtho = AnvilChunkRenderBridge.sortTranslucentQuadsBoundOrThrow(
                        bindings,
                        flat,
                        quadCount,
                        ChunkRenderLayouts.ANVIL_SORT_ORTHOGRAPHIC_Z,
                        0.0f,
                        0.0f,
                        0.0f,
                        idxType,
                        ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
                    );
                    assertArrayEquals(expOrtho, actOrtho, "Ortho sort mismatch at N=" + quadCount + " simd=" + overrideMode);

                    if (quadCount == 255) {
                        byte[] expInt = buildVanillaIndexBytes(cva, IndexType.INT, VertexSorting.byDistance(ox, oy, oz));
                        byte[] actInt = AnvilChunkRenderBridge.sortTranslucentQuadsBoundOrThrow(
                            bindings,
                            flat,
                            quadCount,
                            ChunkRenderLayouts.ANVIL_SORT_DISTANCE_SQ,
                            ox,
                            oy,
                            oz,
                            IndexType.INT,
                            ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
                        );
                        assertArrayEquals(expInt, actInt);

                        byte[] inverted = AnvilChunkRenderBridge.sortTranslucentQuadsBoundOrThrow(
                            bindings,
                            flat,
                            quadCount,
                            ChunkRenderLayouts.ANVIL_SORT_DISTANCE_SQ,
                            ox,
                            oy,
                            oz,
                            IndexType.INT,
                            ChunkRenderLayouts.ANVIL_CHUNK_FAULT_INVERT_SORT_ORDER
                        );
                        assertEquals(expInt.length, inverted.length);
                        int diffBytes = 0;
                        for (int i = 0; i < expInt.length; i++) {
                            if (expInt[i] != inverted[i]) {
                                diffBytes++;
                            }
                        }
                        assertTrue(diffBytes > 0, "Expected ANVIL_CHUNK_FAULT_INVERT_SORT_ORDER to alter output");
                    }
                }
            }
        } finally {
            simdCtl.setSimdOverrideRaw(0);
        }
    }

    @Test
    void multiThreadedConcurrentExecutionMaintainsThreadLocalScratchAndExactStats(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, ChunkRenderFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        ChunkRenderNative bindings = ChunkRenderNative.bind(loaded.lookup());

        AnvilChunkRenderBridge.resetRecordedStats();
        AnvilChunkRenderBridge.setRecordStats(true);

        int threads = 8;
        int tasks = 64;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<CompletableFuture<Long>> futures = new ArrayList<>(tasks);
            for (int t = 0; t < tasks; t++) {
                final int taskId = t;
                futures.add(CompletableFuture.supplyAsync(() -> {
                    Random r = new Random(0x2604_7700L + taskId);
                    VisGraph vg = new VisGraph();
                    long[] words = new long[64];
                    for (int i = 0; i < 900; i++) {
                        markVoxel(vg, words, r.nextInt(16), r.nextInt(16), r.nextInt(16));
                    }
                    long expVis = extractVanillaVisibilityMask36(vg.resolve());
                    long actVis = AnvilChunkRenderBridge.resolveVisGraphMaskBoundOrThrow(
                        bindings,
                        words,
                        ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
                    );
                    assertEquals(expVis, actVis);

                    int quads = 120 + (taskId % 90);
                    CompactVectorArray cva = new CompactVectorArray(quads);
                    float[] flat = new float[quads * 3];
                    for (int q = 0; q < quads; q++) {
                        float x = r.nextFloat() * 16.0f;
                        float y = r.nextFloat() * 16.0f;
                        float z = r.nextFloat() * 16.0f;
                        cva.set(q, x, y, z);
                        flat[q * 3] = x;
                        flat[q * 3 + 1] = y;
                        flat[q * 3 + 2] = z;
                    }
                    byte[] expIdx = buildVanillaIndexBytes(cva, IndexType.SHORT, VertexSorting.byDistance(8.0f, 8.0f, 8.0f));
                    byte[] actIdx = AnvilChunkRenderBridge.sortTranslucentQuadsBoundOrThrow(
                        bindings,
                        flat,
                        quads,
                        ChunkRenderLayouts.ANVIL_SORT_DISTANCE_SQ,
                        8.0f,
                        8.0f,
                        8.0f,
                        IndexType.SHORT,
                        ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
                    );
                    assertArrayEquals(expIdx, actIdx);
                    return (long) quads;
                }, pool));
            }

            long totalQuads = 0L;
            for (CompletableFuture<Long> f : futures) {
                totalQuads += f.join();
            }

            ChunkRenderStatsSnapshot stats = AnvilChunkRenderBridge.snapshotRecordedStats();
            assertEquals(tasks, stats.visgraphsResolved());
            assertTrue(stats.bfsVoxelsVisited() > 0L);
            assertEquals(tasks, stats.sortBatchesExecuted());
            assertEquals(totalQuads, stats.quadsSorted());
        } finally {
            AnvilChunkRenderBridge.setRecordStats(false);
            AnvilChunkRenderBridge.resetRecordedStats();
            pool.shutdownNow();
        }
    }
}
