package dev.itsuki.anvil.server.tick;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ServerTickParityTest {
    private static ExplosionNative bindNative(Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, ServerTickParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        return ExplosionNative.bind(loaded.lookup());
    }

    @Test
    void explosionLayoutsMatchAbiV4() {
        ExplosionLayouts.verifyLayouts();
        assertEquals(56L, ExplosionLayouts.EXPLOSION_CONFIG.byteSize());
        assertEquals(32L, ExplosionLayouts.EXPLOSION_STATS.byteSize());
        assertEquals(1352, ExplosionLayouts.ANVIL_EXPLOSION_RAY_COUNT);
    }

    @Test
    void nativeExplosionRaycastMatchesJavaReferenceAndFaultControl(@TempDir Path tempDir) {
        ExplosionNative nativeApi = bindNative(tempDir);

        int dim = 29;
        int gridLen = dim * dim * dim;
        int bitsetLen = (gridLen + 7) >>> 3;
        int[] resBits = new int[gridLen];
        byte[] flags = new byte[gridLen];
        Random rng = new Random(0x5EED_2604L);

        int strideY = dim * dim;
        for (int y = 0; y < dim; y++) {
            for (int z = 0; z < dim; z++) {
                for (int x = 0; x < dim; x++) {
                    int idx = y * strideY + z * dim + x;
                    if (y == 0) {
                        flags[idx] = ExplosionLayouts.ANVIL_EXPLOSION_FLAG_DESTRUCTIBLE;
                        continue;
                    }
                    byte f = (byte) (ExplosionLayouts.ANVIL_EXPLOSION_FLAG_IN_BOUNDS | ExplosionLayouts.ANVIL_EXPLOSION_FLAG_DESTRUCTIBLE);
                    int r = rng.nextInt(100);
                    float resistance;
                    if (x == 16 && z >= 10 && z <= 18) {
                        resistance = 1200.0F;
                        f |= ExplosionLayouts.ANVIL_EXPLOSION_FLAG_HAS_RESISTANCE;
                    } else if (r < 45) {
                        resistance = 0.0F;
                    } else if (r < 75) {
                        resistance = 6.0F;
                        f |= ExplosionLayouts.ANVIL_EXPLOSION_FLAG_HAS_RESISTANCE;
                    } else {
                        resistance = 0.6F;
                        f |= ExplosionLayouts.ANVIL_EXPLOSION_FLAG_HAS_RESISTANCE;
                    }
                    resBits[idx] = Float.floatToRawIntBits(resistance);
                    flags[idx] = f;
                }
            }
        }

        int[] strengths = new int[ExplosionLayouts.ANVIL_EXPLOSION_RAY_COUNT];
        for (int i = 0; i < strengths.length; i++) {
            float s = 4.0F * (0.7F + rng.nextFloat() * 0.6F);
            strengths[i] = Float.floatToRawIntBits(s);
        }

        double cx = 14.37;
        double cy = 14.62;
        double cz = 14.19;
        Set<Integer> expected = AnvilExplosionHelper.raycastReferenceIndices(
            cx, cy, cz, 0, 0, 0, dim, dim, dim, strengths, resBits, flags
        );

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cfg = arena.allocate(ExplosionLayouts.EXPLOSION_CONFIG);
            cfg.set(ValueLayout.JAVA_DOUBLE, 0L, cx);
            cfg.set(ValueLayout.JAVA_DOUBLE, 8L, cy);
            cfg.set(ValueLayout.JAVA_DOUBLE, 16L, cz);
            cfg.set(ValueLayout.JAVA_INT, 24L, 0);
            cfg.set(ValueLayout.JAVA_INT, 28L, 0);
            cfg.set(ValueLayout.JAVA_INT, 32L, 0);
            cfg.set(ValueLayout.JAVA_INT, 36L, dim);
            cfg.set(ValueLayout.JAVA_INT, 40L, dim);
            cfg.set(ValueLayout.JAVA_INT, 44L, dim);
            cfg.set(ValueLayout.JAVA_INT, 48L, ExplosionLayouts.ANVIL_EXPLOSION_FAULT_NONE);
            cfg.set(ValueLayout.JAVA_INT, 52L, 0);

            MemorySegment strengthsSeg = arena.allocateFrom(ValueLayout.JAVA_INT, strengths);
            MemorySegment resSeg = arena.allocateFrom(ValueLayout.JAVA_INT, resBits);
            MemorySegment flagsSeg = arena.allocateFrom(ValueLayout.JAVA_BYTE, flags);
            MemorySegment outHits = arena.allocate(ValueLayout.JAVA_INT, gridLen);
            MemorySegment outCount = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment seen = arena.allocate(ValueLayout.JAVA_BYTE, bitsetLen);
            MemorySegment stats = arena.allocate(ExplosionLayouts.EXPLOSION_STATS);

            int rc = nativeApi.invokeRaycastBatch(
                cfg, strengthsSeg, strengths.length, resSeg, flagsSeg, gridLen,
                outHits, gridLen, outCount, seen, bitsetLen, stats
            );
            assertEquals(0, rc);
            int count = outCount.get(ValueLayout.JAVA_INT, 0L);
            Set<Integer> actual = new HashSet<>(count);
            for (int i = 0; i < count; i++) {
                actual.add(outHits.getAtIndex(ValueLayout.JAVA_INT, i));
            }
            assertEquals(expected, actual);
            assertEquals(1352L, stats.get(ValueLayout.JAVA_LONG, 8L));
            assertTrue(stats.get(ValueLayout.JAVA_LONG, 16L) > 1352L);

            cfg.set(ValueLayout.JAVA_INT, 48L, ExplosionLayouts.ANVIL_EXPLOSION_FAULT_ZERO_ATTENUATION);
            int faultRc = nativeApi.invokeRaycastBatch(
                cfg, strengthsSeg, strengths.length, resSeg, flagsSeg, gridLen,
                outHits, gridLen, outCount, seen, bitsetLen, stats
            );
            assertEquals(0, faultRc);
            int faultCount = outCount.get(ValueLayout.JAVA_INT, 0L);
            assertTrue(faultCount > count, "Fault mode must hit more blocks when attenuation is disabled");
        }
    }

    @Test
    void hopperSleepTrackerWakesOnModCountOrFacingChange() {
        AnvilHopperSleepTracker tracker = new AnvilHopperSleepTracker();
        Object container = new Object();
        assertFalse(tracker.isSleeping(container, 1L, 0));

        tracker.markSleeping(container, 1L, 0);
        assertTrue(tracker.isSleeping(container, 1L, 0));
        assertFalse(tracker.isSleeping(container, 2L, 0));
        assertFalse(tracker.isSleeping(container, 1L, 1));
        assertFalse(tracker.isSleeping(new Object(), 1L, 0));
        assertFalse(tracker.isSleeping(container, -1L, 0));

        tracker.clear();
        assertFalse(tracker.isSleeping(container, 1L, 0));
    }

    @Test
    void hopperEmptySourceCacheWakesOnInsertOrPositionChange() {
        AnvilHopperSleepTracker sourceTracker = new AnvilHopperSleepTracker();
        Object chestAbove = new Object();
        long packedA = BlockPos.asLong(10, 65, -4);
        long packedB = BlockPos.asLong(10, 66, -4);
        int hashA = (int) (packedA ^ (packedA >>> 32));
        int hashB = (int) (packedB ^ (packedB >>> 32));

        sourceTracker.markSleeping(chestAbove, 7L, hashA);
        assertTrue(sourceTracker.isSleeping(chestAbove, 7L, hashA));
        assertFalse(sourceTracker.isSleeping(chestAbove, 8L, hashA));
        assertFalse(sourceTracker.isSleeping(chestAbove, 7L, hashB));
    }

    @Test
    void goalSelectorBitmaskMatchesEnumSet() {
        EnumSet<Goal.Flag> disabled = EnumSet.of(Goal.Flag.MOVE, Goal.Flag.JUMP);
        int mask = AnvilGoalSelectorHelper.toMask(disabled);
        assertTrue(AnvilGoalSelectorHelper.containsAnyFlag(EnumSet.of(Goal.Flag.MOVE), mask));
        assertTrue(AnvilGoalSelectorHelper.containsAnyFlag(EnumSet.of(Goal.Flag.LOOK, Goal.Flag.JUMP), mask));
        assertFalse(AnvilGoalSelectorHelper.containsAnyFlag(EnumSet.of(Goal.Flag.LOOK), mask));
        assertFalse(AnvilGoalSelectorHelper.containsAnyFlag(EnumSet.noneOf(Goal.Flag.class), mask));
    }

    @Test
    void poiSearchHelperPreservesStrictTieBreakingAndSquareBounds() {
        assertTrue(AnvilPoiSearchHelper.isStrictlyCloser(15.0, 16.0));
        assertFalse(AnvilPoiSearchHelper.isStrictlyCloser(16.0, 16.0));
        assertFalse(AnvilPoiSearchHelper.isStrictlyCloser(17.0, 16.0));

        assertTrue(AnvilPoiSearchHelper.isWithinSquare(10, -10, 0, 0, 10));
        assertFalse(AnvilPoiSearchHelper.isWithinSquare(11, 0, 0, 0, 10));
        assertFalse(AnvilPoiSearchHelper.isWithinSquare(0, -11, 0, 0, 10));
    }

    @Test
    void tickScheduleHelperSortsBySubTickOrder() {
        List<ScheduledTick<String>> ticks = new ArrayList<>();
        ticks.add(new ScheduledTick<>("b", new BlockPos(0, 0, 0), 10L, TickPriority.NORMAL, 5L));
        ticks.add(new ScheduledTick<>("a", new BlockPos(1, 0, 0), 10L, TickPriority.NORMAL, 2L));
        ticks.add(new ScheduledTick<>("c", new BlockPos(2, 0, 0), 10L, TickPriority.NORMAL, 9L));
        AnvilTickScheduleHelper.sortBySubTickOrder(ticks, Comparator.comparingLong(ScheduledTick::subTickOrder));
        assertEquals("a", ticks.get(0).type());
        assertEquals("b", ticks.get(1).type());
        assertEquals("c", ticks.get(2).type());

        List<ScheduledTick<String>> single = new ArrayList<>();
        single.add(ticks.get(0));
        AnvilTickScheduleHelper.sortBySubTickOrder(single, Comparator.comparingLong(ScheduledTick::subTickOrder));
        assertEquals(1, single.size());
    }

    @Test
    void xpClumpSumsAcrossTiersAndClampsOverflow() {
        assertEquals(17L, AnvilXpClumpHelper.combinedTotalXp(3, 2, 11, 1));
        assertEquals(Integer.MAX_VALUE, AnvilXpClumpHelper.combinedTotalXp(Integer.MAX_VALUE, 2, 100, 1));
        assertTrue(AnvilXpClumpHelper.canClump(false, 10, 50));
        assertFalse(AnvilXpClumpHelper.canClump(true, 10, 50));
        assertFalse(AnvilXpClumpHelper.canClump(false, 10, 51));
    }

    @Test
    void activationRangeRespectsDefaultsImmunityAndThrottleCadence() {
        AnvilConfig defaults = AnvilConfig.defaults();
        assertFalse(defaults.clumpXpOrbs());
        assertFalse(defaults.entityActivationRangeEnabled());

        assertFalse(AnvilActivationRangeHelper.shouldThrottleAi(true, false, false, 10000.0, 16, 1, 0));
        assertFalse(AnvilActivationRangeHelper.shouldThrottleAi(false, true, false, 10000.0, 16, 1, 0));
        assertFalse(AnvilActivationRangeHelper.shouldThrottleAi(false, false, true, 10000.0, 16, 1, 0));
        assertFalse(AnvilActivationRangeHelper.shouldThrottleAi(false, false, false, 256.0, 16, 1, 0));

        int activeTicks = 0;
        for (int t = 0; t < 4; t++) {
            if (!AnvilActivationRangeHelper.shouldThrottleAi(false, false, false, 400.0, 16, t, 5)) {
                activeTicks++;
            }
        }
        assertEquals(1, activeTicks);
    }
}
