package dev.itsuki.anvil.client.culling;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.joml.Matrix4fc;
import org.joml.Vector4fc;

final class AnvilSectionGraphBuffer implements AutoCloseable {
    private static final int INITIAL_SECTION_CAPACITY = 512;
    private static final int[] ALL_INSIDE_PLANES = new int[] {
        Float.floatToRawIntBits(1.0F), Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(1.0e7F),
        Float.floatToRawIntBits(-1.0F), Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(1.0e7F),
        Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(1.0F), Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(1.0e7F),
        Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(-1.0F), Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(1.0e7F),
        Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(1.0F), Float.floatToRawIntBits(1.0e7F),
        Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(0.0F), Float.floatToRawIntBits(-1.0F), Float.floatToRawIntBits(1.0e7F)
    };

    private Arena arena;
    private int sectionCapacity;
    private int scratchByteCapacity;

    private MemorySegment configSegment;
    private MemorySegment statsSegment;
    private MemorySegment countsSegment;
    private MemorySegment sectionStatesSegment;
    private MemorySegment scratchSegment;
    private MemorySegment outVisibleSegment;
    private MemorySegment outNearbySegment;
    private MemorySegment outWaitingSegment;
    private MemorySegment outEmptyUncompiledSegment;

    private long[] heapSectionStates;
    private int[] heapVisible;
    private int[] heapNearby;
    private int[] heapWaiting;
    private int[] heapEmptyUncompiled;
    private final double[] heapConfigDoubles = new double[6];
    private final int[] heapConfigInts = new int[40];
    private final int[] heapCounts4 = new int[4];

    AnvilSectionGraphBuffer() {
        allocateGeneration(INITIAL_SECTION_CAPACITY);
    }

