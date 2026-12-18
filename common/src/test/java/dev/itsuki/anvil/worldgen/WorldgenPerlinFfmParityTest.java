package dev.itsuki.anvil.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import net.minecraft.world.level.levelgen.synth.SmearedPerlinNoise;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldgenPerlinFfmParityTest {
    private static final class InspectablePerlinNoise extends PerlinNoise {
        InspectablePerlinNoise(RandomSource random) {
            super(random);
        }

        byte[] permsCopy() {
            return Arrays.copyOf(this.perms, this.perms.length);
        }

        double rawOffsetX() {
            return this.offsetX;
        }

        double rawOffsetY() {
            return this.offsetY;
        }

        double rawOffsetZ() {
            return this.offsetZ;
        }
    }

    private static final class InspectableSmearedPerlinNoise extends SmearedPerlinNoise {
        private final double exposedFudgeYScale;

        InspectableSmearedPerlinNoise(RandomSource random, double fudgeYScale) {
            super(random, fudgeYScale);
            this.exposedFudgeYScale = fudgeYScale;
        }

        byte[] permsCopy() {
            return Arrays.copyOf(this.perms, this.perms.length);
        }

        double rawOffsetX() {
            return this.offsetX;
        }

        double rawOffsetY() {
            return this.offsetY;
        }

        double rawOffsetZ() {
            return this.offsetZ;
        }

        double rawFudgeYScale() {
            return this.exposedFudgeYScale;
        }
    }

    private record SmearedOctaveSpec(
        InspectableSmearedPerlinNoise noise,
        MemorySegment permsSeg,
        double xzScale,
        double yScale,
        float amplitude
    ) {}

    private static void buildBlended40OctaveStack(
        RandomSource random,
        double xzScaleCfg,
        double yScaleCfg,
        double xzFactor,
        double yFactor,
        double smearScaleMultiplier,
        List<SmearedOctaveSpec> outOctaves
    ) {
        double xzMul = 684.412 * xzScaleCfg;
        double yMul = 684.412 * yScaleCfg;
        double limitSmear = yMul * smearScaleMultiplier;
        double mainSmear = limitSmear / yFactor;

        appendFbmOctaves(random, -15, limitSmear, 0.9999847412109375, xzMul, yMul, outOctaves);
        appendFbmOctaves(random, -15, limitSmear, 0.9999847412109375, xzMul, yMul, outOctaves);
        appendFbmOctaves(random, -7, mainSmear, 12.75, xzMul / xzFactor, yMul / yFactor, outOctaves);
    }

    private static void appendFbmOctaves(
        RandomSource random,
        int firstOctave,
        double baseSmear,
        double totalWeight,
        double stackXzMul,
        double stackYMul,
        List<SmearedOctaveSpec> outOctaves
    ) {
        int count = -firstOctave + 1;
        double scaleFactor = 1.0;
        double weight = totalWeight / (Math.pow(2.0, count) - 1.0);
        for (int i = count - 1; i >= 0; i--) {
            double fudge = baseSmear * scaleFactor;
            InspectableSmearedPerlinNoise noise = new InspectableSmearedPerlinNoise(random, fudge);
            MemorySegment permsSeg = WorldgenScratchPool.allocateImmutablePermsSegment(noise.permsCopy());
            outOctaves.add(new SmearedOctaveSpec(
                noise,
                permsSeg,
                stackXzMul * scaleFactor,
                stackYMul * scaleFactor,
                (float) weight
            ));
            scaleFactor /= 2.0;
            weight *= 2.0;
        }
    }

    @Test
    void zeroUlpParityAcrossShapesWrappingTilingOctavesAndFaultModes(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, WorldgenPerlinFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        WorldgenNative bindings = WorldgenNative.bind(loaded.lookup());
        assertEquals(AnvilLayouts.ANVIL_ABI_VERSION, bindings.abiVersion());

        WorldgenScratchPool.ThreadScratch scratch = WorldgenScratchPool.current();
        assertEquals(0L, scratch.paramsSegment().address() & 63L);
        assertEquals(0L, scratch.smearedParamsSegment().address() & 63L);
        assertEquals(0L, scratch.statsSegment().address() & 63L);
        assertEquals(0L, scratch.ensureValuesCapacity(64).address() & 63L);

        List<InspectablePerlinNoise> noises = List.of(
            new InspectablePerlinNoise(new XoroshiroRandomSource(0x2604_A471_1111L, 0x9E37_79B9_7F4AL)),
            new InspectablePerlinNoise(new LegacyRandomSource(0xCAFE_BABE_2604L)),
            new InspectablePerlinNoise(new XoroshiroRandomSource(-918273645546372819L, 1234567890123456789L))
        );

        List<DensityVolume> volumes = List.of(
            new DensityVolume(1, 1, 1, 0, 0, 0, 1, 1, 1),
            new DensityVolume(2, 3, 2, -16, -64, 16, 4, 8, 4),
            new DensityVolume(3, 5, 3, -128, -32, 256, 4, 4, 4),
            new DensityVolume(3, 7, 3, 1024, 0, -2048, 2, 3, 5),
            new DensityVolume(4, 9, 4, -512, -64, -512, 4, 8, 4),
            new DensityVolume(5, 49, 5, -64, -64, 128, 4, 8, 4),
            new DensityVolume(9, 49, 9, 320, -64, -640, 4, 8, 4),
            new DensityVolume(16, 48, 16, -32, -64, 48, 1, 8, 1),
            new DensityVolume(3, 19, 3, 16777210, -16777220, 33554428, 3, 5, 7),
            new DensityVolume(1, 519, 3, -7, -128, 19, 1, 1, 2),
            new DensityVolume(2, 6, 260, 12, -32, -520, 4, 4, 2),
            new DensityVolume(16, 128, 16, 0, -64, 0, 1, 2, 1)
        );

        double[][] scalePairs = new double[][]{
            {0.005, 0.005},
            {0.015625, 0.03125},
            {0.125, 0.25},
            {1.375, 0.625},
            {2.75, 1.875}
        };
        float[] amplitudes = new float[]{1.0f, 0.5f, -0.75f, 0.33333334f, 2.25f};

        long totalVerifiedCells = 0L;
        Random seedRng = new Random(0x2604_0001L);

        for (int vIdx = 0; vIdx < volumes.size(); vIdx++) {
            DensityVolume vol = volumes.get(vIdx);
            int size = vol.size();
            DensityBuffer expectedBuf = DensityBuffer.createUnpooled(size);
            DensityBuffer actualBuf = DensityBuffer.createUnpooled(size);

            float[] expRaw = expectedBuf.asArrayUnsafe();
            float[] actRaw = actualBuf.asArrayUnsafe();
            for (int i = 0; i < size; i++) {
                float init = (seedRng.nextFloat() - 0.5f) * 4.0f;
                expRaw[i] = init;
                actRaw[i] = init;
            }

            for (int oct = 0; oct < noises.size(); oct++) {
                InspectablePerlinNoise noise = noises.get(oct);
                MemorySegment permsSeg = WorldgenScratchPool.allocateImmutablePermsSegment(noise.permsCopy());
                assertTrue(permsSeg.isReadOnly());
                assertThrows(
                    IllegalArgumentException.class,
                    () -> permsSeg.set(ValueLayout.JAVA_BYTE, 0L, (byte) 1)
                );

                double[] sc = scalePairs[(vIdx + oct) % scalePairs.length];
                float amp = amplitudes[(vIdx * 3 + oct) % amplitudes.length];

                noise.addToVolume(expectedBuf, vol, sc[0], sc[1], amp);
                WorldgenStatsSnapshot stats = AnvilPerlinVolumeBridge.executeBoundOrThrow(
                    bindings,
                    permsSeg,
                    noise.rawOffsetX(),
                    noise.rawOffsetY(),
                    noise.rawOffsetZ(),
                    actualBuf,
                    vol,
                    sc[0],
                    sc[1],
                    amp,
                    WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE
                );
                assertEquals(1L, stats.volumesEvaluated());
                assertEquals((long) vol.sizeX() * vol.sizeZ(), stats.columnsEvaluated());
                assertEquals((long) vol.sizeX() * vol.sizeZ() * ((vol.sizeY() / 4) * 4), stats.simdLanesEvaluated());
                assertEquals(size, stats.cellsAccumulated());
            }

            assertZeroUlpArray(expRaw, actRaw, size, vol.toString());
            totalVerifiedCells += size;
        }

        assertEquals(0L, scratch.ensureValuesCapacity(32768).address() & 63L);
        assertTrue(scratch.floatCapacity() >= 32768);
        assertTrue(totalVerifiedCells > 50000L);

        InspectablePerlinNoise faultNoise = noises.get(0);
        MemorySegment faultPerms = WorldgenScratchPool.allocateImmutablePermsSegment(faultNoise.permsCopy());
        DensityVolume tailVol = new DensityVolume(4, 11, 4, -16, -32, 16, 4, 4, 4);
        DensityBuffer cleanBuf = DensityBuffer.createUnpooled(tailVol.size());
        DensityBuffer skipSmoothBuf = DensityBuffer.createUnpooled(tailVol.size());
        DensityBuffer dropTailBuf = DensityBuffer.createUnpooled(tailVol.size());
        cleanBuf.fill(0.25f);
        skipSmoothBuf.fill(0.25f);
        dropTailBuf.fill(0.25f);

        faultNoise.addToVolume(cleanBuf, tailVol, 0.07, 0.13, 1.0f);
        AnvilPerlinVolumeBridge.executeBoundOrThrow(
            bindings,
            faultPerms,
            faultNoise.rawOffsetX(),
            faultNoise.rawOffsetY(),
            faultNoise.rawOffsetZ(),
            skipSmoothBuf,
            tailVol,
            0.07,
            0.13,
            1.0f,
            WorldgenLayouts.ANVIL_WORLDGEN_FAULT_SKIP_SMOOTHSTEP
        );
        WorldgenStatsSnapshot dropStats = AnvilPerlinVolumeBridge.executeBoundOrThrow(
            bindings,
            faultPerms,
            faultNoise.rawOffsetX(),
            faultNoise.rawOffsetY(),
            faultNoise.rawOffsetZ(),
            dropTailBuf,
            tailVol,
            0.07,
            0.13,
            1.0f,
            WorldgenLayouts.ANVIL_WORLDGEN_FAULT_DROP_Y_TAIL
        );
        assertEquals(16L * 8L, dropStats.cellsAccumulated());

        int smoothMismatches = 0;
        int tailMismatches = 0;
        for (int i = 0; i < tailVol.size(); i++) {
            int cleanBits = Float.floatToRawIntBits(cleanBuf.asArrayUnsafe()[i]);
            if (cleanBits != Float.floatToRawIntBits(skipSmoothBuf.asArrayUnsafe()[i])) {
                smoothMismatches++;
            }
            if (cleanBits != Float.floatToRawIntBits(dropTailBuf.asArrayUnsafe()[i])) {
                tailMismatches++;
            }
        }
        assertTrue(smoothMismatches > 0);
        assertTrue(tailMismatches > 0);

        MemorySegment paramsSeg = scratch.paramsSegment();
        MemorySegment valsSeg = scratch.ensureValuesCapacity(tailVol.size());
        AnvilPerlinVolumeBridge.writeParams(
            paramsSeg,
            faultNoise.rawOffsetX(),
            faultNoise.rawOffsetY(),
            faultNoise.rawOffsetZ(),
            0.07,
            0.13,
            tailVol,
            1.0f,
            WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE
        );
        assertEquals(
            AnvilLayouts.ANVIL_ERR_INVALID_ARG,
            bindings.perlinAddToVolumeRaw(MemorySegment.NULL, paramsSeg, valsSeg, tailVol.size(), MemorySegment.NULL)
        );
        assertEquals(
            AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL,
            bindings.perlinAddToVolumeRaw(faultPerms, paramsSeg, valsSeg, tailVol.size() - 1, MemorySegment.NULL)
        );
        paramsSeg.set(ValueLayout.JAVA_INT, 80L, 99);
        assertEquals(
            AnvilLayouts.ANVIL_ERR_INVALID_ARG,
            bindings.perlinAddToVolumeRaw(faultPerms, paramsSeg, valsSeg, tailVol.size(), MemorySegment.NULL)
        );
    }

    @Test
    void smearedPerlinAnd40OctaveBlendedNoiseZeroUlpSingleAndMultiThreadParity(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, WorldgenPerlinFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        WorldgenNative bindings = WorldgenNative.bind(loaded.lookup());

        List<SmearedOctaveSpec> blended40 = new ArrayList<>(40);
        buildBlended40OctaveStack(
            new XoroshiroRandomSource(0x2604_B1E4_DED1L, 0x7F4A_7C15_9E37L),
            1.0,
            1.0,
            80.0,
            160.0,
            8.0,
            blended40
        );
        assertEquals(40, blended40.size());

        List<DensityVolume> volumes = List.of(
            new DensityVolume(5, 49, 5, -64, -64, 128, 4, 8, 4),
            new DensityVolume(5, 49, 5, 0, -16, 0, 4, 4, 4),
            new DensityVolume(3, 27, 3, 16777210, -8, 33554428, 3, 1, 7),
            new DensityVolume(1, 519, 3, -7, -64, 19, 1, 1, 2),
            new DensityVolume(2, 9, 260, 12, -16, -520, 4, 4, 2)
        );

        Random initRng = new Random(0x5EA1_2604L);
        long totalSmearedCells = 0L;

        for (DensityVolume vol : volumes) {
            int size = vol.size();
            DensityBuffer javaBuf = DensityBuffer.createUnpooled(size);
            DensityBuffer zigBuf = DensityBuffer.createUnpooled(size);
            float[] jArr = javaBuf.asArrayUnsafe();
            float[] zArr = zigBuf.asArrayUnsafe();
            for (int i = 0; i < size; i++) {
                float init = (initRng.nextFloat() - 0.5f) * 2.0f;
                jArr[i] = init;
                zArr[i] = init;
            }

            for (SmearedOctaveSpec spec : blended40) {
                spec.noise().addToVolume(javaBuf, vol, spec.xzScale(), spec.yScale(), spec.amplitude());
                WorldgenStatsSnapshot st = AnvilPerlinVolumeBridge.executeSmearedBoundOrThrow(
                    bindings,
                    spec.permsSeg(),
                    spec.noise().rawOffsetX(),
                    spec.noise().rawOffsetY(),
                    spec.noise().rawOffsetZ(),
                    zigBuf,
                    vol,
                    spec.xzScale(),
                    spec.yScale(),
                    spec.noise().rawFudgeYScale(),
                    spec.amplitude(),
                    WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE
                );
                assertEquals(1L, st.volumesEvaluated());
                assertEquals(size, st.cellsAccumulated());
            }

            assertZeroUlpArray(jArr, zArr, size, "Smeared40 " + vol);
            totalSmearedCells += (long) size * blended40.size();
        }
        assertTrue(totalSmearedCells > 200_000L);

        SmearedOctaveSpec faultSpec = blended40.get(15);
        DensityVolume faultVol = new DensityVolume(4, 11, 4, -16, -16, 16, 4, 4, 4);
        DensityBuffer clean = DensityBuffer.createUnpooled(faultVol.size());
        DensityBuffer faultSmooth = DensityBuffer.createUnpooled(faultVol.size());
        DensityBuffer faultTail = DensityBuffer.createUnpooled(faultVol.size());
        clean.fill(0.125f);
        faultSmooth.fill(0.125f);
        faultTail.fill(0.125f);
        faultSpec.noise().addToVolume(clean, faultVol, faultSpec.xzScale(), faultSpec.yScale(), 1.0f);
        AnvilPerlinVolumeBridge.executeSmearedBoundOrThrow(
            bindings,
            faultSpec.permsSeg(),
            faultSpec.noise().rawOffsetX(),
            faultSpec.noise().rawOffsetY(),
            faultSpec.noise().rawOffsetZ(),
            faultSmooth,
            faultVol,
            faultSpec.xzScale(),
            faultSpec.yScale(),
            faultSpec.noise().rawFudgeYScale(),
            1.0f,
            WorldgenLayouts.ANVIL_WORLDGEN_FAULT_SKIP_SMOOTHSTEP
        );
        AnvilPerlinVolumeBridge.executeSmearedBoundOrThrow(
            bindings,
            faultSpec.permsSeg(),
            faultSpec.noise().rawOffsetX(),
            faultSpec.noise().rawOffsetY(),
            faultSpec.noise().rawOffsetZ(),
            faultTail,
            faultVol,
            faultSpec.xzScale(),
            faultSpec.yScale(),
            faultSpec.noise().rawFudgeYScale(),
            1.0f,
            WorldgenLayouts.ANVIL_WORLDGEN_FAULT_DROP_Y_TAIL
        );
        int sDiffs = 0;
        int tDiffs = 0;
        for (int i = 0; i < faultVol.size(); i++) {
            int cb = Float.floatToRawIntBits(clean.asArrayUnsafe()[i]);
            if (cb != Float.floatToRawIntBits(faultSmooth.asArrayUnsafe()[i])) sDiffs++;
            if (cb != Float.floatToRawIntBits(faultTail.asArrayUnsafe()[i])) tDiffs++;
        }
        assertTrue(sDiffs > 0);
        assertTrue(tDiffs > 0);

        AnvilPerlinVolumeBridge.resetRecordedStats();
        AnvilPerlinVolumeBridge.setRecordStats(true);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            int tasks = 24;
            List<CompletableFuture<Long>> futures = new ArrayList<>(tasks);
            for (int t = 0; t < tasks; t++) {
                final int taskId = t;
                futures.add(CompletableFuture.supplyAsync(() -> {
                    DensityVolume vol = new DensityVolume(5, 49, 5, (taskId - 12) * 16, -64, (12 - taskId) * 16, 4, 8, 4);
                    DensityBuffer jBuf = DensityBuffer.createUnpooled(vol.size());
                    DensityBuffer zBuf = DensityBuffer.createUnpooled(vol.size());
                    float seed = (taskId % 9) * 0.0625f;
                    jBuf.fill(seed);
                    zBuf.fill(seed);
                    for (SmearedOctaveSpec spec : blended40) {
                        spec.noise().addToVolume(jBuf, vol, spec.xzScale(), spec.yScale(), spec.amplitude());
                        AnvilPerlinVolumeBridge.executeSmearedBoundOrThrow(
                            bindings,
                            spec.permsSeg(),
                            spec.noise().rawOffsetX(),
                            spec.noise().rawOffsetY(),
                            spec.noise().rawOffsetZ(),
                            zBuf,
                            vol,
                            spec.xzScale(),
                            spec.yScale(),
                            spec.noise().rawFudgeYScale(),
                            spec.amplitude(),
                            WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE
                        );
                    }
                    assertZeroUlpArray(jBuf.asArrayUnsafe(), zBuf.asArrayUnsafe(), vol.size(), "concurrent smeared " + taskId);
                    return (long) vol.size() * blended40.size();
                }, pool));
            }
            long expectedCells = 0L;
            for (CompletableFuture<Long> f : futures) {
                expectedCells += f.join();
            }
            WorldgenStatsSnapshot snap = AnvilPerlinVolumeBridge.snapshotRecordedStats();
            assertEquals(tasks * 40L, snap.volumesEvaluated());
            assertEquals(expectedCells, snap.cellsAccumulated());
        } finally {
            AnvilPerlinVolumeBridge.setRecordStats(false);
            AnvilPerlinVolumeBridge.resetRecordedStats();
            pool.shutdownNow();
        }
    }

    @Test
    void multiThreadedConcurrentExecutionSharesImmutablePermsWithZeroRace(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, WorldgenPerlinFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        WorldgenNative bindings = WorldgenNative.bind(loaded.lookup());

        InspectablePerlinNoise sharedNoiseA = new InspectablePerlinNoise(new XoroshiroRandomSource(10101L, 20202L));
        InspectablePerlinNoise sharedNoiseB = new InspectablePerlinNoise(new XoroshiroRandomSource(30303L, 40404L));
        MemorySegment sharedPermsA = WorldgenScratchPool.allocateImmutablePermsSegment(sharedNoiseA.permsCopy());
        MemorySegment sharedPermsB = WorldgenScratchPool.allocateImmutablePermsSegment(sharedNoiseB.permsCopy());

        AnvilPerlinVolumeBridge.resetRecordedStats();
        AnvilPerlinVolumeBridge.setRecordStats(true);

        int threadCount = 12;
        int taskCount = 96;
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        try {
            List<CompletableFuture<Long>> futures = new ArrayList<>(taskCount);
            for (int t = 0; t < taskCount; t++) {
                final int taskId = t;
                futures.add(CompletableFuture.supplyAsync(() -> {
                    int sizeX = (taskId % 3 == 0) ? 16 : 5;
                    int sizeY = (taskId % 3 == 0) ? 64 : 49;
                    int sizeZ = (taskId % 3 == 0) ? 16 : 5;
                    DensityVolume vol = new DensityVolume(
                        sizeX,
                        sizeY,
                        sizeZ,
                        (taskId - 48) * 16,
                        -64,
                        (48 - taskId) * 16,
                        4,
                        8,
                        4
                    );
                    DensityBuffer javaBuf = DensityBuffer.createUnpooled(vol.size());
                    DensityBuffer zigBuf = DensityBuffer.createUnpooled(vol.size());
                    float init = (taskId % 11) * 0.0625f;
                    javaBuf.fill(init);
                    zigBuf.fill(init);

                    double xz1 = 0.0125 * (1 + (taskId % 5));
                    double y1 = 0.025 * (1 + (taskId % 4));
                    sharedNoiseA.addToVolume(javaBuf, vol, xz1, y1, 0.85f);
                    sharedNoiseB.addToVolume(javaBuf, vol, xz1 * 2.0, y1 * 2.0, 0.425f);

                    AnvilPerlinVolumeBridge.executeBoundOrThrow(
                        bindings,
                        sharedPermsA,
                        sharedNoiseA.rawOffsetX(),
                        sharedNoiseA.rawOffsetY(),
                        sharedNoiseA.rawOffsetZ(),
                        zigBuf,
                        vol,
                        xz1,
                        y1,
                        0.85f,
                        WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE
                    );
                    AnvilPerlinVolumeBridge.executeBoundOrThrow(
                        bindings,
                        sharedPermsB,
                        sharedNoiseB.rawOffsetX(),
                        sharedNoiseB.rawOffsetY(),
                        sharedNoiseB.rawOffsetZ(),
                        zigBuf,
                        vol,
                        xz1 * 2.0,
                        y1 * 2.0,
                        0.425f,
                        WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE
                    );

                    assertZeroUlpArray(javaBuf.asArrayUnsafe(), zigBuf.asArrayUnsafe(), vol.size(), "Concurrent " + taskId);
                    return (long) vol.size() * 2L;
                }, pool));
            }

            long expectedAccumulatedCells = 0L;
            for (CompletableFuture<Long> f : futures) {
                expectedAccumulatedCells += f.join();
            }

            WorldgenStatsSnapshot recorded = AnvilPerlinVolumeBridge.snapshotRecordedStats();
            assertEquals(taskCount * 2L, recorded.volumesEvaluated());
            assertEquals(expectedAccumulatedCells, recorded.cellsAccumulated());
            assertTrue(recorded.simdLanesEvaluated() > 0L);
        } finally {
            AnvilPerlinVolumeBridge.setRecordStats(false);
            AnvilPerlinVolumeBridge.resetRecordedStats();
            pool.shutdownNow();
        }
    }

    private static void assertZeroUlpArray(float[] expRaw, float[] actRaw, int size, String label) {
        for (int i = 0; i < size; i++) {
            int expBits = Float.floatToRawIntBits(expRaw[i]);
            int actBits = Float.floatToRawIntBits(actRaw[i]);
            if (expBits != actBits) {
                throw new AssertionError(
                    "0-ULP mismatch on " + label + " at index " + i
                        + ": expected=" + expRaw[i] + " (0x" + Integer.toHexString(expBits)
                        + "), actual=" + actRaw[i] + " (0x" + Integer.toHexString(actBits) + ")"
                );
            }
        }
    }
}
