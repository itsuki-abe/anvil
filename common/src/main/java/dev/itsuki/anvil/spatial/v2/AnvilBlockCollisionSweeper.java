package dev.itsuki.anvil.spatial.v2;

import java.lang.ref.Reference;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class AnvilBlockCollisionSweeper {
    private static final double EPSILON = 1.0E-7;
    private static final double COALESCING_BAND = 2.0E-7;
    private static final double MAX_SWEEP_AXIS_SPAN = 128.0;
    private static final long MAX_SWEEP_VOLUME_CELLS = 65_536L;

    private static final class SweeperScratch {
        final long[] chunkKeys = new long[4];
        final boolean[] chunkResolved = new boolean[4];
        final BlockGetter[] blockGetters = new BlockGetter[4];
        final ChunkAccess[] chunkAccesses = new ChunkAccess[4];
        final BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
        int nextSlot;
        boolean busy;

        void reset() {
            Arrays.fill(this.chunkResolved, false);
            Arrays.fill(this.blockGetters, null);
            Arrays.fill(this.chunkAccesses, null);
            this.nextSlot = 0;
        }

        int resolveChunkSlot(CollisionGetter collisionGetter, int cx, int cz) {
            long key = ChunkPos.pack(cx, cz);
            for (int i = 0; i < 4; i++) {
                if (this.chunkResolved[i] && this.chunkKeys[i] == key) {
                    return i;
                }
            }
            int slot = this.nextSlot;
            this.nextSlot = (slot + 1) & 3;
            BlockGetter getter = collisionGetter.getChunkForCollisions(cx, cz);
            this.chunkKeys[slot] = key;
            this.chunkResolved[slot] = true;
            this.blockGetters[slot] = getter;
            this.chunkAccesses[slot] = (getter instanceof ChunkAccess ca) ? ca : null;
            return slot;
        }
    }

    private static final ThreadLocal<SweeperScratch> SWEEPER_SCRATCH =
        ThreadLocal.withInitial(SweeperScratch::new);

    private AnvilBlockCollisionSweeper() {}

    public static Vec3 tryCollideBoundingBox(
        Entity entity,
        Vec3 movement,
        AABB entityBox,
        Level level,
        List<VoxelShape> entityCollisions
    ) {
        if (movement == null || entityBox == null || level == null || entityCollisions == null) {
            return null;
        }
        if (!isEligibleSweep(movement, entityBox)) {
            return null;
        }
        SpatialV2Native nativeApi = SpatialV2Native.tryResolveRuntime();
        if (nativeApi == null) {
            return null;
        }
        AABB sweptBox = entityBox.expandTowards(movement);
        if (entity != null) {
            WorldBorder border = level.getWorldBorder();
            if (border != null && border.isInsideCloseToBorder(entity, sweptBox)) {
                return null;
            }
        }
        CollisionContext context = (entity == null) ? CollisionContext.empty() : CollisionContext.of(entity);
        return tryCollideBoundingBoxWith(
            nativeApi,
            context,
            movement,
            entityBox,
            sweptBox,
            level,
            entityCollisions
        );
    }

    public static Vec3 tryCollideBoundingBox(
        CollisionContext context,
        Vec3 movement,
        AABB entityBox,
        Level level,
        List<VoxelShape> entityCollisions
    ) {
        if (context == null || movement == null || entityBox == null || level == null || entityCollisions == null) {
            return null;
        }
        if (!isEligibleSweep(movement, entityBox)) {
            return null;
        }
        SpatialV2Native nativeApi = SpatialV2Native.tryResolveRuntime();
        if (nativeApi == null) {
            return null;
        }
        AABB sweptBox = entityBox.expandTowards(movement);
        return tryCollideBoundingBoxWith(
            nativeApi,
            context,
            movement,
            entityBox,
            sweptBox,
            level,
            entityCollisions
        );
    }

    private static boolean isEligibleSweep(Vec3 movement, AABB entityBox) {
        if (!SpatialV2Dispatcher.isValidEntityBoxForSweep(entityBox)) {
            return false;
        }
        double mx = movement.x;
        double my = movement.y;
        double mz = movement.z;
        if (!Double.isFinite(mx) || !Double.isFinite(my) || !Double.isFinite(mz)) {
            return false;
        }
        return Math.abs(mx) <= MAX_SWEEP_AXIS_SPAN
            && Math.abs(my) <= MAX_SWEEP_AXIS_SPAN
            && Math.abs(mz) <= MAX_SWEEP_AXIS_SPAN;
    }

    public static Vec3 tryCollideBoundingBoxWith(
        SpatialV2Native nativeApi,
        CollisionContext context,
        Vec3 movement,
        AABB entityBox,
        AABB sweptBox,
        CollisionGetter collisionGetter,
        List<VoxelShape> entityCollisions
    ) {
        if (nativeApi == null
            || context == null
            || movement == null
            || entityBox == null
            || sweptBox == null
            || collisionGetter == null
            || entityCollisions == null) {
            return null;
        }
        if (!isEligibleSweep(movement, entityBox)) {
            return null;
        }

        int minX = Mth.floor(sweptBox.minX - EPSILON) - 1;
        int maxX = Mth.floor(sweptBox.maxX + EPSILON) + 1;
        int minY = Mth.floor(sweptBox.minY - EPSILON) - 1;
        int maxY = Mth.floor(sweptBox.maxY + EPSILON) + 1;
        int minZ = Mth.floor(sweptBox.minZ - EPSILON) - 1;
        int maxZ = Mth.floor(sweptBox.maxZ + EPSILON) + 1;

        long spanX = (long) maxX - (long) minX + 1L;
        long spanY = (long) maxY - (long) minY + 1L;
        long spanZ = (long) maxZ - (long) minZ + 1L;
        if (spanX <= 0L || spanY <= 0L || spanZ <= 0L || spanX * spanY * spanZ > MAX_SWEEP_VOLUME_CELLS) {
            return null;
        }

        SweeperScratch localSweeper = SWEEPER_SCRATCH.get();
        if (localSweeper.busy) {
            localSweeper = new SweeperScratch();
        }
        SpatialV2Dispatcher.Scratch scratch = SpatialV2Dispatcher.acquireThreadScratch();

        localSweeper.busy = true;
        localSweeper.reset();
        scratch.busy = true;

        try {
            scratch.resetBatch();
            int stagedCount = 0;

            int entityColCount = entityCollisions.size();
            if (entityColCount > 0) {
                if (!SpatialV2Dispatcher.stageShapeListIntoScratch(scratch, entityCollisions, entityColCount)) {
                    return null;
                }
                stagedCount += entityColCount;
            }

            double sMinX = sweptBox.minX;
            double sMinY = sweptBox.minY;
            double sMinZ = sweptBox.minZ;
            double sMaxX = sweptBox.maxX;
            double sMaxY = sweptBox.maxY;
            double sMaxZ = sweptBox.maxZ;
            boolean sweptWide = (sMaxX - sMinX > COALESCING_BAND)
                && (sMaxY - sMinY > COALESCING_BAND)
                && (sMaxZ - sMinZ > COALESCING_BAND);

            VoxelShape lazyEntityShape = null;
            BlockPos.MutableBlockPos mPos = localSweeper.mutablePos;
            VoxelShape fullBlockShape = Shapes.block();
            VoxelShape emptyShape = Shapes.empty();

            for (int bz = minZ; bz <= maxZ; bz++) {
                int zEdge = (bz == minZ || bz == maxZ) ? 1 : 0;
                int cz = SectionPos.blockToSectionCoord(bz);
                int lz = bz & 15;

                for (int by = minY; by <= maxY; by++) {
                    int yzEdge = zEdge + ((by == minY || by == maxY) ? 1 : 0);
                    int ly = by & 15;

                    for (int bx = minX; bx <= maxX; bx++) {
                        int edgeCount = yzEdge + ((bx == minX || bx == maxX) ? 1 : 0);
                        if (edgeCount == 3) {
                            continue;
                        }

                        int cx = SectionPos.blockToSectionCoord(bx);
                        int slot = localSweeper.resolveChunkSlot(collisionGetter, cx, cz);
                        BlockGetter blockGetter = localSweeper.blockGetters[slot];
                        if (blockGetter == null) {
                            bx = Math.min(maxX, (cx << 4) + 15);
                            continue;
                        }

                        BlockState state;
                        ChunkAccess chunkAccess = localSweeper.chunkAccesses[slot];
                        if (chunkAccess != null) {
                            int minWorldY = chunkAccess.getMinY();
                            int relY = by - minWorldY;
                            if (relY < 0 || relY >= chunkAccess.getHeight()) {
                                bx = Math.min(maxX, (cx << 4) + 15);
                                continue;
                            }
                            LevelChunkSection[] sections = chunkAccess.getSections();
                            int secIdx = relY >> 4;
                            if (secIdx < 0 || secIdx >= sections.length) {
                                bx = Math.min(maxX, (cx << 4) + 15);
                                continue;
                            }
                            LevelChunkSection section = sections[secIdx];
                            if (section == null || section.hasOnlyAir()) {
                                bx = Math.min(maxX, (cx << 4) + 15);
                                continue;
                            }
                            state = section.getBlockState(bx & 15, ly, lz);
                        } else {
                            mPos.set(bx, by, bz);
                            state = blockGetter.getBlockState(mPos);
                        }

                        if (state.isAir()) {
                            continue;
                        }
                        if (edgeCount == 1 && !state.hasLargeCollisionShape()) {
                            continue;
                        }
                        if (edgeCount == 2 && !state.is(Blocks.MOVING_PISTON)) {
                            continue;
                        }

                        mPos.set(bx, by, bz);
                        VoxelShape shape = context.getCollisionShape(state, collisionGetter, mPos);
                        if (shape == emptyShape) {
                            continue;
                        }

                        double ox = (double) bx;
                        double oy = (double) by;
                        double oz = (double) bz;

                        if (shape == fullBlockShape) {
                            double x1 = ox + 1.0;
                            double y1 = oy + 1.0;
                            double z1 = oz + 1.0;
                            if (sMinX < x1 && sMaxX > ox
                                && sMinY < y1 && sMaxY > oy
                                && sMinZ < z1 && sMaxZ > oz) {
                                scratch.appendSingleBox(ox, oy, oz, x1, y1, z1);
                                stagedCount++;
                            }
                            continue;
                        }

                        VoxelShapeCacheEntry baseEntry = null;
                        if (shape instanceof AnvilCachedVoxelShape cachedShape) {
                            if (cachedShape.anvilGetMoveState() == 0) {
                                baseEntry = cachedShape.anvilGetOrBuildBaseCacheEntry();
                            }
                        } else {
                            baseEntry = VoxelShapeBoxCache.getOrBuildStandalone(shape);
                        }

                        if (baseEntry == null) {
                            VoxelShape moved = shape.move(ox, oy, oz);
                            if (moved.isEmpty()) {
                                continue;
                            }
                            if (lazyEntityShape == null) {
                                lazyEntityShape = Shapes.create(sweptBox);
                            }
                            if (Shapes.joinIsNotEmpty(moved, lazyEntityShape, BooleanOp.AND)) {
                                if (!SpatialV2Dispatcher.stageSingleShapeIntoScratch(scratch, moved)) {
                                    return null;
                                }
                                stagedCount++;
                            }
                            continue;
                        }

                        int kind = baseEntry.kind();
                        if (kind == VoxelShapeCacheEntry.KIND_EMPTY) {
                            continue;
                        }
                        if (kind == VoxelShapeCacheEntry.KIND_UNSUPPORTED) {
                            return null;
                        }

                        if (kind == VoxelShapeCacheEntry.KIND_SINGLE_BOX) {
                            double x0 = baseEntry.minX() + ox;
                            double y0 = baseEntry.minY() + oy;
                            double z0 = baseEntry.minZ() + oz;
                            double x1 = baseEntry.maxX() + ox;
                            double y1 = baseEntry.maxY() + oy;
                            double z1 = baseEntry.maxZ() + oz;

                            if (x1 < sMinX - COALESCING_BAND || sMaxX < x0 - COALESCING_BAND
                                || y1 < sMinY - COALESCING_BAND || sMaxY < y0 - COALESCING_BAND
                                || z1 < sMinZ - COALESCING_BAND || sMaxZ < z0 - COALESCING_BAND) {
                                continue;
                            }

                            boolean intersects;
                            if (sweptWide
                                && (x1 - x0 > COALESCING_BAND)
                                && (y1 - y0 > COALESCING_BAND)
                                && (z1 - z0 > COALESCING_BAND)
                                && x1 > sMinX + COALESCING_BAND && sMaxX > x0 + COALESCING_BAND
                                && y1 > sMinY + COALESCING_BAND && sMaxY > y0 + COALESCING_BAND
                                && z1 > sMinZ + COALESCING_BAND && sMaxZ > z0 + COALESCING_BAND) {
                                intersects = true;
                            } else {
                                if (lazyEntityShape == null) {
                                    lazyEntityShape = Shapes.create(sweptBox);
                                }
                                intersects = Shapes.joinIsNotEmpty(
                                    shape.move(ox, oy, oz),
                                    lazyEntityShape,
                                    BooleanOp.AND
                                );
                            }

                            if (intersects) {
                                scratch.appendSingleBox(x0, y0, z0, x1, y1, z1);
                                stagedCount++;
                            }
                            continue;
                        }

                        if (kind == VoxelShapeCacheEntry.KIND_MULTI_SOA) {
                            double outerMinX = baseEntry.minX() + ox;
                            double outerMinY = baseEntry.minY() + oy;
                            double outerMinZ = baseEntry.minZ() + oz;
                            double outerMaxX = baseEntry.maxX() + ox;
                            double outerMaxY = baseEntry.maxY() + oy;
                            double outerMaxZ = baseEntry.maxZ() + oz;

                            if (outerMaxX < sMinX - COALESCING_BAND || sMaxX < outerMinX - COALESCING_BAND
                                || outerMaxY < sMinY - COALESCING_BAND || sMaxY < outerMinY - COALESCING_BAND
                                || outerMaxZ < sMinZ - COALESCING_BAND || sMaxZ < outerMinZ - COALESCING_BAND) {
                                continue;
                            }

                            double[] subBoxes = baseEntry.subBoxes();
                            boolean fastAccepted = false;
                            boolean anyCandidate = false;
                            for (int b = 0; b < subBoxes.length; b += 6) {
                                double x0 = subBoxes[b] + ox;
                                double y0 = subBoxes[b + 1] + oy;
                                double z0 = subBoxes[b + 2] + oz;
                                double x1 = subBoxes[b + 3] + ox;
                                double y1 = subBoxes[b + 4] + oy;
                                double z1 = subBoxes[b + 5] + oz;

                                if (x1 < sMinX - COALESCING_BAND || sMaxX < x0 - COALESCING_BAND
                                    || y1 < sMinY - COALESCING_BAND || sMaxY < y0 - COALESCING_BAND
                                    || z1 < sMinZ - COALESCING_BAND || sMaxZ < z0 - COALESCING_BAND) {
                                    continue;
                                }
                                anyCandidate = true;
                                if (sweptWide
                                    && (x1 - x0 > COALESCING_BAND)
                                    && (y1 - y0 > COALESCING_BAND)
                                    && (z1 - z0 > COALESCING_BAND)
                                    && x1 > sMinX + COALESCING_BAND && sMaxX > x0 + COALESCING_BAND
                                    && y1 > sMinY + COALESCING_BAND && sMaxY > y0 + COALESCING_BAND
                                    && z1 > sMinZ + COALESCING_BAND && sMaxZ > z0 + COALESCING_BAND) {
                                    fastAccepted = true;
                                    break;
                                }
                            }

                            if (!anyCandidate) {
                                continue;
                            }

                            boolean intersects = fastAccepted;
                            if (!intersects) {
                                if (lazyEntityShape == null) {
                                    lazyEntityShape = Shapes.create(sweptBox);
                                }
                                intersects = Shapes.joinIsNotEmpty(
                                    shape.move(ox, oy, oz),
                                    lazyEntityShape,
                                    BooleanOp.AND
                                );
                            }

                            if (intersects) {
                                int flags = ((bx | by | bz) != 0)
                                    ? (SpatialV2Layouts.ANVIL_SHAPE_FLAG_HAS_OFFSET | baseEntry.seamFlags())
                                    : baseEntry.seamFlags();
                                scratch.appendMultiSoa(baseEntry, ox, oy, oz, flags);
                                stagedCount++;
                            }
                        }
                    }
                }
            }

            if (stagedCount == 0) {
                return movement;
            }
            return SpatialV2Dispatcher.executePreStagedMovement(nativeApi, scratch, movement, entityBox);
        } finally {
            Reference.reachabilityFence(scratch);
            Reference.reachabilityFence(entityCollisions);
            scratch.fenceAndReleaseRetainedEntries();
            scratch.busy = false;
            localSweeper.reset();
            localSweeper.busy = false;
        }
    }
}
