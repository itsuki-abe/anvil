package dev.itsuki.anvil.client.chunkrender;

import dev.itsuki.anvil.AnvilStrictParity;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.IndexType;
import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.BitSet;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import org.joml.Runtime;

public final class AnvilChunkRenderBridge {
    private static final int DEFAULT_SORT_FLAGS = Runtime.HAS_Math_fma
        ? ChunkRenderLayouts.ANVIL_SORT_FLAG_USE_FMA
        : 0;

    private static volatile boolean recordStats;
    private static volatile int faultModeOverride = ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE;
    private static volatile int meshFaultModeOverride = ChunkRenderLayouts.ANVIL_MESH_FAULT_NONE;

    private static final LongAdder VISGRAPHS_RESOLVED = new LongAdder();
    private static final LongAdder BFS_VOXELS_VISITED = new LongAdder();
    private static final LongAdder SORT_BATCHES_EXECUTED = new LongAdder();
    private static final LongAdder QUADS_SORTED = new LongAdder();

    private static final LongAdder SECTIONS_COMPILED = new LongAdder();
    private static final LongAdder QUADS_INPUT = new LongAdder();
    private static final LongAdder QUADS_CULLED = new LongAdder();
    private static final LongAdder QUADS_EMITTED = new LongAdder();
    private static final LongAdder AO_QUADS_LIT = new LongAdder();
    private static final LongAdder MESH_SIMD_BATCHES = new LongAdder();

    private AnvilChunkRenderBridge() {}

    public static void setRecordStats(boolean enabled) {
        recordStats = enabled;
    }

    static boolean isRecordStatsEnabled() {
        return recordStats;
    }

    public static void resetRecordedStats() {
        VISGRAPHS_RESOLVED.reset();
        BFS_VOXELS_VISITED.reset();
        SORT_BATCHES_EXECUTED.reset();
        QUADS_SORTED.reset();
        SECTIONS_COMPILED.reset();
        QUADS_INPUT.reset();
        QUADS_CULLED.reset();
        QUADS_EMITTED.reset();
        AO_QUADS_LIT.reset();
        MESH_SIMD_BATCHES.reset();
    }

    public static ChunkRenderStatsSnapshot snapshotRecordedStats() {
        return new ChunkRenderStatsSnapshot(
            VISGRAPHS_RESOLVED.sum(),
            BFS_VOXELS_VISITED.sum(),
            SORT_BATCHES_EXECUTED.sum(),
            QUADS_SORTED.sum()
        );
    }

    public static TerrainMesherStatsSnapshot snapshotRecordedMesherStats() {
        return new TerrainMesherStatsSnapshot(
            SECTIONS_COMPILED.sum(),
            QUADS_INPUT.sum(),
            QUADS_CULLED.sum(),
            QUADS_EMITTED.sum(),
            AO_QUADS_LIT.sum(),
            MESH_SIMD_BATCHES.sum()
        );
    }

    public static void setFaultModeOverride(int faultMode) {
        faultModeOverride = faultMode;
    }

    public static void setMeshFaultModeOverride(int faultMode) {
        meshFaultModeOverride = faultMode;
    }

    public static boolean isStrictParity() {
        return AnvilStrictParity.isEnabled();
    }

    static int meshFaultModeOverride() {
        return meshFaultModeOverride;
    }

    static void recordMesherStatsFromSegment(MemorySegment statsSeg) {
        SECTIONS_COMPILED.add(statsSeg.get(ValueLayout.JAVA_LONG, 0L));
        QUADS_INPUT.add(statsSeg.get(ValueLayout.JAVA_LONG, 8L));
        QUADS_CULLED.add(statsSeg.get(ValueLayout.JAVA_LONG, 16L));
        QUADS_EMITTED.add(statsSeg.get(ValueLayout.JAVA_LONG, 24L));
        AO_QUADS_LIT.add(statsSeg.get(ValueLayout.JAVA_LONG, 32L));
        MESH_SIMD_BATCHES.add(statsSeg.get(ValueLayout.JAVA_LONG, 40L));
    }

