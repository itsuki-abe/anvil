package dev.itsuki.anvil.spatial.v2;

import it.unimi.dsi.fastutil.doubles.DoubleList;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.CubeVoxelShape;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class VoxelShapeBoxCache {
    private static final long SLAB_CHUNK_BYTES = 65_536L;
    private static final int MAX_POOLED_CHUNKS = 32;

    private static final Object SLAB_LOCK = new Object();
    private static final List<Arena> POOLED_ARENAS = new ArrayList<>();
    private static MemorySegment currentChunkSegment;
    private static long currentChunkOffset;

    private static final Map<VoxelShape, VoxelShapeCacheEntry> STANDALONE_CACHE =
        Collections.synchronizedMap(new WeakHashMap<>());

    private VoxelShapeBoxCache() {}

    public static VoxelShapeCacheEntry getOrBuildStandalone(VoxelShape shape) {
        if (shape instanceof AnvilCachedVoxelShape cached && cached.anvilGetMoveState() == 0) {
            return cached.anvilGetOrBuildBaseCacheEntry();
        }
        VoxelShapeCacheEntry existing = STANDALONE_CACHE.get(shape);
        if (existing != null) {
            return existing;
        }
        VoxelShapeCacheEntry built = buildEntry(shape, null);
        STANDALONE_CACHE.put(shape, built);
        return built;
    }

    public static VoxelShapeCacheEntry buildEntry(VoxelShape shape, DiscreteVoxelShape discrete) {
        if (shape == null) {
            return VoxelShapeCacheEntry.UNSUPPORTED;
        }
        if (shape.isEmpty()) {
            return VoxelShapeCacheEntry.EMPTY;
        }

        DoubleList xsList = shape.getCoords(Direction.Axis.X);
        DoubleList ysList = shape.getCoords(Direction.Axis.Y);
        DoubleList zsList = shape.getCoords(Direction.Axis.Z);
        if (xsList == null || ysList == null || zsList == null) {
            return VoxelShapeCacheEntry.UNSUPPORTED;
        }

        int nx = xsList.size() - 1;
        int ny = ysList.size() - 1;
        int nz = zsList.size() - 1;
        if (nx <= 0 || ny <= 0 || nz <= 0) {
            return VoxelShapeCacheEntry.UNSUPPORTED;
        }
        if (discrete != null && (discrete.getXSize() != nx || discrete.getYSize() != ny || discrete.getZSize() != nz)) {
            return VoxelShapeCacheEntry.UNSUPPORTED;
        }
        if (shape instanceof CubeVoxelShape) {
            if (!isPowerOfTwo(nx) || !isPowerOfTwo(ny) || !isPowerOfTwo(nz)) {
                return VoxelShapeCacheEntry.UNSUPPORTED;
            }
        }

        if (nx == 1 && ny == 1 && nz == 1) {
            double x0 = xsList.getDouble(0);
            double x1 = xsList.getDouble(1);
            double y0 = ysList.getDouble(0);
            double y1 = ysList.getDouble(1);
            double z0 = zsList.getDouble(0);
            double z1 = zsList.getDouble(1);
            if (!isStrictlyIncreasingPair(x0, x1)
                || !isStrictlyIncreasingPair(y0, y1)
                || !isStrictlyIncreasingPair(z0, z1)) {
                return VoxelShapeCacheEntry.UNSUPPORTED;
            }
            return VoxelShapeCacheEntry.singleBox(x0, y0, z0, x1, y1, z1);
        }

        double[] xs = copyAndValidateMonotonic(xsList);
        if (xs == null) {
            return VoxelShapeCacheEntry.UNSUPPORTED;
        }
        double[] ys = copyAndValidateMonotonic(ysList);
        if (ys == null) {
            return VoxelShapeCacheEntry.UNSUPPORTED;
        }
        double[] zs = copyAndValidateMonotonic(zsList);
        if (zs == null) {
            return VoxelShapeCacheEntry.UNSUPPORTED;
        }

        BoxCollector collector = new BoxCollector();
        if (discrete != null) {
            discrete.forAllBoxes((ix0, iy0, iz0, ix1, iy1, iz1) -> {
                if (ix1 - ix0 > 1) {
                    collector.seamFlags |= SpatialV2Layouts.ANVIL_SHAPE_FLAG_SEAM_X;
                }
                if (iy1 - iy0 > 1) {
                    collector.seamFlags |= SpatialV2Layouts.ANVIL_SHAPE_FLAG_SEAM_Y;
                }
                if (iz1 - iz0 > 1) {
                    collector.seamFlags |= SpatialV2Layouts.ANVIL_SHAPE_FLAG_SEAM_Z;
                }
                collector.add(xs[ix0], ys[iy0], zs[iz0], xs[ix1], ys[iy1], zs[iz1]);
            }, true);
        } else {
            shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
                if (hasInteriorCoord(xs, x0, x1)) {
                    collector.seamFlags |= SpatialV2Layouts.ANVIL_SHAPE_FLAG_SEAM_X;
                }
                if (hasInteriorCoord(ys, y0, y1)) {
                    collector.seamFlags |= SpatialV2Layouts.ANVIL_SHAPE_FLAG_SEAM_Y;
                }
                if (hasInteriorCoord(zs, z0, z1)) {
                    collector.seamFlags |= SpatialV2Layouts.ANVIL_SHAPE_FLAG_SEAM_Z;
                }
                collector.add(x0, y0, z0, x1, y1, z1);
            });
        }

        int count = collector.count;
        if (count == 0) {
            return VoxelShapeCacheEntry.EMPTY;
        }
        if (count == 1 && collector.seamFlags == 0) {
            double[] d = collector.coords;
            return VoxelShapeCacheEntry.singleBox(d[0], d[1], d[2], d[3], d[4], d[5]);
        }
        return allocateMultiSoa(collector.coords, count, collector.seamFlags);
    }

    private static VoxelShapeCacheEntry allocateMultiSoa(double[] packedBoxes, int boxCount, int seamFlags) {
        int paddedCap = (boxCount + 3) & ~3;
        long arrayBytes = alignUp((long) paddedCap * Double.BYTES, SpatialV2Layouts.SIMD_BYTE_ALIGNMENT);
        long viewBytes = alignUp(SpatialV2Layouts.VOXEL_SOA_VIEW_LAYOUT.byteSize(), SpatialV2Layouts.SIMD_BYTE_ALIGNMENT);
        long totalBytes = Math.addExact(viewBytes, Math.multiplyExact(6L, arrayBytes));

        MemorySegment base = allocateAlignedSlice(totalBytes);
        MemorySegment viewSeg = base.asSlice(0L, SpatialV2Layouts.VOXEL_SOA_VIEW_LAYOUT.byteSize());
        MemorySegment minXSeg = base.asSlice(viewBytes, (long) paddedCap * Double.BYTES);
        MemorySegment minYSeg = base.asSlice(viewBytes + arrayBytes, (long) paddedCap * Double.BYTES);
        MemorySegment minZSeg = base.asSlice(viewBytes + 2L * arrayBytes, (long) paddedCap * Double.BYTES);
        MemorySegment maxXSeg = base.asSlice(viewBytes + 3L * arrayBytes, (long) paddedCap * Double.BYTES);
        MemorySegment maxYSeg = base.asSlice(viewBytes + 4L * arrayBytes, (long) paddedCap * Double.BYTES);
        MemorySegment maxZSeg = base.asSlice(viewBytes + 5L * arrayBytes, (long) paddedCap * Double.BYTES);

        minXSeg.fill((byte) 0);
        minYSeg.fill((byte) 0);
        minZSeg.fill((byte) 0);
        maxXSeg.fill((byte) 0);
        maxYSeg.fill((byte) 0);
        maxZSeg.fill((byte) 0);

        for (int i = 0; i < boxCount; i++) {
            int off = i * 6;
            long byteOff = (long) i << 3;
            minXSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, packedBoxes[off]);
            minYSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, packedBoxes[off + 1]);
            minZSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, packedBoxes[off + 2]);
            maxXSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, packedBoxes[off + 3]);
            maxYSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, packedBoxes[off + 4]);
            maxZSeg.set(ValueLayout.JAVA_DOUBLE, byteOff, packedBoxes[off + 5]);
        }

        viewSeg.set(ValueLayout.ADDRESS, 0L, minXSeg);
        viewSeg.set(ValueLayout.ADDRESS, 8L, minYSeg);
        viewSeg.set(ValueLayout.ADDRESS, 16L, minZSeg);
        viewSeg.set(ValueLayout.ADDRESS, 24L, maxXSeg);
        viewSeg.set(ValueLayout.ADDRESS, 32L, maxYSeg);
        viewSeg.set(ValueLayout.ADDRESS, 40L, maxZSeg);
        viewSeg.set(ValueLayout.JAVA_INT, 48L, boxCount);
        viewSeg.set(ValueLayout.JAVA_INT, 52L, paddedCap);

        double outerMinX = Double.POSITIVE_INFINITY;
        double outerMinY = Double.POSITIVE_INFINITY;
        double outerMinZ = Double.POSITIVE_INFINITY;
        double outerMaxX = Double.NEGATIVE_INFINITY;
        double outerMaxY = Double.NEGATIVE_INFINITY;
        double outerMaxZ = Double.NEGATIVE_INFINITY;
        double[] exactBoxes = new double[boxCount * 6];
        System.arraycopy(packedBoxes, 0, exactBoxes, 0, boxCount * 6);
        for (int i = 0; i < boxCount; i++) {
            int off = i * 6;
            if (exactBoxes[off] < outerMinX) outerMinX = exactBoxes[off];
            if (exactBoxes[off + 1] < outerMinY) outerMinY = exactBoxes[off + 1];
            if (exactBoxes[off + 2] < outerMinZ) outerMinZ = exactBoxes[off + 2];
            if (exactBoxes[off + 3] > outerMaxX) outerMaxX = exactBoxes[off + 3];
            if (exactBoxes[off + 4] > outerMaxY) outerMaxY = exactBoxes[off + 4];
            if (exactBoxes[off + 5] > outerMaxZ) outerMaxZ = exactBoxes[off + 5];
        }

        return VoxelShapeCacheEntry.multiSoa(
            viewSeg,
            seamFlags,
            outerMinX,
            outerMinY,
            outerMinZ,
            outerMaxX,
            outerMaxY,
            outerMaxZ,
            exactBoxes
        );
    }

    private static MemorySegment allocateAlignedSlice(long bytes) {
        if (bytes <= SLAB_CHUNK_BYTES / 2) {
            synchronized (SLAB_LOCK) {
                if (currentChunkSegment != null) {
                    long alignedOff = alignUp(currentChunkOffset, SpatialV2Layouts.SIMD_BYTE_ALIGNMENT);
                    if (alignedOff + bytes <= SLAB_CHUNK_BYTES) {
                        MemorySegment sub = currentChunkSegment.asSlice(alignedOff, bytes);
                        currentChunkOffset = alignedOff + bytes;
                        return sub;
                    }
                }
                if (POOLED_ARENAS.size() < MAX_POOLED_CHUNKS) {
                    Arena nextArena = Arena.ofAuto();
                    MemorySegment nextSeg = nextArena.allocate(SLAB_CHUNK_BYTES, SpatialV2Layouts.SIMD_BYTE_ALIGNMENT);
                    POOLED_ARENAS.add(nextArena);
                    currentChunkSegment = nextSeg;
                    currentChunkOffset = bytes;
                    return nextSeg.asSlice(0L, bytes);
                }
            }
        }
        Arena dedicated = Arena.ofAuto();
        return dedicated.allocate(bytes, SpatialV2Layouts.SIMD_BYTE_ALIGNMENT);
    }

    private static long alignUp(long value, long alignment) {
        long mask = alignment - 1L;
        return (value + mask) & ~mask;
    }

    private static boolean isPowerOfTwo(int v) {
        return v > 0 && (v & (v - 1)) == 0;
    }

    private static boolean isStrictlyIncreasingPair(double a, double b) {
        return Double.isFinite(a) && Double.isFinite(b) && a < b;
    }

    private static double[] copyAndValidateMonotonic(DoubleList list) {
        int n = list.size();
        if (n < 2) {
            return null;
        }
        double[] arr = new double[n];
        double prev = list.getDouble(0);
        if (!Double.isFinite(prev)) {
            return null;
        }
        arr[0] = prev;
        for (int i = 1; i < n; i++) {
            double cur = list.getDouble(i);
            if (!Double.isFinite(cur) || !(prev < cur)) {
                return null;
            }
            arr[i] = cur;
            prev = cur;
        }
        return arr;
    }

    private static boolean hasInteriorCoord(double[] coords, double lo, double hi) {
        for (int i = 1; i < coords.length - 1; i++) {
            double c = coords[i];
            if (lo < c && c < hi) {
                return true;
            }
        }
        return false;
    }

    private static final class BoxCollector {
        double[] coords = new double[24];
        int count;
        int seamFlags;

        void add(double x0, double y0, double z0, double x1, double y1, double z1) {
            int needed = (count + 1) * 6;
            if (needed > coords.length) {
                double[] next = new double[coords.length * 2];
                System.arraycopy(coords, 0, next, 0, count * 6);
                coords = next;
            }
            int off = count * 6;
            coords[off] = x0;
            coords[off + 1] = y0;
            coords[off + 2] = z0;
            coords[off + 3] = x1;
            coords[off + 4] = y1;
            coords[off + 5] = z1;
            count++;
        }
    }
}