    private void allocateGeneration(int requestedSections) {
        int cap = Math.max(INITIAL_SECTION_CAPACITY, ((requestedSections + 63) >>> 6) << 6);
        int scratchBytes = Math.max(8192, CullingNative.invokeRuntimeSectionGraphScratchBytes(cap));

        Arena nextArena = Arena.ofAuto();
        this.arena = nextArena;
        this.sectionCapacity = cap;
        this.scratchByteCapacity = scratchBytes;

        this.configSegment = nextArena.allocate(
            CullingLayouts.SECTION_GRAPH_CONFIG_LAYOUT.byteSize(),
            CullingLayouts.SIMD_BYTE_ALIGNMENT
        );
        this.statsSegment = nextArena.allocate(
            CullingLayouts.SECTION_GRAPH_STATS_LAYOUT.byteSize(),
            CullingLayouts.SIMD_BYTE_ALIGNMENT
        );
        this.countsSegment = nextArena.allocate(16L, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.sectionStatesSegment = nextArena.allocate((long) cap * Long.BYTES, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.scratchSegment = nextArena.allocate(scratchBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);

        long idxBytes = (long) cap * Integer.BYTES;
        this.outVisibleSegment = nextArena.allocate(idxBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.outNearbySegment = nextArena.allocate(idxBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.outWaitingSegment = nextArena.allocate(idxBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.outEmptyUncompiledSegment = nextArena.allocate(idxBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);

        this.heapSectionStates = new long[cap];
        this.heapVisible = new int[cap];
        this.heapNearby = new int[cap];
        this.heapWaiting = new int[cap];
        this.heapEmptyUncompiled = new int[cap];
    }

    void ensureCapacity(int totalSections) {
        int neededScratch = Math.max(8192, CullingNative.invokeRuntimeSectionGraphScratchBytes(totalSections));
        if (this.arena != null && totalSections <= this.sectionCapacity && neededScratch <= this.scratchByteCapacity) {
            return;
        }
        int next = Math.max(INITIAL_SECTION_CAPACITY, this.sectionCapacity);
        while (next < totalSections) {
            next <<= 1;
        }
        allocateGeneration(next);
    }

    long[] heapSectionStates() {
        return heapSectionStates;
    }

    void flushSectionStates(int totalSections) {
        if (totalSections > 0) {
            MemorySegment.copy(this.heapSectionStates, 0, this.sectionStatesSegment, ValueLayout.JAVA_LONG, 0L, totalSections);
        }
    }

    void writeConfig(
        double camX,
        double camY,
        double camZ,
        double frustumCamX,
        double frustumCamY,
        double frustumCamZ,
        int camBlockX,
        int camBlockY,
        int camBlockZ,
        int centerSecX,
        int centerSecZ,
        int minSecY,
        int maxSecY,
        int viewDistance,
        int minBlockY,
        int maxBlockY,
        boolean smartCull,
        int faultMode,
        Vector4fc viewVector,
        Matrix4fc frustumMatrix
    ) {
        this.heapConfigDoubles[0] = camX;
        this.heapConfigDoubles[1] = camY;
        this.heapConfigDoubles[2] = camZ;
        this.heapConfigDoubles[3] = frustumCamX;
        this.heapConfigDoubles[4] = frustumCamY;
        this.heapConfigDoubles[5] = frustumCamZ;

        this.heapConfigInts[0] = camBlockX;
        this.heapConfigInts[1] = camBlockY;
        this.heapConfigInts[2] = camBlockZ;
        this.heapConfigInts[3] = centerSecX;
        this.heapConfigInts[4] = centerSecZ;
        this.heapConfigInts[5] = minSecY;
        this.heapConfigInts[6] = maxSecY;
        this.heapConfigInts[7] = viewDistance;
        this.heapConfigInts[8] = minBlockY;
        this.heapConfigInts[9] = maxBlockY;
        this.heapConfigInts[10] = smartCull ? 1 : 0;
        this.heapConfigInts[11] = faultMode;
        this.heapConfigInts[12] = Float.floatToRawIntBits(viewVector.x());
        this.heapConfigInts[13] = Float.floatToRawIntBits(viewVector.y());
        this.heapConfigInts[14] = Float.floatToRawIntBits(viewVector.z());
        this.heapConfigInts[15] = Float.floatToRawIntBits(viewVector.w());
        FrustumPlaneExtractor.writeNormalizedPlanesToInts(frustumMatrix, this.heapConfigInts, 16);

        MemorySegment.copy(this.heapConfigDoubles, 0, this.configSegment, ValueLayout.JAVA_DOUBLE, 0L, 6);
        MemorySegment.copy(this.heapConfigInts, 0, this.configSegment, ValueLayout.JAVA_INT, 48L, 40);
    }

    void writeConfigAllInside(
        double camX,
        double camY,
        double camZ,
        int camBlockX,
        int camBlockY,
        int camBlockZ,
        int centerSecX,
        int centerSecZ,
        int minSecY,
        int maxSecY,
        int viewDistance,
        int minBlockY,
        int maxBlockY,
        boolean smartCull,
        int faultMode
    ) {
        this.heapConfigDoubles[0] = camX;
        this.heapConfigDoubles[1] = camY;
        this.heapConfigDoubles[2] = camZ;
        this.heapConfigDoubles[3] = camX;
        this.heapConfigDoubles[4] = camY;
        this.heapConfigDoubles[5] = camZ;

        this.heapConfigInts[0] = camBlockX;
        this.heapConfigInts[1] = camBlockY;
        this.heapConfigInts[2] = camBlockZ;
        this.heapConfigInts[3] = centerSecX;
        this.heapConfigInts[4] = centerSecZ;
        this.heapConfigInts[5] = minSecY;
        this.heapConfigInts[6] = maxSecY;
        this.heapConfigInts[7] = viewDistance;
        this.heapConfigInts[8] = minBlockY;
        this.heapConfigInts[9] = maxBlockY;
        this.heapConfigInts[10] = smartCull ? 1 : 0;
        this.heapConfigInts[11] = faultMode;
        this.heapConfigInts[12] = Float.floatToRawIntBits(0.0F);
        this.heapConfigInts[13] = Float.floatToRawIntBits(0.0F);
        this.heapConfigInts[14] = Float.floatToRawIntBits(1.0F);
        this.heapConfigInts[15] = Float.floatToRawIntBits(0.0F);
        System.arraycopy(ALL_INSIDE_PLANES, 0, this.heapConfigInts, 16, 24);

        MemorySegment.copy(this.heapConfigDoubles, 0, this.configSegment, ValueLayout.JAVA_DOUBLE, 0L, 6);
        MemorySegment.copy(this.heapConfigInts, 0, this.configSegment, ValueLayout.JAVA_INT, 48L, 40);
    }

    void pullOutputs() {
        MemorySegment.copy(this.countsSegment, ValueLayout.JAVA_INT, 0L, this.heapCounts4, 0, 4);
        int visCount = this.heapCounts4[0];
        int nearCount = this.heapCounts4[1];
        int waitCount = this.heapCounts4[2];
        int empCount = this.heapCounts4[3];
        if (visCount > 0) {
            MemorySegment.copy(this.outVisibleSegment, ValueLayout.JAVA_INT, 0L, this.heapVisible, 0, visCount);
        }
        if (nearCount > 0) {
            MemorySegment.copy(this.outNearbySegment, ValueLayout.JAVA_INT, 0L, this.heapNearby, 0, nearCount);
        }
        if (waitCount > 0) {
            MemorySegment.copy(this.outWaitingSegment, ValueLayout.JAVA_INT, 0L, this.heapWaiting, 0, waitCount);
        }
        if (empCount > 0) {
            MemorySegment.copy(this.outEmptyUncompiledSegment, ValueLayout.JAVA_INT, 0L, this.heapEmptyUncompiled, 0, empCount);
        }
    }

    int visibleCount() {
        return heapCounts4[0];
    }

    int nearbyCount() {
        return heapCounts4[1];
    }

    int waitingChunkCount() {
        return heapCounts4[2];
    }

    int emptyUncompiledCount() {
        return heapCounts4[3];
    }

    int[] heapVisible() {
        return heapVisible;
    }

    int[] heapNearby() {
        return heapNearby;
    }

    int[] heapWaiting() {
        return heapWaiting;
    }

    int[] heapEmptyUncompiled() {
        return heapEmptyUncompiled;
    }

    int sectionCapacity() {
        return sectionCapacity;
    }

    int scratchByteCapacity() {
        return scratchByteCapacity;
    }

    MemorySegment configSegment() {
        return configSegment;
    }

    MemorySegment statsSegment() {
        return statsSegment;
    }

    MemorySegment countsSegment() {
        return countsSegment;
    }

    MemorySegment sectionStatesSegment() {
        return sectionStatesSegment;
    }

    MemorySegment scratchSegment() {
        return scratchSegment;
    }

    MemorySegment outVisibleSegment() {
        return outVisibleSegment;
    }

    MemorySegment outNearbySegment() {
        return outNearbySegment;
    }

    MemorySegment outWaitingSegment() {
        return outWaitingSegment;
    }

    MemorySegment outEmptyUncompiledSegment() {
        return outEmptyUncompiledSegment;
    }

    @Override
    public void close() {
        this.arena = null;
        this.configSegment = null;
        this.statsSegment = null;
        this.countsSegment = null;
        this.sectionStatesSegment = null;
        this.scratchSegment = null;
        this.outVisibleSegment = null;
        this.outNearbySegment = null;
        this.outWaitingSegment = null;
        this.outEmptyUncompiledSegment = null;
        this.sectionCapacity = 0;
        this.scratchByteCapacity = 0;
    }
}
