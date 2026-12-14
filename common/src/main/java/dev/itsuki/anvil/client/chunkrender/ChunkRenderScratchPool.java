package dev.itsuki.anvil.client.chunkrender;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

public final class ChunkRenderScratchPool {
    private static final int INITIAL_QUAD_CAPACITY = 4096;
    private static final ThreadLocal<ThreadScratch> LOCAL = ThreadLocal.withInitial(ThreadScratch::new);

    private ChunkRenderScratchPool() {}

    public static ThreadScratch current() {
        return LOCAL.get();
    }

    public static final class ThreadScratch {
        private final MemorySegment opaqueWordsSegment;
        private final MemorySegment visGraphConfigSegment;
        private final MemorySegment visibilityMaskSegment;
        private final MemorySegment quadSortConfigSegment;
        private final MemorySegment statsSegment;

        private MemorySegment centroidsSegment;
        private int centroidsFloatCapacity;

        private MemorySegment scratchKeysSegment;
        private int scratchKeyU64Capacity;

        private MemorySegment indexBytesSegment;
        private int indexByteCapacity;

        private ThreadScratch() {
            Arena auto = Arena.ofAuto();
            long align = ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT;
            this.opaqueWordsSegment = auto.allocate((long) ChunkRenderLayouts.VISGRAPH_WORD_COUNT * Long.BYTES, align);
            this.visGraphConfigSegment = auto.allocate(ChunkRenderLayouts.VISGRAPH_CONFIG_LAYOUT.byteSize(), align);
            this.visibilityMaskSegment = auto.allocate(Long.BYTES, align);
            this.quadSortConfigSegment = auto.allocate(ChunkRenderLayouts.QUAD_SORT_CONFIG_LAYOUT.byteSize(), align);
            this.statsSegment = auto.allocate(ChunkRenderLayouts.CHUNK_RENDER_STATS_LAYOUT.byteSize(), align);

            this.centroidsFloatCapacity = INITIAL_QUAD_CAPACITY * 3;
            this.centroidsSegment = auto.allocate((long) this.centroidsFloatCapacity * Float.BYTES, align);

            this.scratchKeyU64Capacity = INITIAL_QUAD_CAPACITY * 2;
            this.scratchKeysSegment = auto.allocate((long) this.scratchKeyU64Capacity * Long.BYTES, align);

            this.indexByteCapacity = INITIAL_QUAD_CAPACITY * 6 * Short.BYTES;
            this.indexBytesSegment = auto.allocate(this.indexByteCapacity, align);
        }

        public MemorySegment opaqueWordsSegment() {
            return opaqueWordsSegment;
        }

        public MemorySegment visGraphConfigSegment() {
            return visGraphConfigSegment;
        }

        public MemorySegment visibilityMaskSegment() {
            return visibilityMaskSegment;
        }

        public MemorySegment quadSortConfigSegment() {
            return quadSortConfigSegment;
        }

        public MemorySegment statsSegment() {
            return statsSegment;
        }

        public int centroidsFloatCapacity() {
            return centroidsFloatCapacity;
        }

        public int scratchKeyU64Capacity() {
            return scratchKeyU64Capacity;
        }

        public MemorySegment ensureCentroidsFloatCapacity(int requiredFloats) {
            if (requiredFloats <= centroidsFloatCapacity) {
                return centroidsSegment;
            }
            int nextCap = growCapacity(centroidsFloatCapacity, requiredFloats);
            this.centroidsSegment = Arena.ofAuto().allocate(
                (long) nextCap * Float.BYTES,
                ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT
            );
            this.centroidsFloatCapacity = nextCap;
            return this.centroidsSegment;
        }

        public MemorySegment ensureScratchKeysU64Capacity(int requiredU64s) {
            if (requiredU64s <= scratchKeyU64Capacity) {
                return scratchKeysSegment;
            }
            int nextCap = growCapacity(scratchKeyU64Capacity, requiredU64s);
            this.scratchKeysSegment = Arena.ofAuto().allocate(
                (long) nextCap * Long.BYTES,
                ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT
            );
            this.scratchKeyU64Capacity = nextCap;
            return this.scratchKeysSegment;
        }

        public MemorySegment ensureIndexBytesCapacity(int requiredBytes) {
            if (requiredBytes <= indexByteCapacity) {
                return indexBytesSegment;
            }
            int nextCap = growCapacity(indexByteCapacity, requiredBytes);
            this.indexBytesSegment = Arena.ofAuto().allocate(
                nextCap,
                ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT
            );
            this.indexByteCapacity = nextCap;
            return this.indexBytesSegment;
        }

        private static int growCapacity(int current, int required) {
            int next = Math.max(64, current);
            while (next < required) {
                int doubled = next << 1;
                if (doubled <= 0) {
                    return required;
                }
                next = doubled;
            }
            return next;
        }
    }
}