    public static void writeVisGraphConfig(MemorySegment cfgSeg, int faultMode, int flags) {
        cfgSeg.set(ValueLayout.JAVA_INT, 0L, faultMode);
        cfgSeg.set(ValueLayout.JAVA_INT, 4L, flags);
    }

    private static void writeQuadSortConfig(
        MemorySegment cfgSeg,
        int quadCount,
        int sortMode,
        float originX,
        float originY,
        float originZ,
        int indexBytes,
        int faultMode,
        int flags
    ) {
        cfgSeg.set(ValueLayout.JAVA_INT, 0L, quadCount);
        cfgSeg.set(ValueLayout.JAVA_INT, 4L, sortMode);
        cfgSeg.set(ValueLayout.JAVA_INT, 8L, Float.floatToRawIntBits(originX));
        cfgSeg.set(ValueLayout.JAVA_INT, 12L, Float.floatToRawIntBits(originY));
        cfgSeg.set(ValueLayout.JAVA_INT, 16L, Float.floatToRawIntBits(originZ));
        cfgSeg.set(ValueLayout.JAVA_INT, 20L, indexBytes);
        cfgSeg.set(ValueLayout.JAVA_INT, 24L, faultMode);
        cfgSeg.set(ValueLayout.JAVA_INT, 28L, flags);
    }

    public static VisibilitySet materializeVisibilitySet(long mask, BitSet targetBitSet, VisibilitySet targetSet) {
        long clamped = mask & ChunkRenderLayouts.FULL_VISIBILITY_MASK;
        if (clamped == ChunkRenderLayouts.FULL_VISIBILITY_MASK) {
            targetSet.setAll(true);
            return targetSet;
        }
        long rem = clamped;
        while (rem != 0L) {
            int bit = Long.numberOfTrailingZeros(rem);
            targetBitSet.set(bit);
            rem &= (rem - 1L);
        }
        return targetSet;
    }

    public static long resolveVisGraphMaskBoundOrThrow(
        ChunkRenderNative bindings,
        long[] words64,
        int faultMode
    ) {
        if (words64 == null || words64.length < ChunkRenderLayouts.VISGRAPH_WORD_COUNT) {
            throw new IllegalArgumentException("words64 must contain 64 longs");
        }
        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        MemorySegment wordsSeg = scratch.opaqueWordsSegment();
        MemorySegment cfgSeg = scratch.visGraphConfigSegment();
        MemorySegment maskSeg = scratch.visibilityMaskSegment();
        MemorySegment statsSeg = scratch.statsSegment();

        MemorySegment.copy(words64, 0, wordsSeg, ValueLayout.JAVA_LONG, 0L, ChunkRenderLayouts.VISGRAPH_WORD_COUNT);
        writeVisGraphConfig(cfgSeg, faultMode, 0);
        maskSeg.set(ValueLayout.JAVA_LONG, 0L, 0L);

        int rc = bindings.visgraphResolveRaw(wordsSeg, cfgSeg, maskSeg, statsSeg);
        if (rc != AnvilLayouts.ANVIL_OK) {
            throw new IllegalStateException("anvil_visgraph_resolve failed with rc=" + rc);
        }
        if (recordStats) {
            recordStatsFromSegment(statsSeg);
        }
        return maskSeg.get(ValueLayout.JAVA_LONG, 0L);
    }

    public static long tryResolveVisGraphMaskRuntime(long[] words64) {
        if (words64 == null || words64.length < ChunkRenderLayouts.VISGRAPH_WORD_COUNT) {
            return -1L;
        }
        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        MemorySegment wordsSeg = scratch.opaqueWordsSegment();
        MemorySegment cfgSeg = scratch.visGraphConfigSegment();
        MemorySegment maskSeg = scratch.visibilityMaskSegment();

        MemorySegment.copy(words64, 0, wordsSeg, ValueLayout.JAVA_LONG, 0L, ChunkRenderLayouts.VISGRAPH_WORD_COUNT);
        writeVisGraphConfig(cfgSeg, faultModeOverride, 0);

        boolean collect = recordStats;
        MemorySegment statsSeg = collect ? scratch.statsSegment() : MemorySegment.NULL;
        int rc = ChunkRenderNative.invokeRuntimeVisgraphResolve(wordsSeg, cfgSeg, maskSeg, statsSeg);
        if (rc != AnvilLayouts.ANVIL_OK) {
            return -1L;
        }
        if (collect) {
            recordStatsFromSegment(statsSeg);
        }
        return maskSeg.get(ValueLayout.JAVA_LONG, 0L) & ChunkRenderLayouts.FULL_VISIBILITY_MASK;
    }

