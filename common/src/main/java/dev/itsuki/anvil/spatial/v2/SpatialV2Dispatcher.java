package dev.itsuki.anvil.spatial.v2;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Reference;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.RandomAccess;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class SpatialV2Dispatcher {
    private static final double EPSILON = 1.0E-7;
    private static final int INITIAL_SINGLE_BOX_CAP = 64;
    private static final int INITIAL_CMD_CAP = 64;

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);
    private static volatile Thread primaryFastThread;
    private static volatile Scratch primaryFastScratch;

    private static volatile int faultMode = SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_NONE;
    private static volatile boolean accumulateStatsEnabled;

    private static final LongAdder accMovements = new LongAdder();
    private static final LongAdder accAxisSweeps = new LongAdder();
    private static final LongAdder accShapesVisited = new LongAdder();
    private static final LongAdder accBoxesTested = new LongAdder();
    private static final LongAdder accSimdVectors = new LongAdder();
    private static final AtomicLong lastSimdLevel = new AtomicLong(0L);

    public static final class Scratch {
        final Arena headerArena;
        final MemorySegment aabbSeg;
        final MemorySegment movementInSeg;
        final MemorySegment movementOutSeg;
        final MemorySegment deltaOutSeg;
        final MemorySegment singleSoaViewSeg;
        final long singleSoaViewAddr;
        final MemorySegment batchSeg;
        final MemorySegment statsSeg;

        Arena singleBoxesArena;
        MemorySegment minXSeg;
        MemorySegment minYSeg;
        MemorySegment minZSeg;
        MemorySegment maxXSeg;
        MemorySegment maxYSeg;
        MemorySegment maxZSeg;
        int singleCap;

        Arena cmdsArena;
        MemorySegment cmdsSeg;
        long cmdsAddr;
        int cmdCap;

        private VoxelShapeCacheEntry[] retainedEntries = new VoxelShapeCacheEntry[INITIAL_CMD_CAP];
        private int retainedCount;

        int singleCount;
        int cmdCount;
        int openCmdKind = -1;
        int openCmdStart;
        int openCmdCount;

        public double axisResult;
        boolean busy;

        Scratch() {
            this.headerArena = Arena.ofAuto();
            MemorySegment hdr = headerArena.allocate(512L, SpatialV2Layouts.SIMD_BYTE_ALIGNMENT);
            this.aabbSeg = hdr.asSlice(0L, AnvilLayouts.AABB_LAYOUT.byteSize());
            this.movementInSeg = hdr.asSlice(64L, SpatialV2Layouts.VEC3_LAYOUT.byteSize());
            this.movementOutSeg = hdr.asSlice(96L, SpatialV2Layouts.VEC3_LAYOUT.byteSize());
            this.deltaOutSeg = hdr.asSlice(128L, Double.BYTES);
            this.singleSoaViewSeg = hdr.asSlice(192L, SpatialV2Layouts.VOXEL_SOA_VIEW_LAYOUT.byteSize());
            this.singleSoaViewAddr = this.singleSoaViewSeg.address();
            this.batchSeg = hdr.asSlice(256L, SpatialV2Layouts.COLLIDE_BATCH_LAYOUT.byteSize());
            this.statsSeg = hdr.asSlice(320L, SpatialV2Layouts.SPATIAL_V2_STATS_LAYOUT.byteSize());

            allocateSingleBoxes(INITIAL_SINGLE_BOX_CAP);
            allocateCmds(INITIAL_CMD_CAP);
        }

        private void allocateSingleBoxes(int cap) {
            int alignedCap = (cap + 3) & ~3;
            Arena next = Arena.ofAuto();
            long arrBytes = ((long) alignedCap * Double.BYTES + 63L) & ~63L;
            MemorySegment slab = next.allocate(arrBytes * 6L, SpatialV2Layouts.SIMD_BYTE_ALIGNMENT);
            MemorySegment nextMinX = slab.asSlice(0L, (long) alignedCap * Double.BYTES);
            MemorySegment nextMinY = slab.asSlice(arrBytes, (long) alignedCap * Double.BYTES);
            MemorySegment nextMinZ = slab.asSlice(arrBytes * 2L, (long) alignedCap * Double.BYTES);
            MemorySegment nextMaxX = slab.asSlice(arrBytes * 3L, (long) alignedCap * Double.BYTES);
            MemorySegment nextMaxY = slab.asSlice(arrBytes * 4L, (long) alignedCap * Double.BYTES);
            MemorySegment nextMaxZ = slab.asSlice(arrBytes * 5L, (long) alignedCap * Double.BYTES);

            if (this.singleCount > 0) {
                long copyBytes = (long) this.singleCount * Double.BYTES;
                MemorySegment.copy(this.minXSeg, 0L, nextMinX, 0L, copyBytes);
                MemorySegment.copy(this.minYSeg, 0L, nextMinY, 0L, copyBytes);
                MemorySegment.copy(this.minZSeg, 0L, nextMinZ, 0L, copyBytes);
                MemorySegment.copy(this.maxXSeg, 0L, nextMaxX, 0L, copyBytes);
                MemorySegment.copy(this.maxYSeg, 0L, nextMaxY, 0L, copyBytes);
                MemorySegment.copy(this.maxZSeg, 0L, nextMaxZ, 0L, copyBytes);
            }

            this.singleBoxesArena = next;
            this.minXSeg = nextMinX;
            this.minYSeg = nextMinY;
            this.minZSeg = nextMinZ;
            this.maxXSeg = nextMaxX;
            this.maxYSeg = nextMaxY;
            this.maxZSeg = nextMaxZ;
            this.singleCap = alignedCap;

            this.singleSoaViewSeg.set(ValueLayout.JAVA_LONG, 0L, nextMinX.address());
            this.singleSoaViewSeg.set(ValueLayout.JAVA_LONG, 8L, nextMinY.address());
            this.singleSoaViewSeg.set(ValueLayout.JAVA_LONG, 16L, nextMinZ.address());
            this.singleSoaViewSeg.set(ValueLayout.JAVA_LONG, 24L, nextMaxX.address());
            this.singleSoaViewSeg.set(ValueLayout.JAVA_LONG, 32L, nextMaxY.address());
            this.singleSoaViewSeg.set(ValueLayout.JAVA_LONG, 40L, nextMaxZ.address());
            this.singleSoaViewSeg.set(ValueLayout.JAVA_INT, 52L, alignedCap);
        }

        private void allocateCmds(int cap) {
            Arena next = Arena.ofAuto();
            long stride = SpatialV2Layouts.SHAPE_CMD_LAYOUT.byteSize();
            MemorySegment nextCmds = next.allocate((long) cap * stride, SpatialV2Layouts.SIMD_BYTE_ALIGNMENT);
            if (this.cmdCount > 0) {
                MemorySegment.copy(this.cmdsSeg, 0L, nextCmds, 0L, (long) this.cmdCount * stride);
            }
            this.cmdsArena = next;
            this.cmdsSeg = nextCmds;
            this.cmdsAddr = nextCmds.address();
            this.cmdCap = cap;
        }

        void resetBatch() {
            fenceAndReleaseRetainedEntries();
            this.singleCount = 0;
            this.cmdCount = 0;
            this.openCmdKind = -1;
            this.openCmdStart = 0;
            this.openCmdCount = 0;
        }

        void fenceAndReleaseRetainedEntries() {
            int n = this.retainedCount;
            if (n > 0) {
                VoxelShapeCacheEntry[] entries = this.retainedEntries;
                for (int i = 0; i < n; i++) {
                    VoxelShapeCacheEntry entry = entries[i];
                    if (entry != null) {
                        entry.fenceSegment();
                        entries[i] = null;
                    }
                }
                this.retainedCount = 0;
            }
        }

        public void appendEmptyShape() {
            if (this.openCmdKind == SpatialV2Layouts.ANVIL_SHAPE_CMD_EMPTY_RUN) {
                this.openCmdCount++;
                return;
            }
            flushOpenRun();
            this.openCmdKind = SpatialV2Layouts.ANVIL_SHAPE_CMD_EMPTY_RUN;
            this.openCmdStart = 0;
            this.openCmdCount = 1;
        }

        public void appendSingleBox(double x0, double y0, double z0, double x1, double y1, double z1) {
            int idx = this.singleCount;
            if (idx >= this.singleCap) {
                allocateSingleBoxes(this.singleCap * 2);
            }
            long byteOff = (long) idx << 3;
            this.minXSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, x0);
            this.minYSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, y0);
            this.minZSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, z0);
            this.maxXSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, x1);
            this.maxYSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, y1);
            this.maxZSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, z1);
            this.singleCount = idx + 1;

            if (this.openCmdKind == SpatialV2Layouts.ANVIL_SHAPE_CMD_SINGLE_RUN) {
                this.openCmdCount++;
                return;
            }
            flushOpenRun();
            this.openCmdKind = SpatialV2Layouts.ANVIL_SHAPE_CMD_SINGLE_RUN;
            this.openCmdStart = idx;
            this.openCmdCount = 1;
        }

        public void appendMultiSoa(VoxelShapeCacheEntry entry, double ox, double oy, double oz, int flags) {
            int rIdx = this.retainedCount;
            if (rIdx >= this.retainedEntries.length) {
                this.retainedEntries = Arrays.copyOf(this.retainedEntries, this.retainedEntries.length * 2);
            }
            this.retainedEntries[rIdx] = entry;
            this.retainedCount = rIdx + 1;
            flushOpenRun();
            writeCmd(entry.soaViewAddress(), ox, oy, oz, SpatialV2Layouts.ANVIL_SHAPE_CMD_MULTI_SOA, 0, 1, flags);
        }

        void finishBatch(int activeFaultMode) {
            flushOpenRun();
            if (this.singleCount > 0) {
                this.singleSoaViewSeg.set(ValueLayout.JAVA_INT, 48L, this.singleCount);
                this.batchSeg.set(ValueLayout.JAVA_LONG, 0L, this.singleSoaViewAddr);
            } else {
                this.batchSeg.set(ValueLayout.JAVA_LONG, 0L, 0L);
            }
            this.batchSeg.set(
                ValueLayout.JAVA_LONG,
                8L,
                this.cmdCount > 0 ? this.cmdsAddr : 0L
            );
            this.batchSeg.set(ValueLayout.JAVA_INT, 16L, this.cmdCount);
            this.batchSeg.set(ValueLayout.JAVA_INT, 20L, activeFaultMode);
        }

        private void flushOpenRun() {
            if (this.openCmdKind < 0) {
                return;
            }
            writeCmd(
                0L,
                0.0,
                0.0,
                0.0,
                this.openCmdKind,
                this.openCmdStart,
                this.openCmdCount,
                0
            );
            this.openCmdKind = -1;
            this.openCmdStart = 0;
            this.openCmdCount = 0;
        }

        private void writeCmd(
            long multiSoaAddr,
            double ox,
            double oy,
            double oz,
            int kind,
            int startIndex,
            int count,
            int flags
        ) {
            int idx = this.cmdCount;
            if (idx >= this.cmdCap) {
                allocateCmds(this.cmdCap * 2);
            }
            long base = (long) idx * 48L;
            MemorySegment seg = this.cmdsSeg;
            seg.set(ValueLayout.JAVA_LONG, base, multiSoaAddr);
            seg.set(ValueLayout.JAVA_DOUBLE, base + 8L, ox);
            seg.set(ValueLayout.JAVA_DOUBLE, base + 16L, oy);
            seg.set(ValueLayout.JAVA_DOUBLE, base + 24L, oz);
            seg.set(ValueLayout.JAVA_INT, base + 32L, kind);
            seg.set(ValueLayout.JAVA_INT, base + 36L, startIndex);
            seg.set(ValueLayout.JAVA_INT, base + 40L, count);
            seg.set(ValueLayout.JAVA_INT, base + 44L, flags);
            this.cmdCount = idx + 1;
        }
    }

    private SpatialV2Dispatcher() {}

    public static void setFaultMode(int mode) {
        faultMode = mode;
    }

    public static void setAccumulateStatsEnabled(boolean enabled) {
        if (enabled) {
            accMovements.reset();
            accAxisSweeps.reset();
            accShapesVisited.reset();
            accBoxesTested.reset();
            accSimdVectors.reset();
            lastSimdLevel.set(0L);
        }
        accumulateStatsEnabled = enabled;
    }

    public static AnvilSpatialV2StatsSnapshot accumulatedStats() {
        return new AnvilSpatialV2StatsSnapshot(
            accMovements.sum(),
            accAxisSweeps.sum(),
            accShapesVisited.sum(),
            accBoxesTested.sum(),
            accSimdVectors.sum(),
            lastSimdLevel.get()
        );
    }

    public static Scratch acquireThreadScratch() {
        Thread cur = Thread.currentThread();
        if (cur == primaryFastThread) {
            Scratch fast = primaryFastScratch;
            if (fast != null && !fast.busy) {
                return fast;
            }
        }
        Scratch s = SCRATCH.get();
        if (primaryFastThread == null) {
            primaryFastScratch = s;
            primaryFastThread = cur;
        }
        if (!s.busy) {
            return s;
        }
        return new Scratch();
    }

    public static Vec3 tryCollideMovement(Vec3 movement, AABB entityBox, List<VoxelShape> shapes) {
        SpatialV2Native nativeApi = SpatialV2Native.tryResolveRuntime();
        if (nativeApi == null) {
            return null;
        }
        return tryCollideMovementWith(nativeApi, movement, entityBox, shapes);
    }

    public static Vec3 tryCollideMovementWith(
        SpatialV2Native nativeApi,
        Vec3 movement,
        AABB entityBox,
        List<VoxelShape> shapes
    ) {
        if (movement == null || entityBox == null || shapes == null) {
            return null;
        }
        int n = shapes.size();
        if (n == 0) {
            return movement;
        }
        if (!isValidEntityBox(entityBox)) {
            return null;
        }

        boolean collectStats = accumulateStatsEnabled;
        if (!collectStats && movement.x == 0.0 && movement.y == 0.0 && movement.z == 0.0) {
            return Vec3.ZERO;
        }

        Scratch scratch = acquireThreadScratch();
        scratch.busy = true;
        try {
            scratch.resetBatch();
            if (!stageList(scratch, shapes, n)) {
                return null;
            }
            scratch.finishBatch(faultMode);
            writeAabb(scratch.aabbSeg, entityBox);
            scratch.movementInSeg.set(ValueLayout.JAVA_DOUBLE, 0L, movement.x);
            scratch.movementInSeg.set(ValueLayout.JAVA_DOUBLE, 8L, movement.y);
            scratch.movementInSeg.set(ValueLayout.JAVA_DOUBLE, 16L, movement.z);

            MemorySegment statsOut = collectStats ? scratch.statsSeg : MemorySegment.NULL;
            int rc = nativeApi.collideMovementRaw(
                scratch.movementInSeg,
                scratch.aabbSeg,
                scratch.batchSeg,
                scratch.movementOutSeg,
                statsOut
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                return null;
            }

            if (collectStats) {
                recordStats(scratch.statsSeg);
            }

            double rx = scratch.movementOutSeg.get(ValueLayout.JAVA_DOUBLE, 0L);
            double ry = scratch.movementOutSeg.get(ValueLayout.JAVA_DOUBLE, 8L);
            double rz = scratch.movementOutSeg.get(ValueLayout.JAVA_DOUBLE, 16L);
            if (rx == 0.0 && ry == 0.0 && rz == 0.0
                && Double.doubleToRawLongBits(rx) == 0L
                && Double.doubleToRawLongBits(ry) == 0L
                && Double.doubleToRawLongBits(rz) == 0L) {
                return Vec3.ZERO;
            }
            return new Vec3(rx, ry, rz);
        } finally {
            Reference.reachabilityFence(scratch);
            Reference.reachabilityFence(shapes);
            scratch.fenceAndReleaseRetainedEntries();
            scratch.busy = false;
        }
    }

    public static boolean tryCollideAxis(
        Scratch scratch,
        Direction.Axis axis,
        AABB entityBox,
        Iterable<VoxelShape> shapes,
        double maxDist
    ) {
        SpatialV2Native nativeApi = SpatialV2Native.tryResolveRuntime();
        if (nativeApi == null) {
            return false;
        }
        return tryCollideAxisWith(nativeApi, scratch, axis, entityBox, shapes, maxDist);
    }

    public static boolean tryCollideAxisWith(
        SpatialV2Native nativeApi,
        Scratch scratch,
        Direction.Axis axis,
        AABB entityBox,
        Iterable<VoxelShape> shapes,
        double maxDist
    ) {
        if (axis == null || entityBox == null || !(shapes instanceof Collection<?> coll)) {
            return false;
        }
        if (coll.isEmpty()) {
            scratch.axisResult = maxDist;
            return true;
        }
        if (!isValidEntityBox(entityBox)) {
            return false;
        }

        boolean collectStats = accumulateStatsEnabled;
        int activeFault = faultMode;
        if (!collectStats && activeFault == SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_NONE && (Math.abs(maxDist) < EPSILON)) {
            scratch.axisResult = 0.0;
            return true;
        }

        scratch.busy = true;
        try {
            scratch.resetBatch();
            if (shapes instanceof List<VoxelShape> list) {
                if (!stageList(scratch, list, list.size())) {
                    return false;
                }
            } else {
                for (VoxelShape shape : shapes) {
                    if (!stageSingleShape(scratch, shape)) {
                        return false;
                    }
                }
            }
            scratch.finishBatch(activeFault);
            writeAabb(scratch.aabbSeg, entityBox);

            MemorySegment statsOut = collectStats ? scratch.statsSeg : MemorySegment.NULL;
            int rc = nativeApi.collideAxisRaw(
                toNativeAxis(axis),
                scratch.aabbSeg,
                maxDist,
                scratch.batchSeg,
                scratch.deltaOutSeg,
                statsOut
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                return false;
            }

            if (collectStats) {
                recordStats(scratch.statsSeg);
            }

            scratch.axisResult = scratch.deltaOutSeg.get(ValueLayout.JAVA_DOUBLE, 0L);
            return true;
        } finally {
            Reference.reachabilityFence(scratch);
            Reference.reachabilityFence(shapes);
            scratch.fenceAndReleaseRetainedEntries();
            scratch.busy = false;
        }
    }

    static boolean isValidEntityBoxForSweep(AABB box) {
        return isValidEntityBox(box);
    }

    static boolean stageShapeListIntoScratch(Scratch scratch, List<VoxelShape> shapes, int n) {
        return stageList(scratch, shapes, n);
    }

    static boolean stageSingleShapeIntoScratch(Scratch scratch, VoxelShape shape) {
        return stageSingleShape(scratch, shape);
    }

    static Vec3 executePreStagedMovement(
        SpatialV2Native nativeApi,
        Scratch scratch,
        Vec3 movement,
        AABB entityBox
    ) {
        boolean collectStats = accumulateStatsEnabled;
        if (!collectStats && movement.x == 0.0 && movement.y == 0.0 && movement.z == 0.0) {
            return Vec3.ZERO;
        }
        scratch.finishBatch(faultMode);
        writeAabb(scratch.aabbSeg, entityBox);
        scratch.movementInSeg.set(ValueLayout.JAVA_DOUBLE, 0L, movement.x);
        scratch.movementInSeg.set(ValueLayout.JAVA_DOUBLE, 8L, movement.y);
        scratch.movementInSeg.set(ValueLayout.JAVA_DOUBLE, 16L, movement.z);

        MemorySegment statsOut = collectStats ? scratch.statsSeg : MemorySegment.NULL;
        int rc = nativeApi.collideMovementRaw(
            scratch.movementInSeg,
            scratch.aabbSeg,
            scratch.batchSeg,
            scratch.movementOutSeg,
            statsOut
        );
        if (rc != AnvilLayouts.ANVIL_OK) {
            return null;
        }
        if (collectStats) {
            recordStats(scratch.statsSeg);
        }
        double rx = scratch.movementOutSeg.get(ValueLayout.JAVA_DOUBLE, 0L);
        double ry = scratch.movementOutSeg.get(ValueLayout.JAVA_DOUBLE, 8L);
        double rz = scratch.movementOutSeg.get(ValueLayout.JAVA_DOUBLE, 16L);
        if (rx == 0.0 && ry == 0.0 && rz == 0.0
            && Double.doubleToRawLongBits(rx) == 0L
            && Double.doubleToRawLongBits(ry) == 0L
            && Double.doubleToRawLongBits(rz) == 0L) {
            return Vec3.ZERO;
        }
        return new Vec3(rx, ry, rz);
    }

    private static boolean stageList(Scratch scratch, List<VoxelShape> shapes, int n) {
        if (shapes instanceof RandomAccess) {
            for (int i = 0; i < n; i++) {
                if (!stageSingleShape(scratch, shapes.get(i))) {
                    return false;
                }
            }
            return true;
        }
        for (VoxelShape shape : shapes) {
            if (!stageSingleShape(scratch, shape)) {
                return false;
            }
        }
        return true;
    }

    private static boolean stageSingleShape(Scratch scratch, VoxelShape shape) {
        if (shape == null) {
            return false;
        }
        if (shape instanceof AnvilCachedVoxelShape cached) {
            return cached.anvilStageInto(scratch);
        }
        VoxelShapeCacheEntry standalone = VoxelShapeBoxCache.getOrBuildStandalone(shape);
        return appendUnmovedEntry(scratch, standalone);
    }

    private static boolean appendUnmovedEntry(Scratch scratch, VoxelShapeCacheEntry entry) {
        return switch (entry.kind()) {
            case VoxelShapeCacheEntry.KIND_EMPTY -> {
                scratch.appendEmptyShape();
                yield true;
            }
            case VoxelShapeCacheEntry.KIND_SINGLE_BOX -> {
                scratch.appendSingleBox(
                    entry.minX(),
                    entry.minY(),
                    entry.minZ(),
                    entry.maxX(),
                    entry.maxY(),
                    entry.maxZ()
                );
                yield true;
            }
            case VoxelShapeCacheEntry.KIND_MULTI_SOA -> {
                scratch.appendMultiSoa(entry, 0.0, 0.0, 0.0, entry.seamFlags());
                yield true;
            }
            default -> false;
        };
    }

    private static boolean isValidEntityBox(AABB box) {
        double minX = box.minX;
        double minY = box.minY;
        double minZ = box.minZ;
        double maxX = box.maxX;
        double maxY = box.maxY;
        double maxZ = box.maxZ;
        return Double.isFinite(minX) && Double.isFinite(maxX)
            && Double.isFinite(minY) && Double.isFinite(maxY)
            && Double.isFinite(minZ) && Double.isFinite(maxZ)
            && (minX + EPSILON <= maxX - EPSILON)
            && (minY + EPSILON <= maxY - EPSILON)
            && (minZ + EPSILON <= maxZ - EPSILON);
    }

    private static void writeAabb(MemorySegment seg, AABB box) {
        seg.set(ValueLayout.JAVA_DOUBLE, 0L, box.minX);
        seg.set(ValueLayout.JAVA_DOUBLE, 8L, box.minY);
        seg.set(ValueLayout.JAVA_DOUBLE, 16L, box.minZ);
        seg.set(ValueLayout.JAVA_DOUBLE, 24L, box.maxX);
        seg.set(ValueLayout.JAVA_DOUBLE, 32L, box.maxY);
        seg.set(ValueLayout.JAVA_DOUBLE, 40L, box.maxZ);
    }

    private static int toNativeAxis(Direction.Axis axis) {
        return switch (axis) {
            case X -> SpatialV2Layouts.ANVIL_AXIS_X;
            case Y -> SpatialV2Layouts.ANVIL_AXIS_Y;
            case Z -> SpatialV2Layouts.ANVIL_AXIS_Z;
        };
    }

    private static void recordStats(MemorySegment statsSeg) {
        accMovements.add(statsSeg.get(ValueLayout.JAVA_LONG, 0L));
        accAxisSweeps.add(statsSeg.get(ValueLayout.JAVA_LONG, 8L));
        accShapesVisited.add(statsSeg.get(ValueLayout.JAVA_LONG, 16L));
        accBoxesTested.add(statsSeg.get(ValueLayout.JAVA_LONG, 24L));
        accSimdVectors.add(statsSeg.get(ValueLayout.JAVA_LONG, 32L));
        lastSimdLevel.set(statsSeg.get(ValueLayout.JAVA_LONG, 40L));
    }
}
