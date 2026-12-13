package dev.itsuki.anvil.spatial.v2;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

public final class VoxelShapeCacheEntry {
    public static final int KIND_UNSUPPORTED = -1;
    public static final int KIND_EMPTY = 0;
    public static final int KIND_SINGLE_BOX = 1;
    public static final int KIND_MULTI_SOA = 2;

    public static final VoxelShapeCacheEntry UNSUPPORTED = new VoxelShapeCacheEntry(
        KIND_UNSUPPORTED,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        MemorySegment.NULL,
        0L,
        null,
        0,
        0
    );

    public static final VoxelShapeCacheEntry EMPTY = new VoxelShapeCacheEntry(
        KIND_EMPTY,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        MemorySegment.NULL,
        0L,
        null,
        0,
        0
    );

    private final int kind;
    private final double minX;
    private final double minY;
    private final double minZ;
    private final double maxX;
    private final double maxY;
    private final double maxZ;
    private final MemorySegment soaViewSegment;
    private final long soaViewAddress;
    @SuppressWarnings("unused")
    private final Arena anchorArena;
    private final int boxCount;
    private final int seamFlags;

    private VoxelShapeCacheEntry(
        int kind,
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ,
        MemorySegment soaViewSegment,
        long soaViewAddress,
        Arena anchorArena,
        int boxCount,
        int seamFlags
    ) {
        this.kind = kind;
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
        this.soaViewSegment = soaViewSegment;
        this.soaViewAddress = soaViewAddress;
        this.anchorArena = anchorArena;
        this.boxCount = boxCount;
        this.seamFlags = seamFlags;
    }

    public static VoxelShapeCacheEntry singleBox(
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ
    ) {
        return new VoxelShapeCacheEntry(
            KIND_SINGLE_BOX,
            minX,
            minY,
            minZ,
            maxX,
            maxY,
            maxZ,
            MemorySegment.NULL,
            0L,
            null,
            1,
            0
        );
    }

    public static VoxelShapeCacheEntry multiSoa(
        MemorySegment soaViewSegment,
        Arena anchorArena,
        int boxCount,
        int seamFlags
    ) {
        return new VoxelShapeCacheEntry(
            KIND_MULTI_SOA,
            0.0,
            0.0,
            0.0,
            0.0,
            0.0,
            0.0,
            soaViewSegment,
            soaViewSegment.address(),
            anchorArena,
            boxCount,
            seamFlags
        );
    }

    public int kind() {
        return kind;
    }

    public double minX() {
        return minX;
    }

    public double minY() {
        return minY;
    }

    public double minZ() {
        return minZ;
    }

    public double maxX() {
        return maxX;
    }

    public double maxY() {
        return maxY;
    }

    public double maxZ() {
        return maxZ;
    }

    public MemorySegment soaViewSegment() {
        return soaViewSegment;
    }

    public long soaViewAddress() {
        return soaViewAddress;
    }

    public int boxCount() {
        return boxCount;
    }

    public int seamFlags() {
        return seamFlags;
    }
}