    public static void decodePulledCentroidsBoundOrThrow(
        ChunkRenderNative bindings,
        ByteBuffer sectionBuffer,
        int vertexCount,
        int faceStrideBytes,
        int bakedQuadStrideBytes,
        float[] dstCentroids,
        int startQuadIndex
    ) {
        if (!sectionBuffer.isDirect() || sectionBuffer.order() != ByteOrder.nativeOrder() || sectionBuffer.position() != 0) {
            throw new IllegalArgumentException("Expected direct native-order zero-position ByteBuffer");
        }
        int quadCount = vertexCount / 4;
        if (quadCount < 0 || startQuadIndex < 0 || dstCentroids.length < (startQuadIndex + quadCount) * 3) {
            throw new IllegalArgumentException("Invalid centroid output bounds");
        }
        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        MemorySegment srcSeg = MemorySegment.ofBuffer(sectionBuffer);
        MemorySegment outSeg = scratch.ensureCentroidsFloatCapacity(Math.max(3, quadCount * 3));

        int rc = bindings.decodePulledQuadCentroidsRaw(
            srcSeg,
            sectionBuffer.remaining(),
            quadCount,
            faceStrideBytes,
            bakedQuadStrideBytes,
            outSeg
        );
        if (rc != AnvilLayouts.ANVIL_OK) {
            throw new IllegalStateException("anvil_decode_pulled_quad_centroids failed with rc=" + rc);
        }
        if (quadCount > 0) {
            MemorySegment.copy(outSeg, ValueLayout.JAVA_FLOAT, 0L, dstCentroids, startQuadIndex * 3, quadCount * 3);
        }
    }

    public static boolean tryDecodePulledCentroidsRuntime(
        ByteBuffer sectionBuffer,
        int vertexCount,
        int faceStrideBytes,
        int bakedQuadStrideBytes,
        float[] dstCentroids,
        int startQuadIndex
    ) {
        if (sectionBuffer == null || dstCentroids == null || !sectionBuffer.isDirect()) {
            return false;
        }
        if (sectionBuffer.order() != ByteOrder.nativeOrder() || sectionBuffer.position() != 0) {
            return false;
        }
        int quadCount = vertexCount / 4;
        if (quadCount < 0 || startQuadIndex < 0) {
            return false;
        }
        long endFloat = ((long) startQuadIndex + (long) quadCount) * 3L;
        if (endFloat > dstCentroids.length) {
            return false;
        }
        if (quadCount == 0) {
            return true;
        }

        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        MemorySegment srcSeg = MemorySegment.ofBuffer(sectionBuffer);
        MemorySegment outSeg = scratch.ensureCentroidsFloatCapacity(quadCount * 3);

        int rc = ChunkRenderNative.invokeRuntimeDecodePulledQuadCentroids(
            srcSeg,
            sectionBuffer.remaining(),
            quadCount,
            faceStrideBytes,
            bakedQuadStrideBytes,
            outSeg
        );
        if (rc != AnvilLayouts.ANVIL_OK) {
            return false;
        }
        MemorySegment.copy(outSeg, ValueLayout.JAVA_FLOAT, 0L, dstCentroids, startQuadIndex * 3, quadCount * 3);
        return true;
    }

