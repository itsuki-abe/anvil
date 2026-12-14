package dev.itsuki.anvil.client.culling;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Cleaner;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import org.joml.Matrix4fc;

public final class AnvilBatchCullBuffer implements AutoCloseable {
    private static final Cleaner CLEANER = Cleaner.create();
    private static final int INITIAL_CAPACITY = 256;

    private static final class GenerationState implements Runnable {
        private final Arena arena;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        GenerationState(Arena arena) {
            this.arena = arena;
        }

        @Override
        public void run() {
            if (closed.compareAndSet(false, true)) {
                arena.close();
            }
        }
    }

    private Arena arena;
    private Cleaner.Cleanable cleanable;
    private int capacity;
    private MemorySegment paramsSegment;
    private MemorySegment statsSegment;
    private MemorySegment minX;
    private MemorySegment minY;
    private MemorySegment minZ;
    private MemorySegment maxX;
    private MemorySegment maxY;
    private MemorySegment maxZ;
    private MemorySegment visibleFlags;

    private double[] heapMinX;
    private double[] heapMinY;
    private double[] heapMinZ;
    private double[] heapMaxX;
    private double[] heapMaxY;
    private double[] heapMaxZ;
    private byte[] heapVisible;
    private final double[] heapHeaderDoubles = new double[5];
    private final int[] heapTailInts = new int[28];
    private int stagedHighWater;

    public AnvilBatchCullBuffer() {
        allocateGeneration(INITIAL_CAPACITY);
    }

