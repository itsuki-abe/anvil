package dev.itsuki.anvil.spatialv2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.collect.ImmutableList;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.AnvilWorldArena;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import dev.itsuki.anvil.spatial.v2.AnvilCachedVoxelShape;
import dev.itsuki.anvil.spatial.v2.AnvilSpatialV2StatsSnapshot;
import dev.itsuki.anvil.spatial.v2.SpatialV2Dispatcher;
import dev.itsuki.anvil.spatial.v2.SpatialV2Layouts;
import dev.itsuki.anvil.spatial.v2.SpatialV2Native;
import dev.itsuki.anvil.spatial.v2.VoxelShapeBoxCache;
import dev.itsuki.anvil.spatial.v2.VoxelShapeCacheEntry;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CubeVoxelShape;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.OffsetDoubleList;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.SliceShape;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpatialV2FfmParityTest {

    private static Vec3 vanillaCollideWithShapesReference(Vec3 movement, AABB box, List<VoxelShape> shapes) {
        if (shapes.isEmpty()) {
            return movement;
        }
        Vec3 res = Vec3.ZERO;
        for (Direction.Axis axis : Direction.axisStepOrder(movement)) {
            double d = movement.get(axis);
            if (d != 0.0) {
                double collided = Shapes.collide(axis, box.move(res), shapes, d);
                res = res.with(axis, collided);
            }
        }
        return res;
    }

    private static void assertZeroUlp(double expected, double actual, String context) {
        long eb = Double.doubleToRawLongBits(expected);
        long ab = Double.doubleToRawLongBits(actual);
        if (eb != ab) {
            throw new AssertionError(
                context + ": expected=" + expected + " (0x" + Long.toHexString(eb)
                    + "), actual=" + actual + " (0x" + Long.toHexString(ab) + ")"
            );
        }
    }

    private static void assertZeroUlpVec(Vec3 expected, Vec3 actual, String context) {
        assertNotNull(actual, context);
        assertZeroUlp(expected.x, actual.x, context + ".x");
        assertZeroUlp(expected.y, actual.y, context + ".y");
        assertZeroUlp(expected.z, actual.z, context + ".z");
    }

    private static VoxelShape buildStraightStair() {
        VoxelShape base = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
        VoxelShape step = Shapes.box(0.5, 0.5, 0.0, 1.0, 1.0, 1.0);
        return Shapes.join(base, step, BooleanOp.OR);
    }

    private static VoxelShape buildCornerStair() {
        VoxelShape base = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
        VoxelShape q1 = Shapes.box(0.5, 0.5, 0.0, 1.0, 1.0, 1.0);
        VoxelShape q2 = Shapes.box(0.0, 0.5, 0.5, 0.5, 1.0, 1.0);
        return Shapes.join(Shapes.join(base, q1, BooleanOp.OR), q2, BooleanOp.OR);
    }

    private static VoxelShape buildConnectedFence() {
        VoxelShape post = Shapes.box(0.375, 0.0, 0.375, 0.625, 1.5, 0.625);
        VoxelShape north = Shapes.box(0.375, 0.0, 0.0, 0.625, 1.5, 0.375);
        VoxelShape east = Shapes.box(0.625, 0.0, 0.375, 1.0, 1.5, 0.625);
        return Shapes.join(Shapes.join(post, north, BooleanOp.OR), east, BooleanOp.OR);
    }

    private static VoxelShape buildConnectedWall() {
        VoxelShape post = Shapes.box(0.25, 0.0, 0.25, 0.75, 1.5, 0.75);
        VoxelShape south = Shapes.box(0.3125, 0.0, 0.75, 0.6875, 1.5, 1.0);
        VoxelShape west = Shapes.box(0.0, 0.0, 0.3125, 0.25, 1.5, 0.6875);
        return Shapes.join(Shapes.join(post, south, BooleanOp.OR), west, BooleanOp.OR);
    }

    private static VoxelShape buildCauldron() {
        VoxelShape outer = Shapes.block();
        VoxelShape hollow = Shapes.join(
            Shapes.box(0.125, 0.25, 0.125, 0.875, 1.0, 0.875),
            Shapes.join(
                Shapes.box(0.0, 0.0, 0.25, 1.0, 0.1875, 0.75),
                Shapes.box(0.25, 0.0, 0.0, 0.75, 0.1875, 1.0),
                BooleanOp.OR
            ),
            BooleanOp.OR
        );
        return Shapes.join(outer, hollow, BooleanOp.ONLY_FIRST);
    }

    private static final class DuckCachedVoxelShape extends VoxelShape implements AnvilCachedVoxelShape {
        private final VoxelShape delegate;
        private volatile VoxelShapeCacheEntry baseCacheEntry;
        private VoxelShape moveSource;
        private double moveX;
        private double moveY;
        private double moveZ;
        private byte moveState;

        DuckCachedVoxelShape(VoxelShape delegate) {
            super( extractDiscrete(delegate) );
            this.delegate = delegate;
        }

        private static DiscreteVoxelShape extractDiscrete(VoxelShape s) {
            int nx = Math.max(1, s.getCoords(Direction.Axis.X).size() - 1);
            int ny = Math.max(1, s.getCoords(Direction.Axis.Y).size() - 1);
            int nz = Math.max(1, s.getCoords(Direction.Axis.Z).size() - 1);
            BitSetDiscreteVoxelShape bs = new BitSetDiscreteVoxelShape(nx, ny, nz);
            DoubleList xs = s.getCoords(Direction.Axis.X);
            DoubleList ys = s.getCoords(Direction.Axis.Y);
            DoubleList zs = s.getCoords(Direction.Axis.Z);
            s.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
                for (int ix = 0; ix < nx; ix++) {
                    double cx = 0.5 * (xs.getDouble(ix) + xs.getDouble(ix + 1));
                    if (cx < x0 || cx > x1) continue;
                    for (int iy = 0; iy < ny; iy++) {
                        double cy = 0.5 * (ys.getDouble(iy) + ys.getDouble(iy + 1));
                        if (cy < y0 || cy > y1) continue;
                        for (int iz = 0; iz < nz; iz++) {
                            double cz = 0.5 * (zs.getDouble(iz) + zs.getDouble(iz + 1));
                            if (cz >= z0 && cz <= z1) {
                                bs.fill(ix, iy, iz);
                            }
                        }
                    }
                }
            });
            return bs;
        }

        @Override
        public DoubleList getCoords(Direction.Axis axis) {
            if (this.moveState == 1 && this.moveSource != null) {
                double off = switch (axis) {
                    case X -> moveX;
                    case Y -> moveY;
                    case Z -> moveZ;
                };
                return new OffsetDoubleList(this.moveSource.getCoords(axis), off);
            }
            return delegate.getCoords(axis);
        }

        DuckCachedVoxelShape moveDuck(double dx, double dy, double dz) {
            VoxelShape movedDelegate = this.delegate.move(dx, dy, dz);
            DuckCachedVoxelShape moved = new DuckCachedVoxelShape(movedDelegate);
            if (this.moveState == 0) {
                moved.anvilInitMovedFrom(this, dx, dy, dz);
            } else {
                moved.anvilMarkNestedMove();
            }
            return moved;
        }

        @Override
        public VoxelShapeCacheEntry anvilGetOrBuildBaseCacheEntry() {
            VoxelShapeCacheEntry cur = this.baseCacheEntry;
            if (cur != null) {
                return cur;
            }
            VoxelShapeCacheEntry built = VoxelShapeBoxCache.buildEntry(this, this.shape);
            this.baseCacheEntry = built;
            return built;
        }

        @Override
        public byte anvilGetMoveState() {
            return this.moveState;
        }

        @Override
        public boolean anvilStageInto(SpatialV2Dispatcher.Scratch scratch) {
            if (this.moveState == 1 && this.moveSource instanceof AnvilCachedVoxelShape src) {
                VoxelShapeCacheEntry base = src.anvilGetOrBuildBaseCacheEntry();
                return switch (base.kind()) {
                    case VoxelShapeCacheEntry.KIND_EMPTY -> {
                        scratch.appendEmptyShape();
                        yield true;
                    }
                    case VoxelShapeCacheEntry.KIND_SINGLE_BOX -> {
                        scratch.appendSingleBox(
                            base.minX() + moveX,
                            base.minY() + moveY,
                            base.minZ() + moveZ,
                            base.maxX() + moveX,
                            base.maxY() + moveY,
                            base.maxZ() + moveZ
                        );
                        yield true;
                    }
                    case VoxelShapeCacheEntry.KIND_MULTI_SOA -> {
                        scratch.appendMultiSoa(
                            base,
                            moveX,
                            moveY,
                            moveZ,
                            SpatialV2Layouts.ANVIL_SHAPE_FLAG_HAS_OFFSET | base.seamFlags()
                        );
                        yield true;
                    }
                    default -> false;
                };
            }
            VoxelShapeCacheEntry entry = anvilGetOrBuildBaseCacheEntry();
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

        @Override
        public void anvilInitMovedFrom(VoxelShape source, double dx, double dy, double dz) {
            this.moveSource = source;
            this.moveX = dx;
            this.moveY = dy;
            this.moveZ = dz;
            this.moveState = (byte) 1;
        }

        @Override
        public void anvilMarkNestedMove() {
            this.moveSource = null;
            this.moveState = (byte) 2;
        }
    }

    @Test
    void manifestDiscoversAllSpatialV2Mixins() {
        ModuleRegistry reg = new ModuleRegistry();
        reg.evaluateEarly(id -> false, k -> null);
        List<String> discovered = reg.discoverDynamicMixins(SpatialV2FfmParityTest.class.getClassLoader(), null);
        assertNotNull(discovered);
        assertTrue(discovered.contains("spatial.VoxelShapeCacheMixin"));
        assertTrue(discovered.contains("spatial.EntityCollisionMixin"));
        assertTrue(discovered.contains("spatial.ShapesCollisionMixin"));
    }

    @Test
    void runtimeAvx2DetectionAndBroadphaseDifferentialParity(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, SpatialV2FfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        SpatialV2Native v2 = SpatialV2Native.bind(loaded.lookup());
        AnvilNative baseNative = AnvilNative.bind(loaded.lookup());

        int hw = v2.hardwareSimdLevel();
        assertEquals(hw, v2.simdLevel());
        if (System.getProperty("os.arch", "").contains("64") && !System.getProperty("os.arch", "").contains("aarch64")) {
            assertEquals(SpatialV2Layouts.ANVIL_SIMD_AVX2, hw);
        }
        assertEquals(AnvilLayouts.ANVIL_ERR_INVALID_ARG, v2.setSimdOverrideRaw(77));

        MemorySegment engine = baseNative.createEngine(0L);
        try {
            MemorySegment world = baseNative.createWorld(engine, 128, 32);
            try (AnvilWorldArena worldArena = new AnvilWorldArena(128);
                 Arena qArena = Arena.ofConfined()) {
                baseNative.bindSoa(world, worldArena.soaViewSegment());

                Random rng = new Random(0x2604_A720_51CEL);
                for (int i = 0; i < 95; i++) {
                    double cx = (rng.nextDouble() - 0.5) * 40.0;
                    double cy = 64.0 + rng.nextDouble() * 16.0;
                    double cz = (rng.nextDouble() - 0.5) * 40.0;
                    worldArena.writeSlotInitial(
                        i,
                        cx - 0.3,
                        cy,
                        cz - 0.3,
                        cx + 0.3,
                        cy + 1.8,
                        cz + 0.3,
                        1L << (i % 6)
                    );
                    long sec = SectionPos.asLong(
                        SectionPos.posToSectionCoord(cx),
                        SectionPos.posToSectionCoord(cy),
                        SectionPos.posToSectionCoord(cz)
                    );
                    baseNative.sectionAddEntity(world, sec, true, i);
                }

                MemorySegment qBox = qArena.allocate(AnvilLayouts.AABB_LAYOUT);
                MemorySegment slotsAvx = qArena.allocate(128L * Integer.BYTES, Integer.BYTES);
                MemorySegment slotsSse = qArena.allocate(128L * Integer.BYTES, Integer.BYTES);
                MemorySegment cntAvx = qArena.allocate(ValueLayout.JAVA_INT);
                MemorySegment cntSse = qArena.allocate(ValueLayout.JAVA_INT);
                MemorySegment stAvx = qArena.allocate(AnvilLayouts.QUERY_STATS_LAYOUT);
                MemorySegment stSse = qArena.allocate(AnvilLayouts.QUERY_STATS_LAYOUT);

                for (int q = 0; q < 100; q++) {
                    double qx = (rng.nextDouble() - 0.5) * 40.0;
                    double qy = 64.0 + rng.nextDouble() * 16.0;
                    double qz = (rng.nextDouble() - 0.5) * 40.0;
                    double r = 2.0 + rng.nextDouble() * 10.0;
                    qBox.set(ValueLayout.JAVA_DOUBLE, 0L, qx - r);
                    qBox.set(ValueLayout.JAVA_DOUBLE, 8L, qy - r);
                    qBox.set(ValueLayout.JAVA_DOUBLE, 16L, qz - r);
                    qBox.set(ValueLayout.JAVA_DOUBLE, 24L, qx + r);
                    qBox.set(ValueLayout.JAVA_DOUBLE, 32L, qy + r);
                    qBox.set(ValueLayout.JAVA_DOUBLE, 40L, qz + r);
                    long mask = (q % 3 == 0) ? 0L : (1L << (q % 6));

                    assertEquals(AnvilLayouts.ANVIL_OK, v2.setSimdOverrideRaw(SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO));
                    assertEquals(AnvilLayouts.ANVIL_OK, baseNative.queryAabbRaw(world, qBox, mask, slotsAvx, 128, cntAvx, stAvx));

                    assertEquals(AnvilLayouts.ANVIL_OK, v2.setSimdOverrideRaw(SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_FORCE_BASELINE));
                    assertEquals(SpatialV2Layouts.ANVIL_SIMD_SCALAR_OR_SSE2, v2.simdLevel());
                    assertEquals(AnvilLayouts.ANVIL_OK, baseNative.queryAabbRaw(world, qBox, mask, slotsSse, 128, cntSse, stSse));

                    int nAvx = cntAvx.get(ValueLayout.JAVA_INT, 0L);
                    int nSse = cntSse.get(ValueLayout.JAVA_INT, 0L);
                    assertEquals(nAvx, nSse);
                    int[] a1 = new int[nAvx];
                    int[] a2 = new int[nSse];
                    for (int k = 0; k < nAvx; k++) {
                        a1[k] = slotsAvx.getAtIndex(ValueLayout.JAVA_INT, k);
                        a2[k] = slotsSse.getAtIndex(ValueLayout.JAVA_INT, k);
                    }
                    assertArrayEquals(a1, a2);
                    assertEquals(AnvilNative.readStats(stAvx), AnvilNative.readStats(stSse));
                }
            } finally {
                v2.setSimdOverrideRaw(SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO);
                baseNative.destroyWorld(world);
            }
        } finally {
            baseNative.destroyEngine(engine);
        }
    }

    @Test
    void zeroUlpParityAcrossComplexShapesBoundariesNaNFaultsAndMultiThreading(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, SpatialV2FfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        SpatialV2Native v2 = SpatialV2Native.bind(loaded.lookup());

        VoxelShape fullBlock = Shapes.block();
        VoxelShape bottomSlab = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
        VoxelShape topSlab = Shapes.box(0.0, 0.5, 0.0, 1.0, 1.0, 1.0);
        VoxelShape stair = buildStraightStair();
        VoxelShape cornerStair = buildCornerStair();
        VoxelShape fence = buildConnectedFence();
        VoxelShape wall = buildConnectedWall();
        VoxelShape cauldron = buildCauldron();
        VoxelShape eighthCube = Shapes.box(0.125, 0.0, 0.125, 0.875, 0.875, 0.875);
        VoxelShape slice = new SliceShape(stair, Direction.Axis.Y, 0);

        DuckCachedVoxelShape duckBlock = new DuckCachedVoxelShape(fullBlock);
        DuckCachedVoxelShape duckStair = new DuckCachedVoxelShape(stair);
        DuckCachedVoxelShape duckFence = new DuckCachedVoxelShape(fence);
        DuckCachedVoxelShape duckCauldron = new DuckCachedVoxelShape(cauldron);
        DuckCachedVoxelShape duckSlab = new DuckCachedVoxelShape(bottomSlab);

        List<VoxelShape> course = new ArrayList<>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                course.add(duckBlock.moveDuck(x, -1.0, z));
            }
        }
        course.add(Shapes.empty());
        course.add(duckStair.moveDuck(1.0, 0.0, 0.0));
        course.add(cornerStair.move(-1.0, 0.0, 1.0));
        course.add(duckFence.moveDuck(0.0, 0.0, 1.0));
        course.add(wall.move(1.0, 0.0, 1.0));
        course.add(duckCauldron.moveDuck(-1.0, 0.0, -1.0));
        course.add(duckSlab.moveDuck(0.0, 0.0, -1.0));
        course.add(topSlab.move(-2.0, 0.0, 0.0));
        course.add(eighthCube.move(2.0, 0.0, -1.0));
        course.add(slice.move(2.0, 0.0, 1.0));
        course.add(duckStair.moveDuck(0.0, 0.0, 2.0).moveDuck(1.0, 0.0, 0.0));
        List<VoxelShape> immutableCourse = ImmutableList.copyOf(course);

        Random rng = new Random(0x5A72_1B00_CAFEL);
        SpatialV2Dispatcher.Scratch scratch = SpatialV2Dispatcher.acquireThreadScratch();

        for (int mode : new int[]{
            SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO,
            SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_FORCE_BASELINE
        }) {
            assertEquals(AnvilLayouts.ANVIL_OK, v2.setSimdOverrideRaw(mode));
            for (int i = 0; i < 1500; i++) {
                double cx = (rng.nextDouble() - 0.5) * 3.6;
                double cy = rng.nextDouble() * 1.6;
                double cz = (rng.nextDouble() - 0.5) * 3.6;
                double hw = 0.15 + rng.nextDouble() * 0.35;
                double hh = 0.4 + rng.nextDouble() * 1.4;
                AABB box = new AABB(cx - hw, cy, cz - hw, cx + hw, cy + hh, cz + hw);

                double dx = (rng.nextDouble() - 0.5) * 2.2;
                double dy = (rng.nextDouble() - 0.5) * 2.2;
                double dz = (rng.nextDouble() - 0.5) * 2.2;
                if (i % 17 == 0) {
                    dz = Math.copySign(Math.abs(dx), dz);
                }
                Vec3 mv = new Vec3(dx, dy, dz);

                Vec3 expected = vanillaCollideWithShapesReference(mv, box, immutableCourse);
                Vec3 actual = SpatialV2Dispatcher.tryCollideMovementWith(v2, mv, box, immutableCourse);
                if (actual != null) {
                    assertZeroUlpVec(expected, actual, "sweep mode=" + mode + " i=" + i);
                }

                Direction.Axis ax = Direction.Axis.VALUES[i % 3];
                double expAx = Shapes.collide(ax, box, immutableCourse, dx);
                if (SpatialV2Dispatcher.tryCollideAxisWith(v2, scratch, ax, box, immutableCourse, dx)) {
                    assertZeroUlp(expAx, scratch.axisResult, "axis mode=" + mode + " i=" + i);
                }
            }
        }
        v2.setSimdOverrideRaw(SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO);

        double[] offsets = new double[]{
            -2.0E-7, -1.0E-7, -0.5E-7, -1.0E-12, 0.0, 1.0E-12, 0.5E-7, 1.0E-7, 2.0E-7
        };
        List<VoxelShape> singleBlockAtOne = List.of(fullBlock.move(1.0, 0.0, 0.0));
        List<VoxelShape> blockThenEmpty = List.of(fullBlock.move(1.0, 0.0, 0.0), Shapes.empty());
        List<VoxelShape> blockThenSecond = List.of(fullBlock.move(1.0, 0.0, 0.0), fullBlock.move(-1.0, 0.0, 0.0));

        for (double oy : offsets) {
            for (double ox : offsets) {
                AABB graze = new AABB(0.2 + ox, 1.0 + oy, 0.2, 1.0 + ox, 1.8 + oy, 0.8);
                for (double delta : new double[]{0.5, -0.5, 1.0E-7, -1.0E-7, 0.5E-7, -0.5E-7, 0.0, -0.0, Double.NaN}) {
                    for (List<VoxelShape> list : List.of(List.<VoxelShape>of(), List.of(Shapes.empty()), singleBlockAtOne, blockThenEmpty, blockThenSecond)) {
                        double exp = Shapes.collide(Direction.Axis.X, graze, list, delta);
                        assertTrue(SpatialV2Dispatcher.tryCollideAxisWith(v2, scratch, Direction.Axis.X, graze, list, delta));
                        assertZeroUlp(exp, scratch.axisResult, "graze ox=" + ox + " oy=" + oy + " delta=" + delta + " sz=" + list.size());

                        Vec3 mv3 = new Vec3(delta, oy * 10.0, -delta);
                        Vec3 expVec = vanillaCollideWithShapesReference(mv3, graze, list);
                        Vec3 actVec = SpatialV2Dispatcher.tryCollideMovementWith(v2, mv3, graze, list);
                        if (actVec != null) {
                            assertZeroUlpVec(expVec, actVec, "grazeVec ox=" + ox + " oy=" + oy + " delta=" + delta);
                        }
                    }
                }
            }
        }

        AABB normalBox = new AABB(0.2, 0.0, 0.2, 0.8, 1.8, 0.8);
        for (Vec3 specialMv : List.of(
            new Vec3(-0.0, -0.0, -0.0),
            new Vec3(Double.NaN, 0.4, 0.3),
            new Vec3(0.3, Double.NaN, 0.4),
            new Vec3(0.4, 0.3, Double.NaN),
            new Vec3(Double.NaN, Double.NaN, Double.NaN)
        )) {
            Vec3 expNonEmpty = vanillaCollideWithShapesReference(specialMv, normalBox, singleBlockAtOne);
            Vec3 actNonEmpty = SpatialV2Dispatcher.tryCollideMovementWith(v2, specialMv, normalBox, singleBlockAtOne);
            if (actNonEmpty != null) {
                assertZeroUlpVec(expNonEmpty, actNonEmpty, "specialNonEmpty " + specialMv);
            }

            Vec3 expEmpty = vanillaCollideWithShapesReference(specialMv, normalBox, List.of());
            Vec3 actEmpty = SpatialV2Dispatcher.tryCollideMovementWith(v2, specialMv, normalBox, List.of());
            assertZeroUlpVec(expEmpty, actEmpty, "specialEmpty " + specialMv);
        }

        BitSetDiscreteVoxelShape nonPow2Grid = new BitSetDiscreteVoxelShape(3, 3, 3);
        nonPow2Grid.fill(0, 0, 0);
        VoxelShape nonPow2Cube = new CubeVoxelShape(nonPow2Grid);
        assertNull(SpatialV2Dispatcher.tryCollideMovementWith(v2, new Vec3(0.5, 0.0, 0.0), normalBox, List.of(nonPow2Cube)));

        AABB degenerateBox = new AABB(0.5, 0.5, 0.5, 0.5 + 1.0E-8, 1.5, 1.5);
        assertNull(SpatialV2Dispatcher.tryCollideMovementWith(v2, new Vec3(0.5, 0.0, 0.0), degenerateBox, singleBlockAtOne));

        AABB embeddedInStair = new AABB(1.1, 0.0, 0.1, 1.3, 0.4, 0.9);
        assertNull(SpatialV2Dispatcher.tryCollideMovementWith(v2, new Vec3(0.4, 0.0, 0.0), embeddedInStair, List.of(stair.move(1.0, 0.0, 0.0))));

        try {
            AABB epsGrazeBox = new AABB(0.0, 1.0 - 0.5E-7, 0.0, 0.5, 2.0, 0.5);
            Vec3 epsMv = new Vec3(1.0, 0.0, 0.0);
            Vec3 vanillaEps = vanillaCollideWithShapesReference(epsMv, epsGrazeBox, singleBlockAtOne);
            SpatialV2Dispatcher.setFaultMode(SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_IGNORE_EPSILON);
            Vec3 faultedEps = SpatialV2Dispatcher.tryCollideMovementWith(v2, epsMv, epsGrazeBox, singleBlockAtOne);
            assertNotNull(faultedEps);
            assertNotEquals(Double.doubleToRawLongBits(vanillaEps.x), Double.doubleToRawLongBits(faultedEps.x));
            assertZeroUlp(1.0, vanillaEps.x, "vanillaEps");
            assertZeroUlp(0.5, faultedEps.x, "faultedEps");

            List<VoxelShape> cornerPillar = List.of(fullBlock.move(1.0, 0.0, 1.0));
            Vec3 diagMv = new Vec3(0.4, 0.0, 0.5);
            Vec3 vanillaCorner = vanillaCollideWithShapesReference(diagMv, normalBox, cornerPillar);
            SpatialV2Dispatcher.setFaultMode(SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_SWAP_XZ_ORDER);
            Vec3 faultedCorner = SpatialV2Dispatcher.tryCollideMovementWith(v2, diagMv, normalBox, cornerPillar);
            assertNotNull(faultedCorner);
            assertNotEquals(Double.doubleToRawLongBits(vanillaCorner.x), Double.doubleToRawLongBits(faultedCorner.x));
            assertNotEquals(Double.doubleToRawLongBits(vanillaCorner.z), Double.doubleToRawLongBits(faultedCorner.z));
        } finally {
            SpatialV2Dispatcher.setFaultMode(SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_NONE);
        }

        SpatialV2Dispatcher.setAccumulateStatsEnabled(true);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final long seed = 0x9988_7766_0000L + t;
                tasks.add(() -> {
                    Random trng = new Random(seed);
                    int verified = 0;
                    for (int k = 0; k < 800; k++) {
                        double x = (trng.nextDouble() - 0.5) * 3.0;
                        double y = 0.01 + trng.nextDouble() * 1.4;
                        double z = (trng.nextDouble() - 0.5) * 3.0;
                        AABB bb = new AABB(x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3);
                        Vec3 mv = new Vec3(
                            (trng.nextDouble() - 0.5) * 1.5,
                            (trng.nextDouble() - 0.5) * 1.5,
                            (trng.nextDouble() - 0.5) * 1.5
                        );
                        Vec3 exp = vanillaCollideWithShapesReference(mv, bb, immutableCourse);
                        Vec3 act = SpatialV2Dispatcher.tryCollideMovementWith(v2, mv, bb, immutableCourse);
                        if (act != null) {
                            assertZeroUlpVec(exp, act, "concurrent k=" + k);
                            verified++;
                        }
                    }
                    return verified;
                });
            }
            int totalVerified = 0;
            for (Future<Integer> f : pool.invokeAll(tasks)) {
                totalVerified += f.get();
            }
            assertTrue(totalVerified > 4500, "Expected >4500 concurrent native sweeps, got " + totalVerified);
            AnvilSpatialV2StatsSnapshot snap = SpatialV2Dispatcher.accumulatedStats();
            assertEquals(totalVerified, snap.movementsEvaluated());
            assertTrue(snap.simdVectorsEvaluated() > 0L);

            for (int e = 0; e < 1000; e++) {
                double x = -1.5 + (e % 25) * 0.12;
                double z = -1.5 + ((e / 25) % 25) * 0.12;
                AABB aboveObstacles = new AABB(x - 0.3, 1.55, z - 0.3, x + 0.3, 3.35, z + 0.3);
                Vec3 fallAndSlide = new Vec3(0.45 - (e % 7) * 0.15, -0.85, -0.4 + (e % 5) * 0.2);
                Vec3 expExt = vanillaCollideWithShapesReference(fallAndSlide, aboveObstacles, immutableCourse);
                Vec3 actExt = SpatialV2Dispatcher.tryCollideMovementWith(v2, fallAndSlide, aboveObstacles, immutableCourse);
                assertNotNull(actExt, "Exterior entity sweep must never fall back at e=" + e);
                assertZeroUlpVec(expExt, actExt, "exterior e=" + e);
            }
        } finally {
            SpatialV2Dispatcher.setAccumulateStatsEnabled(false);
            pool.shutdownNow();
        }
    }

    @Test
    void unpooledAutoArenaMultiBoxShapesSurviveGcAcrossCriticalDowncalls() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        dev.itsuki.anvil.AnvilBootstrap.initializeRuntime();
        SpatialV2Native api = SpatialV2Native.tryResolveRuntime();
        assertNotNull(api);

        VoxelShape twoBoxStair = Shapes.or(
            Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0),
            Shapes.box(0.0, 0.5, 0.0, 0.5, 1.0, 1.0)
        );

        List<dev.itsuki.anvil.spatial.v2.VoxelShapeCacheEntry> retained = new ArrayList<>();
        for (int i = 0; i < 6000; i++) {
            retained.add(dev.itsuki.anvil.spatial.v2.VoxelShapeBoxCache.buildEntry(twoBoxStair.move(i * 0.01, 0.0, 0.0), null));
        }

        List<Integer> indices = java.util.stream.IntStream.range(0, 260).boxed().toList();
        List<VoxelShape> lazyShapes = com.google.common.collect.Lists.transform(indices, idx -> {
            if (idx < 256) {
                return twoBoxStair.move(0.0, 0.0, (idx + 1) * 1.0e-6);
            }
            if (idx == 256) {
                return Shapes.empty();
            }
            if (idx == 257) {
                for (int g = 0; g < 6; g++) {
                    System.gc();
                    try {
                        Thread.sleep(15);
                    } catch (InterruptedException ignored) {
                    }
                }
                return twoBoxStair.move(0.0, 0.0, 0.5);
            }
            for (int g = 0; g < 6; g++) {
                System.gc();
                try {
                    Thread.sleep(15);
                } catch (InterruptedException ignored) {
                }
            }
            return Shapes.empty();
        });

        AABB entityBox = new AABB(-0.8, 0.1, 0.1, -0.2, 0.9, 0.9);
        Vec3 res = SpatialV2Dispatcher.tryCollideMovementWith(
            api,
            new Vec3(1.5, 0.0, 0.0),
            entityBox,
            lazyShapes
        );
        assertNotNull(res);
        assertZeroUlpVec(new Vec3(0.2, 0.0, 0.0), res, "lazyShapes movement");

        SpatialV2Dispatcher.Scratch scratch = SpatialV2Dispatcher.acquireThreadScratch();
        assertTrue(SpatialV2Dispatcher.tryCollideAxisWith(api, scratch, Direction.Axis.X, entityBox, lazyShapes, 1.5));
        assertEquals(Double.doubleToRawLongBits(0.2), Double.doubleToRawLongBits(scratch.axisResult));
        assertEquals(6000, retained.size());
    }

    @Test
    void blockCollisionSweeperZeroUlpParityAcrossMultiChunksFencesPistonsAndEntityColliders(@TempDir Path tempDir) {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();

        NativeLoadResult loaded = NativeLoader.load(tempDir, SpatialV2FfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        SpatialV2Native v2 = SpatialV2Native.bind(loaded.lookup());

        java.util.Map<Long, net.minecraft.world.level.block.state.BlockState> blocks = new java.util.HashMap<>();
        net.minecraft.world.level.block.state.BlockState stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
        net.minecraft.world.level.block.state.BlockState bottomSlab = net.minecraft.world.level.block.Blocks.STONE_SLAB.defaultBlockState()
            .setValue(net.minecraft.world.level.block.SlabBlock.TYPE, net.minecraft.world.level.block.state.properties.SlabType.BOTTOM);
        net.minecraft.world.level.block.state.BlockState topSlab = net.minecraft.world.level.block.Blocks.STONE_SLAB.defaultBlockState()
            .setValue(net.minecraft.world.level.block.SlabBlock.TYPE, net.minecraft.world.level.block.state.properties.SlabType.TOP);
        net.minecraft.world.level.block.state.BlockState stairEast = net.minecraft.world.level.block.Blocks.OAK_STAIRS.defaultBlockState()
            .setValue(net.minecraft.world.level.block.StairBlock.FACING, Direction.EAST);
        net.minecraft.world.level.block.state.BlockState stairNorthTop = net.minecraft.world.level.block.Blocks.OAK_STAIRS.defaultBlockState()
            .setValue(net.minecraft.world.level.block.StairBlock.FACING, Direction.NORTH)
            .setValue(net.minecraft.world.level.block.StairBlock.HALF, net.minecraft.world.level.block.state.properties.Half.TOP);
        net.minecraft.world.level.block.state.BlockState fence = net.minecraft.world.level.block.Blocks.OAK_FENCE.defaultBlockState()
            .setValue(net.minecraft.world.level.block.CrossCollisionBlock.NORTH, Boolean.TRUE)
            .setValue(net.minecraft.world.level.block.CrossCollisionBlock.EAST, Boolean.TRUE);
        net.minecraft.world.level.block.state.BlockState cauldron = net.minecraft.world.level.block.Blocks.CAULDRON.defaultBlockState();
        net.minecraft.world.level.block.state.BlockState movingPiston = net.minecraft.world.level.block.Blocks.MOVING_PISTON.defaultBlockState();

        for (int x = -6; x <= 6; x++) {
            for (int z = -6; z <= 6; z++) {
                blocks.put(net.minecraft.core.BlockPos.asLong(x, 63, z), stone);
                int pat = Math.floorMod(x * 7 + z * 11, 13);
                if (pat == 0) {
                    blocks.put(net.minecraft.core.BlockPos.asLong(x, 64, z), stairEast);
                } else if (pat == 1) {
                    blocks.put(net.minecraft.core.BlockPos.asLong(x, 64, z), bottomSlab);
                } else if (pat == 2) {
                    blocks.put(net.minecraft.core.BlockPos.asLong(x, 64, z), topSlab);
                } else if (pat == 3) {
                    blocks.put(net.minecraft.core.BlockPos.asLong(x, 64, z), fence);
                } else if (pat == 4) {
                    blocks.put(net.minecraft.core.BlockPos.asLong(x, 64, z), cauldron);
                } else if (pat == 5) {
                    blocks.put(net.minecraft.core.BlockPos.asLong(x, 65, z), stairNorthTop);
                } else if (pat == 6) {
                    blocks.put(net.minecraft.core.BlockPos.asLong(x, 64, z), movingPiston);
                }
            }
        }

        net.minecraft.world.level.block.state.BlockState air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        net.minecraft.world.level.CollisionGetter getter = new net.minecraft.world.level.CollisionGetter() {
            @Override
            public net.minecraft.world.level.border.WorldBorder getWorldBorder() {
                return new net.minecraft.world.level.border.WorldBorder();
            }

            @Override
            public net.minecraft.world.level.BlockGetter getChunkForCollisions(int cx, int cz) {
                if (cx < -1 || cx > 1 || cz < -1 || cz > 1) {
                    return null;
                }
                return this;
            }

            @Override
            public List<VoxelShape> getEntityCollisions(net.minecraft.world.entity.Entity entity, AABB box) {
                return List.of();
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(net.minecraft.core.BlockPos pos) {
                return null;
            }

            @Override
            public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return blocks.getOrDefault(pos.asLong(), air);
            }

            @Override
            public net.minecraft.world.level.material.FluidState getFluidState(net.minecraft.core.BlockPos pos) {
                return air.getFluidState();
            }

            @Override
            public int getHeight() {
                return 384;
            }

            @Override
            public int getMinY() {
                return -64;
            }
        };

        net.minecraft.world.phys.shapes.CollisionContext ctx = net.minecraft.world.phys.shapes.CollisionContext.empty();
        List<VoxelShape> extraEntityShapes = List.of(Shapes.box(-0.5, 64.0, -0.5, 0.2, 65.2, 0.2));
        Random rng = new Random(0x2604_B10C_C011L);
        int checked = 0;

        for (int i = 0; i < 1500; i++) {
            double cx = (rng.nextDouble() - 0.5) * 11.0;
            double cy = 64.02 + rng.nextDouble() * 2.2;
            double cz = (rng.nextDouble() - 0.5) * 11.0;
            AABB box = new AABB(cx - 0.3, cy, cz - 0.3, cx + 0.3, cy + 1.8, cz + 0.3);
            List<VoxelShape> entCols = (i % 5 == 0) ? extraEntityShapes : List.of();

            Vec3 mv = new Vec3(
                (rng.nextDouble() - 0.5) * 2.2,
                (rng.nextDouble() - 0.5) * 2.2,
                (rng.nextDouble() - 0.5) * 2.2
            );
            AABB swept = box.expandTowards(mv);

            ImmutableList.Builder<VoxelShape> builder = ImmutableList.builder();
            builder.addAll(entCols);
            net.minecraft.world.level.BlockCollisions<VoxelShape> bc =
                new net.minecraft.world.level.BlockCollisions<>(getter, ctx, swept, false, (p, s) -> s);
            while (bc.hasNext()) {
                builder.add(bc.next());
            }
            Vec3 expected = vanillaCollideWithShapesReference(mv, box, builder.build());
            Vec3 actual = dev.itsuki.anvil.spatial.v2.AnvilBlockCollisionSweeper.tryCollideBoundingBoxWith(
                v2,
                ctx,
                mv,
                box,
                swept,
                getter,
                entCols
            );
            if (actual != null) {
                assertZeroUlpVec(expected, actual, "sweeper i=" + i);
                checked++;
            }
        }
        assertTrue(checked > 1100, "Expected >1100 verified native block collision sweeps, got " + checked);

        double[] epsBand = new double[]{-2.5E-7, -2.0E-7, -1.0E-7, -0.5E-7, 0.0, 0.5E-7, 1.0E-7, 2.0E-7, 2.5E-7};
        for (double ox : epsBand) {
            for (double oy : epsBand) {
                AABB grazeStair = new AABB(-0.6 + ox, 64.5 + oy, -0.4, 0.0 + ox, 65.5 + oy, 0.4);
                Vec3 mv = new Vec3(0.75, -0.25, 0.15);
                AABB swept = grazeStair.expandTowards(mv);
                ImmutableList.Builder<VoxelShape> builder = ImmutableList.builder();
                net.minecraft.world.level.BlockCollisions<VoxelShape> bc =
                    new net.minecraft.world.level.BlockCollisions<>(getter, ctx, swept, false, (p, s) -> s);
                while (bc.hasNext()) {
                    builder.add(bc.next());
                }
                Vec3 exp = vanillaCollideWithShapesReference(mv, grazeStair, builder.build());
                Vec3 act = dev.itsuki.anvil.spatial.v2.AnvilBlockCollisionSweeper.tryCollideBoundingBoxWith(
                    v2,
                    ctx,
                    mv,
                    grazeStair,
                    swept,
                    getter,
                    List.of()
                );
                if (act != null) {
                    assertZeroUlpVec(exp, act, "epsBand ox=" + ox + " oy=" + oy);
                }
            }
        }

        AABB highSkyBox = new AABB(0.2, 180.0, 0.2, 0.8, 181.8, 0.8);
        Vec3 skyMv = new Vec3(1.25, -0.5, -0.75);
        Vec3 skyAct = dev.itsuki.anvil.spatial.v2.AnvilBlockCollisionSweeper.tryCollideBoundingBoxWith(
            v2,
            ctx,
            skyMv,
            highSkyBox,
            highSkyBox.expandTowards(skyMv),
            getter,
            List.of()
        );
        assertZeroUlpVec(skyMv, skyAct, "highSkyEmptySweep");
    }
}