    public static byte[] sortTranslucentQuadsBoundOrThrow(
        ChunkRenderNative bindings,
        float[] centroids,
        int quadCount,
        int sortMode,
        float originX,
        float originY,
        float originZ,
        IndexType indexType,
        int faultMode
    ) {
        if (centroids == null || centroids.length < quadCount * 3 || quadCount < 0) {
            throw new IllegalArgumentException("Invalid centroids buffer");
        }
        int indexBytes = indexType.bytes;
        int totalIndexBytes = Math.multiplyExact(Math.multiplyExact(quadCount, 6), indexBytes);

        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        MemorySegment centroidsSeg = scratch.ensureCentroidsFloatCapacity(Math.max(3, quadCount * 3));
        if (quadCount > 0) {
            MemorySegment.copy(centroids, 0, centroidsSeg, ValueLayout.JAVA_FLOAT, 0L, quadCount * 3);
        }
        MemorySegment cfgSeg = scratch.quadSortConfigSegment();
        writeQuadSortConfig(
            cfgSeg,
            quadCount,
            sortMode,
            originX,
            originY,
            originZ,
            indexBytes,
            faultMode,
            DEFAULT_SORT_FLAGS
        );

        int scratchU64s = Math.max(2, Math.multiplyExact(quadCount, 2));
        MemorySegment keysSeg = scratch.ensureScratchKeysU64Capacity(scratchU64s);
        MemorySegment outSeg = scratch.ensureIndexBytesCapacity(Math.max(16, totalIndexBytes));
        MemorySegment statsSeg = scratch.statsSegment();

        int rc = bindings.sortTranslucentQuadsRaw(
            centroidsSeg,
            cfgSeg,
            keysSeg,
            scratchU64s,
            outSeg,
            Math.max(16, totalIndexBytes),
            statsSeg
        );
        if (rc != AnvilLayouts.ANVIL_OK) {
            throw new IllegalStateException("anvil_sort_translucent_quads failed with rc=" + rc);
        }
        if (recordStats) {
            recordStatsFromSegment(statsSeg);
        }
        byte[] out = new byte[totalIndexBytes];
        if (totalIndexBytes > 0) {
            MemorySegment.copy(outSeg, ValueLayout.JAVA_BYTE, 0L, out, 0, totalIndexBytes);
        }
        return out;
    }

    public static ByteBufferBuilder.Result tryBuildSortedIndexBufferRuntime(
        float[] centroids,
        IndexType indexType,
        ByteBufferBuilder targetBuffer,
        VertexSorting sorting
    ) {
        if (centroids == null || indexType == null || targetBuffer == null || sorting == null) {
            return null;
        }
        if (centroids.length == 0 || (centroids.length % 3) != 0) {
            return null;
        }
        int sortMode;
        float ox;
        float oy;
        float oz;
        if (sorting == VertexSorting.ORTHOGRAPHIC_Z) {
            sortMode = ChunkRenderLayouts.ANVIL_SORT_ORTHOGRAPHIC_Z;
            ox = 0.0f;
            oy = 0.0f;
            oz = 0.0f;
        } else if (sorting instanceof AnvilKnownVertexSorting known) {
            sortMode = known.anvil$sortMode();
            ox = known.anvil$originX();
            oy = known.anvil$originY();
            oz = known.anvil$originZ();
        } else {
            return null;
        }

        int quadCount = centroids.length / 3;
        int indexBytes = indexType.bytes;
        long totalBytesLong = (long) quadCount * 6L * (long) indexBytes;
        if (totalBytesLong <= 0L || totalBytesLong > Integer.MAX_VALUE) {
            return null;
        }
        int totalIndexBytes = (int) totalBytesLong;

        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        MemorySegment centroidsSeg = scratch.ensureCentroidsFloatCapacity(centroids.length);
        MemorySegment.copy(centroids, 0, centroidsSeg, ValueLayout.JAVA_FLOAT, 0L, centroids.length);

        return finishSortIntoBuilderFromScratch(
            scratch,
            centroidsSeg,
            quadCount,
            sortMode,
            ox,
            oy,
            oz,
            indexBytes,
            totalIndexBytes,
            targetBuffer
        );
    }