    private void allocateGeneration(int newCap) {
        Cleaner.Cleanable oldCleanable = this.cleanable;
        int alignedCap = Math.max(INITIAL_CAPACITY, ((newCap + 7) >>> 3) << 3);
        Arena nextArena = Arena.ofShared();
        GenerationState state = new GenerationState(nextArena);
        this.arena = nextArena;
        this.cleanable = CLEANER.register(this, state);
        this.capacity = alignedCap;
        this.paramsSegment = nextArena.allocate(
            CullingLayouts.CULL_PARAMS_LAYOUT.byteSize(),
            CullingLayouts.SIMD_BYTE_ALIGNMENT
        );
        this.statsSegment = nextArena.allocate(
            CullingLayouts.CULL_STATS_LAYOUT.byteSize(),
            CullingLayouts.SIMD_BYTE_ALIGNMENT
        );
        long doublesBytes = (long) alignedCap * Double.BYTES;
        this.minX = nextArena.allocate(doublesBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.minY = nextArena.allocate(doublesBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.minZ = nextArena.allocate(doublesBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.maxX = nextArena.allocate(doublesBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.maxY = nextArena.allocate(doublesBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.maxZ = nextArena.allocate(doublesBytes, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.visibleFlags = nextArena.allocate(alignedCap, CullingLayouts.SIMD_BYTE_ALIGNMENT);

        if (this.heapMinX == null) {
            this.heapMinX = new double[alignedCap];
            this.heapMinY = new double[alignedCap];
            this.heapMinZ = new double[alignedCap];
            this.heapMaxX = new double[alignedCap];
            this.heapMaxY = new double[alignedCap];
            this.heapMaxZ = new double[alignedCap];
            this.heapVisible = new byte[alignedCap];
        } else if (this.heapMinX.length < alignedCap) {
            this.heapMinX = Arrays.copyOf(this.heapMinX, alignedCap);
            this.heapMinY = Arrays.copyOf(this.heapMinY, alignedCap);
            this.heapMinZ = Arrays.copyOf(this.heapMinZ, alignedCap);
            this.heapMaxX = Arrays.copyOf(this.heapMaxX, alignedCap);
            this.heapMaxY = Arrays.copyOf(this.heapMaxY, alignedCap);
            this.heapMaxZ = Arrays.copyOf(this.heapMaxZ, alignedCap);
            this.heapVisible = Arrays.copyOf(this.heapVisible, alignedCap);
        }

        if (oldCleanable != null) {
            oldCleanable.clean();
        }
    }

    public void ensureCapacity(int required) {
        if (this.arena != null && required <= this.capacity) {
            return;
        }
        int next = Math.max(INITIAL_CAPACITY, this.capacity);
        while (next < required) {
            next <<= 1;
        }
        allocateGeneration(next);
    }

    public void stageBox(
        int index,
        double x0,
        double y0,
        double z0,
        double x1,
        double y1,
        double z1
    ) {
        this.heapMinX[index] = x0;
        this.heapMinY[index] = y0;
        this.heapMinZ[index] = z0;
        this.heapMaxX[index] = x1;
        this.heapMaxY[index] = y1;
        this.heapMaxZ[index] = z1;
        int nextEnd = index + 1;
        if (nextEnd > this.stagedHighWater) {
            this.stagedHighWater = nextEnd;
        }
    }

    private void flushStagedBoxes() {
        int n = this.stagedHighWater;
        if (n <= 0) {
            return;
        }
        MemorySegment.copy(this.heapMinX, 0, this.minX, ValueLayout.JAVA_DOUBLE, 0L, n);
        MemorySegment.copy(this.heapMinY, 0, this.minY, ValueLayout.JAVA_DOUBLE, 0L, n);
        MemorySegment.copy(this.heapMinZ, 0, this.minZ, ValueLayout.JAVA_DOUBLE, 0L, n);
        MemorySegment.copy(this.heapMaxX, 0, this.maxX, ValueLayout.JAVA_DOUBLE, 0L, n);
        MemorySegment.copy(this.heapMaxY, 0, this.maxY, ValueLayout.JAVA_DOUBLE, 0L, n);
        MemorySegment.copy(this.heapMaxZ, 0, this.maxZ, ValueLayout.JAVA_DOUBLE, 0L, n);
        this.stagedHighWater = 0;
    }

    public void writeParams(
        double camX,
        double camY,
        double camZ,
        double inflateMargin,
        double minOcclusionDistSq,
        Matrix4fc frustumMatrix,
        int maxDdaSteps,
        int flags,
        int faultMode
    ) {
        flushStagedBoxes();
        this.heapHeaderDoubles[0] = camX;
        this.heapHeaderDoubles[1] = camY;
        this.heapHeaderDoubles[2] = camZ;
        this.heapHeaderDoubles[3] = inflateMargin;
        this.heapHeaderDoubles[4] = minOcclusionDistSq;
        FrustumPlaneExtractor.writeNormalizedPlanesToInts(frustumMatrix, this.heapTailInts, 0);
        this.heapTailInts[24] = maxDdaSteps;
        this.heapTailInts[25] = flags;
        this.heapTailInts[26] = faultMode;
        this.heapTailInts[27] = 0;
        MemorySegment.copy(this.heapHeaderDoubles, 0, this.paramsSegment, ValueLayout.JAVA_DOUBLE, 0L, 5);
        MemorySegment.copy(this.heapTailInts, 0, this.paramsSegment, ValueLayout.JAVA_INT, 40L, 28);
    }

    public void pullVisibleFlags(int count) {
        if (count > 0) {
            MemorySegment.copy(this.visibleFlags, ValueLayout.JAVA_BYTE, 0L, this.heapVisible, 0, count);
        }
    }

    public boolean isVisibleCached(int index) {
        return this.heapVisible[index] != 0;
    }

    public boolean isVisible(int index) {
        return visibleFlags.get(ValueLayout.JAVA_BYTE, index) != 0;
    }

    public MemorySegment paramsSegment() {
        return paramsSegment;
    }

    public MemorySegment statsSegment() {
        return statsSegment;
    }

    public MemorySegment minX() {
        return minX;
    }

    public MemorySegment minY() {
        return minY;
    }

    public MemorySegment minZ() {
        return minZ;
    }

    public MemorySegment maxX() {
        return maxX;
    }

    public MemorySegment maxY() {
        return maxY;
    }

    public MemorySegment maxZ() {
        return maxZ;
    }

    public MemorySegment visibleFlags() {
        return visibleFlags;
    }

    @Override
    public void close() {
        Cleaner.Cleanable c = this.cleanable;
        this.cleanable = null;
        this.arena = null;
        this.capacity = 0;
        this.stagedHighWater = 0;
        if (c != null) {
            c.clean();
        }
    }
}
