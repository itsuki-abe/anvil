package dev.itsuki.anvil.client.culling;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.joml.Matrix4fc;
import org.joml.Vector4fc;

final class AnvilSectionGraphBuffer implements AutoCloseable {
    private static final int INITIAL_SECTION_CAPACITY = 512;
    private static final int ZERO_BITS = Float.floatToRawIntBits(0.0F);
    private static final int LARGE_W_BITS = Float.floatToRawIntBits(1.0e7F);
    private static final int[] ALL_INSIDE_PLANES = new int[] {
        ZERO_BITS, ZERO_BITS, ZERO_BITS, LARGE_W_BITS,
        ZERO_BITS, ZERO_BITS, ZERO_BITS, LARGE_W_BITS,
        ZERO_BITS, ZERO_BITS, ZERO_BITS, LARGE_W_BITS,
        ZERO_BITS, ZERO_BITS, ZERO_BITS, LARGE_W_BITS,
        ZERO_BITS, ZERO_BITS, ZERO_BITS, LARGE_W_BITS,
        ZERO_BITS, ZERO_BITS, ZERO_BITS, LARGE_W_BITS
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

    private MemorySegment cullParamsSegment;
    private MemorySegment reachMinXSegment;
    private MemorySegment reachMinYSegment;
    private MemorySegment reachMinZSegment;
    private MemorySegment reachMaxXSegment;
    private MemorySegment reachMaxYSegment;
    private MemorySegment reachMaxZSegment;
    private MemorySegment reachVisibleFlagsSegment;

    private long[] heapSectionStates;
    private int[] heapVisible;
    private int[] heapNearby;
    private int[] heapWaiting;
    private int[] heapEmptyUncompiled;
    private double[] heapReachMinX;
    private double[] heapReachMinY;
    private double[] heapReachMinZ;
    private double[] heapReachMaxX;
    private double[] heapReachMaxY;
    private double[] heapReachMaxZ;
    private byte[] heapReachVisibleFlags;
    private final double[] heapConfigDoubles = new double[6];
    private final int[] heapConfigInts = new int[40];
    private final int[] heapCounts4 = new int[4];
    private final double[] heapCullDoubles = new double[5];
    private final int[] heapCullTailInts = new int[4];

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

        long slabBytes = (long) cap * Double.BYTES;
        this.cullParamsSegment = nextArena.allocate(
            CullingLayouts.CULL_PARAMS_LAYOUT.byteSize(),
            CullingLayouts.SIMD_BYTE_ALIGNMENT
        );
        this.reachMinXSegment = nextArena.allocate(slabBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.reachMinYSegment = nextArena.allocate(slabBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.reachMinZSegment = nextArena.allocate(slabBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.reachMaxXSegment = nextArena.allocate(slabBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.reachMaxYSegment = nextArena.allocate(slabBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.reachMaxZSegment = nextArena.allocate(slabBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.reachVisibleFlagsSegment = nextArena.allocate(cap, CullingLayouts.SIMD_BYTE_ALIGNMENT);

        this.heapSectionStates = new long[cap];
        this.heapVisible = new int[cap];
        this.heapNearby = new int[cap];
        this.heapWaiting = new int[cap];
        this.heapEmptyUncompiled = new int[cap];
        this.heapReachMinX = new double[cap];
        this.heapReachMinY = new double[cap];
        this.heapReachMinZ = new double[cap];
        this.heapReachMaxX = new double[cap];
        this.heapReachMaxY = new double[cap];
        this.heapReachMaxZ = new double[cap];
        this.heapReachVisibleFlags = new byte[cap];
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

    void uploadReachableAabbs(int[] minX, int[] minY, int[] minZ, int count) {
        if (count <= 0) {
            return;
        }
        ensureCapacity(count);
        double[] dMinX = this.heapReachMinX;
        double[] dMinY = this.heapReachMinY;
        double[] dMinZ = this.heapReachMinZ;
        double[] dMaxX = this.heapReachMaxX;
        double[] dMaxY = this.heapReachMaxY;
        double[] dMaxZ = this.heapReachMaxZ;
        for (int i = 0; i < count; i++) {
            double x0 = (double) minX[i];
            double y0 = (double) minY[i];
            double z0 = (double) minZ[i];
            dMinX[i] = x0;
            dMinY[i] = y0;
            dMinZ[i] = z0;
            dMaxX[i] = x0 + 16.0D;
            dMaxY[i] = y0 + 16.0D;
            dMaxZ[i] = z0 + 16.0D;
        }
        MemorySegment.copy(dMinX, 0, this.reachMinXSegment, ValueLayout.JAVA_DOUBLE, 0L, count);
        MemorySegment.copy(dMinY, 0, this.reachMinYSegment, ValueLayout.JAVA_DOUBLE, 0L, count);
        MemorySegment.copy(dMinZ, 0, this.reachMinZSegment, ValueLayout.JAVA_DOUBLE, 0L, count);
        MemorySegment.copy(dMaxX, 0, this.reachMaxXSegment, ValueLayout.JAVA_DOUBLE, 0L, count);
        MemorySegment.copy(dMaxY, 0, this.reachMaxYSegment, ValueLayout.JAVA_DOUBLE, 0L, count);
        MemorySegment.copy(dMaxZ, 0, this.reachMaxZSegment, ValueLayout.JAVA_DOUBLE, 0L, count);
    }

    boolean evaluateReachableFrustumNative(
        double offCamX,
        double offCamY,
        double offCamZ,
        int[] planeBits24,
        int count
    ) {
        if (count <= 0 || this.arena == null || count > this.sectionCapacity) {
            return false;
        }
        this.heapCullDoubles[0] = offCamX;
        this.heapCullDoubles[1] = offCamY;
        this.heapCullDoubles[2] = offCamZ;
        this.heapCullDoubles[3] = 0.0D;
        this.heapCullDoubles[4] = 0.0D;

        this.heapCullTailInts[0] = 0;
        this.heapCullTailInts[1] = 0;
        this.heapCullTailInts[2] = CullingLayouts.ANVIL_CULL_FAULT_NONE;
        this.heapCullTailInts[3] = 0;

        MemorySegment.copy(this.heapCullDoubles, 0, this.cullParamsSegment, ValueLayout.JAVA_DOUBLE, 0L, 5);
        MemorySegment.copy(planeBits24, 0, this.cullParamsSegment, ValueLayout.JAVA_INT, 40L, 24);
        MemorySegment.copy(this.heapCullTailInts, 0, this.cullParamsSegment, ValueLayout.JAVA_INT, 136L, 4);

        int rc = CullingNative.invokeRuntimeCullAabbs(
            this.cullParamsSegment,
            this.reachMinXSegment,
            this.reachMinYSegment,
            this.reachMinZSegment,
            this.reachMaxXSegment,
            this.reachMaxYSegment,
            this.reachMaxZSegment,
            count,
            MemorySegment.NULL,
            0,
            this.reachVisibleFlagsSegment,
            MemorySegment.NULL
        );
        if (rc != AnvilLayouts.ANVIL_OK) {
            return false;
        }
        MemorySegment.copy(this.reachVisibleFlagsSegment, ValueLayout.JAVA_BYTE, 0L, this.heapReachVisibleFlags, 0, count);
        return true;
    }

    byte[] heapReachVisibleFlags() {
        return heapReachVisibleFlags;
    }

    boolean isClosed() {
        return this.arena == null;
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
        this.heapConfigInts[12] = ZERO_BITS;
        this.heapConfigInts[13] = ZERO_BITS;
        this.heapConfigInts[14] = Float.floatToRawIntBits(1.0F);
        this.heapConfigInts[15] = ZERO_BITS;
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
        this.cullParamsSegment = null;
        this.reachMinXSegment = null;
        this.reachMinYSegment = null;
        this.reachMinZSegment = null;
        this.reachMaxXSegment = null;
        this.reachMaxYSegment = null;
        this.reachMaxZSegment = null;
        this.reachVisibleFlagsSegment = null;
        this.heapSectionStates = null;
        this.heapVisible = null;
        this.heapNearby = null;
        this.heapWaiting = null;
        this.heapEmptyUncompiled = null;
        this.heapReachMinX = null;
        this.heapReachMinY = null;
        this.heapReachMinZ = null;
        this.heapReachMaxX = null;
        this.heapReachMaxY = null;
        this.heapReachMaxZ = null;
        this.heapReachVisibleFlags = null;
        this.sectionCapacity = 0;
        this.scratchByteCapacity = 0;
    }
}