    public static ByteBufferBuilder.Result tryFusedDecodeAndSortRuntime(
        ByteBuffer vertexByteBuffer,
        int vertexCount,
        int faceStrideBytes,
        int bakedQuadStrideBytes,
        float[] dstCentroids,
        IndexType indexType,
        ByteBufferBuilder targetBuffer,
        VertexSorting sorting
    ) {
        if (vertexByteBuffer == null || dstCentroids == null || indexType == null || targetBuffer == null || sorting == null) {
            return null;
        }
        if (!vertexByteBuffer.isDirect() || vertexByteBuffer.order() != ByteOrder.nativeOrder() || vertexByteBuffer.position() != 0) {
            return null;
        }
        int quadCount = vertexCount / 4;
        if (quadCount <= 0 || dstCentroids.length != quadCount * 3) {
            return null;
        }
        int sortMode;
        float ox;
        float oy;
        float oz;
        if (sorting == VertexSorting.ORTHOGRAPHIC_Z) {
            sortMode = ChunkRenderLayouts.ANVIL_SORT_ORTHOGRAPHIC_Z;
            ox = 0.0f;
            oy = 0.0f;
            oz = 0.0f;
        } else if (sorting instanceof AnvilKnownVertexSorting known) {
            sortMode = known.anvil$sortMode();
            ox = known.anvil$originX();
            oy = known.anvil$originY();
            oz = known.anvil$originZ();
        } else {
            return null;
        }

        int indexBytes = indexType.bytes;
        long totalBytesLong = (long) quadCount * 6L * (long) indexBytes;
        if (totalBytesLong <= 0L || totalBytesLong > Integer.MAX_VALUE) {
            return null;
        }
        int totalIndexBytes = (int) totalBytesLong;

        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        MemorySegment centroidsSeg = scratch.ensureCentroidsFloatCapacity(quadCount * 3);
        MemorySegment srcSeg = MemorySegment.ofBuffer(vertexByteBuffer);
        int decRc = ChunkRenderNative.invokeRuntimeDecodePulledQuadCentroids(
            srcSeg,
            vertexByteBuffer.remaining(),
            quadCount,
            faceStrideBytes,
            bakedQuadStrideBytes,
            centroidsSeg
        );
        if (decRc != AnvilLayouts.ANVIL_OK) {
            return null;
        }
        MemorySegment.copy(centroidsSeg, ValueLayout.JAVA_FLOAT, 0L, dstCentroids, 0, quadCount * 3);

        return finishSortIntoBuilderFromScratch(
            scratch,
            centroidsSeg,
            quadCount,
            sortMode,
            ox,
            oy,
            oz,
            indexBytes,
            totalIndexBytes,
            targetBuffer
        );
    }

    public static boolean tryWriteSortedIndexBufferRuntime(
        float[] centroids,
        IndexType indexType,
        ByteBuffer dstBuffer,
        VertexSorting sorting
    ) {
        if (centroids == null || indexType == null || dstBuffer == null || sorting == null) {
            return false;
        }
        if (!dstBuffer.isDirect() || dstBuffer.order() != ByteOrder.nativeOrder()) {
            return false;
        }
        if ((centroids.length % 3) != 0) {
            return false;
        }
        int sortMode;
        float ox;
        float oy;
        float oz;
        if (sorting == VertexSorting.ORTHOGRAPHIC_Z) {
            sortMode = ChunkRenderLayouts.ANVIL_SORT_ORTHOGRAPHIC_Z;
            ox = 0.0f;
            oy = 0.0f;
            oz = 0.0f;
        } else if (sorting instanceof AnvilKnownVertexSorting known) {
            sortMode = known.anvil$sortMode();
            ox = known.anvil$originX();
            oy = known.anvil$originY();
            oz = known.anvil$originZ();
        } else {
            return false;
        }

        int quadCount = centroids.length / 3;
        int indexBytes = indexType.bytes;
        long totalBytesLong = (long) quadCount * 6L * (long) indexBytes;
        if (totalBytesLong > dstBuffer.remaining() || totalBytesLong > Integer.MAX_VALUE || (long) quadCount * 2L > Integer.MAX_VALUE) {
            return false;
        }
        int totalIndexBytes = (int) totalBytesLong;
        if (quadCount == 0) {
            return true;
        }

        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        MemorySegment centroidsSeg = scratch.ensureCentroidsFloatCapacity(centroids.length);
        MemorySegment.copy(centroids, 0, centroidsSeg, ValueLayout.JAVA_FLOAT, 0L, centroids.length);

        int scratchU64s = Math.max(2, quadCount * 2);
        MemorySegment keysSeg = scratch.ensureScratchKeysU64Capacity(scratchU64s);
        MemorySegment cfgSeg = scratch.quadSortConfigSegment();
        writeQuadSortConfig(
            cfgSeg,
            quadCount,
            sortMode,
            ox,
            oy,
            oz,
            indexBytes,
            faultModeOverride,
            DEFAULT_SORT_FLAGS
        );

        boolean collect = recordStats;
        MemorySegment statsSeg = collect ? scratch.statsSegment() : MemorySegment.NULL;
        MemorySegment dstSeg = MemorySegment.ofBuffer(dstBuffer);

        int rc = ChunkRenderNative.invokeRuntimeSortTranslucentQuads(
            centroidsSeg,
            cfgSeg,
            keysSeg,
            scratchU64s,
            dstSeg,
            totalIndexBytes,
            statsSeg
        );
        if (rc != AnvilLayouts.ANVIL_OK) {
            return false;
        }
        if (collect) {
            recordStatsFromSegment(statsSeg);
        }
        dstBuffer.position(dstBuffer.position() + totalIndexBytes);
        return true;
    }

