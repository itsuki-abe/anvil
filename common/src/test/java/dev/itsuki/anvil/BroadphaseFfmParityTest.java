package dev.itsuki.anvil;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.AnvilQueryStatsSnapshot;
import dev.itsuki.anvil.nativebridge.AnvilWorldArena;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import net.minecraft.core.SectionPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BroadphaseFfmParityTest {
    @Test
    void endToEndFfmBridgeHandlesResizeNegativeSectionsFaultsAndCleanTeardown(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, BroadphaseFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        AnvilNative nativeApi = AnvilNative.bind(loaded.lookup());
        assertEquals(AnvilLayouts.ANVIL_ABI_VERSION, nativeApi.abiVersion());

        AnvilNative.AnvilNativeException badAbi = assertThrows(
            AnvilNative.AnvilNativeException.class,
            () -> nativeApi.createEngineWithVersion(99, 0L)
        );
        assertEquals(AnvilLayouts.ANVIL_ERR_ABI_MISMATCH, badAbi.errorCode());

        MemorySegment engine = nativeApi.createEngine(0L);
        long engineBaselineBytes = nativeApi.allocatedBytes(engine);
        assertTrue(engineBaselineBytes > 0L);

        try {
            MemorySegment world = nativeApi.createWorld(engine, 64, 16);
            try (AnvilWorldArena worldArena = new AnvilWorldArena(64);
                 Arena queryArena = Arena.ofConfined()) {

                nativeApi.bindSoa(world, worldArena.soaViewSegment());

                long secNeg = SectionPos.asLong(-2, -1, -3);
                long secPos = SectionPos.asLong(1, 4, 2);

                for (int i = 0; i < 5; i++) {
                    worldArena.writeSlotInitial(
                        i,
                        -28.0 + i,
                        -12.0,
                        -44.0,
                        -27.0 + i,
                        -10.0,
                        -43.0,
                        (i % 2 == 0) ? 1L : 2L
                    );
                    nativeApi.sectionAddEntity(world, secNeg, true, i);
                }

                MemorySegment prevSoa = worldArena.soaViewSegment();
                assertTrue(worldArena.ensureCapacity(300, nextSoa -> {
                    assertTrue(prevSoa.scope().isAlive(), "Old arena must still be alive while binding new SoA slab");
                    nativeApi.bindSoa(world, nextSoa);
                }));
                assertFalse(prevSoa.scope().isAlive(), "Old arena must be closed after new SoA slab is bound");
                assertEquals(512, worldArena.capacity());

                worldArena.writeSlotInitial(290, 20.0, 65.0, 35.0, 21.0, 67.0, 36.0, 1L);
                nativeApi.sectionAddEntity(world, secPos, true, 290);

                MemorySegment qBox = queryArena.allocate(AnvilLayouts.AABB_LAYOUT);
                MemorySegment outSlots = queryArena.allocate(64L * Integer.BYTES, Integer.BYTES);
                MemorySegment outCount = queryArena.allocate(ValueLayout.JAVA_INT);
                MemorySegment outStats = queryArena.allocate(AnvilLayouts.QUERY_STATS_LAYOUT);

                writeBox(qBox, -40.0, -20.0, -50.0, 30.0, 75.0, 45.0);

                int smallRc = nativeApi.queryAabbRaw(world, qBox, 0L, outSlots, 3, outCount, outStats);
                assertEquals(AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL, smallRc);

                int okRc = nativeApi.queryAabbRaw(world, qBox, 0L, outSlots, 64, outCount, outStats);
                assertEquals(AnvilLayouts.ANVIL_OK, okRc);
                assertEquals(6, outCount.get(ValueLayout.JAVA_INT, 0L));
                assertArrayEquals(new int[]{0, 1, 2, 3, 4, 290}, readSlots(outSlots, 6));

                AnvilQueryStatsSnapshot stats = AnvilNative.readStats(outStats);
                assertEquals(1L, stats.queriesExecuted());
                assertEquals(2L, stats.sectionsVisited());
                assertEquals(1L, stats.simdVectorsEvaluated());
                assertEquals(6L, stats.intersectionsEmitted());

                worldArena.setFaultMode(AnvilLayouts.ANVIL_FAULT_SKIP_SCALAR_TAIL);
                assertEquals(
                    AnvilLayouts.ANVIL_OK,
                    nativeApi.queryAabbRaw(world, qBox, 0L, outSlots, 64, outCount, outStats)
                );
                assertArrayEquals(new int[]{0, 1, 2, 3}, readSlots(outSlots, outCount.get(ValueLayout.JAVA_INT, 0L)));
                worldArena.setFaultMode(AnvilLayouts.ANVIL_FAULT_NONE);

                writeBox(qBox, Double.NaN, 0.0, 0.0, 1.0, 1.0, 1.0);
                assertEquals(
                    AnvilLayouts.ANVIL_OK,
                    nativeApi.queryAabbRaw(world, qBox, 0L, outSlots, 64, outCount, outStats)
                );
                assertEquals(0, outCount.get(ValueLayout.JAVA_INT, 0L));

                writeBox(qBox, Double.NEGATIVE_INFINITY, 0.0, 0.0, Double.POSITIVE_INFINITY, 1.0, 1.0);
                assertEquals(
                    AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED,
                    nativeApi.queryAabbRaw(world, qBox, 0L, outSlots, 64, outCount, outStats)
                );
            } finally {
                nativeApi.destroyWorld(world);
            }

            assertEquals(engineBaselineBytes, nativeApi.allocatedBytes(engine));
        } finally {
            nativeApi.destroyEngine(engine);
        }
    }

    private static void writeBox(
        MemorySegment seg,
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ
    ) {
        seg.set(ValueLayout.JAVA_DOUBLE, 0L, minX);
        seg.set(ValueLayout.JAVA_DOUBLE, 8L, minY);
        seg.set(ValueLayout.JAVA_DOUBLE, 16L, minZ);
        seg.set(ValueLayout.JAVA_DOUBLE, 24L, maxX);
        seg.set(ValueLayout.JAVA_DOUBLE, 32L, maxY);
        seg.set(ValueLayout.JAVA_DOUBLE, 40L, maxZ);
    }

    private static int[] readSlots(MemorySegment seg, int count) {
        int[] res = new int[count];
        for (int i = 0; i < count; i++) {
            res[i] = seg.getAtIndex(ValueLayout.JAVA_INT, i);
        }
        return res;
    }
}