    private static ByteBufferBuilder.Result finishSortIntoBuilderFromScratch(
        ChunkRenderScratchPool.ThreadScratch scratch,
        MemorySegment centroidsSeg,
        int quadCount,
        int sortMode,
        float ox,
        float oy,
        float oz,
        int indexBytes,
        int totalIndexBytes,
        ByteBufferBuilder targetBuffer
    ) {
        if (AnvilBootstrap.symbolLookup() == null || (long) quadCount * 2L > Integer.MAX_VALUE) {
            return null;
        }
        if ((indexBytes != 2 && indexBytes != 4)
            || (sortMode != ChunkRenderLayouts.ANVIL_SORT_DISTANCE_SQ
                && sortMode != ChunkRenderLayouts.ANVIL_SORT_ORTHOGRAPHIC_Z)
            || faultModeOverride < ChunkRenderLayouts.ANVIL_CHUNK_FAULT_NONE
            || faultModeOverride > ChunkRenderLayouts.ANVIL_CHUNK_FAULT_INVERT_SORT_ORDER) {
            return null;
        }

        int scratchU64s = Math.max(2, quadCount * 2);
        MemorySegment keysSeg = scratch.ensureScratchKeysU64Capacity(scratchU64s);
        MemorySegment cfgSeg = scratch.quadSortConfigSegment();
        writeQuadSortConfig(
            cfgSeg,
            quadCount,
            sortMode,
            ox,
            oy,
            oz,
            indexBytes,
            faultModeOverride,
            DEFAULT_SORT_FLAGS
        );

        boolean collect = recordStats;
        MemorySegment statsSeg = collect ? scratch.statsSegment() : MemorySegment.NULL;
        long reservedAddr = targetBuffer.reserve(totalIndexBytes);
        int rc = ChunkRenderNative.invokeRuntimeSortTranslucentQuads(
            centroidsSeg,
            cfgSeg,
            keysSeg,
            scratchU64s,
            MemorySegment.ofAddress(reservedAddr),
            totalIndexBytes,
            statsSeg
        );
        if (rc != AnvilLayouts.ANVIL_OK) {
            throw new IllegalStateException("anvil_sort_translucent_quads failed after reserve with rc=" + rc);
        }
        if (collect) {
            recordStatsFromSegment(statsSeg);
        }
        return targetBuffer.build();
    }

    private static void recordStatsFromSegment(MemorySegment statsSeg) {
        VISGRAPHS_RESOLVED.add(statsSeg.get(ValueLayout.JAVA_LONG, 0L));
        BFS_VOXELS_VISITED.add(statsSeg.get(ValueLayout.JAVA_LONG, 8L));
        SORT_BATCHES_EXECUTED.add(statsSeg.get(ValueLayout.JAVA_LONG, 16L));
        QUADS_SORTED.add(statsSeg.get(ValueLayout.JAVA_LONG, 24L));
    }
}
