package dev.itsuki.anvil.harness.worldgen;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.worldgen.AnvilPerlinVolumeBridge;
import dev.itsuki.anvil.worldgen.WorldgenLayouts;
import dev.itsuki.anvil.worldgen.WorldgenStatsSnapshot;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.SharedConstants;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import net.minecraft.world.level.levelgen.synth.SmearedPerlinNoise;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class WorldgenHarnessSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilHarness-worldgen");

    public static final int WARMUP_PAIRS = 12;
    public static final int MEASURED_PAIRS = 7;
    private static final int BENCH_CHUNK_VOLUMES = 32;
    private static final int BENCH_OCTAVES = 6;

    private static final class CustomSmearedSubclass extends SmearedPerlinNoise {
        CustomSmearedSubclass(RandomSource random, double fudgeYScale) {
            super(random, fudgeYScale);
        }
    }

    private record OctaveLayer(PerlinNoise noise, double xzScale, double yScale, float amplitude) {}

    private record PassOutcome(double elapsedMs, long rawBitsChecksum) {}

    private WorldgenHarnessSuite() {}

    public static void runParityAndFaultSuite(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        if (SharedConstants.DEBUG_ENABLE_FARLANDS) {
            throw new IllegalStateException("DEBUG_ENABLE_FARLANDS unexpectedly active during worldgen parity suite");
        }
        ModuleRegistry registry = ModuleRegistry.global();
        if (!registry.isModuleNativeActive(AnvilModuleId.WORLDGEN_IO)) {
            throw new IllegalStateException("WORLDGEN_IO expected ACTIVE_NATIVE in GameTestServer");
        }

        try {
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, false);
            AnvilPerlinVolumeBridge.setFaultModeOverride(WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE);
            AnvilPerlinVolumeBridge.setRecordStats(false);
            AnvilPerlinVolumeBridge.resetRecordedStats();

            List<PerlinNoise> octaves = List.of(
                new PerlinNoise(new XoroshiroRandomSource(0x2604_1111_AAAAL, 0x9E37_79B9_7F4AL)),
                new PerlinNoise(new LegacyRandomSource(0xCAFE_2604_BEEFL)),
                new PerlinNoise(new XoroshiroRandomSource(-7766554433221100L, 1122334455667788L)),
                new PerlinNoise(new LegacyRandomSource(level.getSeed() ^ 0x5A5A_5A5AL))
            );
            SmearedPerlinNoise smeared = new SmearedPerlinNoise(
                new XoroshiroRandomSource(0x5EA1_0001L, 0x5EA2_0002L),
                1.0
            );
            SmearedPerlinNoise customSubclass = new CustomSmearedSubclass(
                new XoroshiroRandomSource(0x5EA3_0003L, 0x5EA4_0004L),
                2.0
            );

            BlendedNoise blendedNoise = new BlendedNoise(1.0, 1.0, 80.0, 160.0, 8.0);
            DensitySampler blendedSampler = blendedNoise.compileSampler(
                new XoroshiroRandomSource(level.getSeed() ^ 0xB1E4_DED0L, 0x9E37_79B9_2604L)
            );

            List<DensityVolume> shapes = List.of(
                new DensityVolume(3, 5, 3, -16, -64, 16, 4, 8, 4),
                new DensityVolume(4, 7, 4, -64, -32, 128, 4, 4, 4),
                new DensityVolume(5, 49, 5, -256, -64, 512, 4, 8, 4),
                new DensityVolume(9, 49, 9, 1024, -64, -1024, 4, 8, 4),
                new DensityVolume(16, 48, 16, -32, -64, 48, 1, 8, 1),
                new DensityVolume(3, 19, 3, 16777210, -16777220, 33554428, 3, 5, 7),
                new DensityVolume(1, 519, 3, -12, -128, 24, 1, 1, 2)
            );

            double[][] scales = new double[][]{
                {0.00625, 0.0125},
                {0.015625, 0.03125},
                {0.125, 0.25},
                {1.375, 0.625}
            };
            float[] amps = new float[]{1.0f, 0.5f, -0.375f, 0.25f};

            Random initRng = new Random(0x2604_ABCDL);
            long singleThreadCellsVerified = 0L;

            for (int sIdx = 0; sIdx < shapes.size(); sIdx++) {
                DensityVolume vol = shapes.get(sIdx);
                int cells = vol.size();
                DensityBuffer javaBuf = DensityBuffer.createUnpooled(cells);
                DensityBuffer nativeBuf = DensityBuffer.createUnpooled(cells);

                float[] jRaw = javaBuf.asArrayUnsafe();
                float[] nRaw = nativeBuf.asArrayUnsafe();
                for (int i = 0; i < cells; i++) {
                    float seed = (initRng.nextFloat() - 0.5f) * 2.0f;
                    jRaw[i] = seed;
                    nRaw[i] = seed;
                }

                AnvilPerlinVolumeBridge.resetRecordedStats();
                AnvilPerlinVolumeBridge.setRecordStats(true);
                registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, true);
                for (int o = 0; o < octaves.size(); o++) {
                    double[] sc = scales[(sIdx + o) % scales.length];
                    octaves.get(o).addToVolume(javaBuf, vol, sc[0], sc[1], amps[o]);
                }
                smeared.addToVolume(javaBuf, vol, 0.025, 0.05, 0.35f);
                customSubclass.addToVolume(javaBuf, vol, 0.03125, 0.0625, 0.2f);
                WorldgenStatsSnapshot javaStats = AnvilPerlinVolumeBridge.snapshotRecordedStats();
                if (javaStats.volumesEvaluated() != 0L) {
                    throw new IllegalStateException("FALLBACK_JAVA unexpectedly invoked native kernel: " + javaStats);
                }

                AnvilPerlinVolumeBridge.resetRecordedStats();
                registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, false);
                for (int o = 0; o < octaves.size(); o++) {
                    double[] sc = scales[(sIdx + o) % scales.length];
                    octaves.get(o).addToVolume(nativeBuf, vol, sc[0], sc[1], amps[o]);
                }
                smeared.addToVolume(nativeBuf, vol, 0.025, 0.05, 0.35f);
                customSubclass.addToVolume(nativeBuf, vol, 0.03125, 0.0625, 0.2f);
                WorldgenStatsSnapshot nativeStats = AnvilPerlinVolumeBridge.snapshotRecordedStats();

                long expectedNativeVolumes = cells >= AnvilPerlinVolumeBridge.MIN_MIXIN_VOLUME_CELLS
                    ? (octaves.size() + 1L)
                    : 0L;
                if (nativeStats.volumesEvaluated() != expectedNativeVolumes) {
                    throw new IllegalStateException(
                        "Expected " + expectedNativeVolumes + " native volume calls for " + vol
                            + " but recorded " + nativeStats
                    );
                }
                if (expectedNativeVolumes > 0L && nativeStats.cellsAccumulated() != expectedNativeVolumes * cells) {
                    throw new IllegalStateException("Unexpected cellsAccumulated on " + vol + ": " + nativeStats);
                }

                assertZeroUlpMatch(jRaw, nRaw, cells, "single-thread " + vol);

                if (cells >= AnvilPerlinVolumeBridge.MIN_MIXIN_VOLUME_CELLS) {
                    DensityBuffer blendedJava = DensityBuffer.createUnpooled(cells);
                    DensityBuffer blendedNative = DensityBuffer.createUnpooled(cells);
                    registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, true);
                    blendedSampler.sampleVolume(SamplerContext.EMPTY_UNCACHED, blendedJava, vol);

                    AnvilPerlinVolumeBridge.resetRecordedStats();
                    registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, false);
                    blendedSampler.sampleVolume(SamplerContext.EMPTY_UNCACHED, blendedNative, vol);
                    WorldgenStatsSnapshot blendedStats = AnvilPerlinVolumeBridge.snapshotRecordedStats();
                    if (blendedStats.volumesEvaluated() != 40L) {
                        throw new IllegalStateException(
                            "Expected 40 SmearedPerlinNoise native octave volumes for BlendedNoise on "
                                + vol + " but recorded " + blendedStats
                        );
                    }
                    assertZeroUlpMatch(
                        blendedJava.asArrayUnsafe(),
                        blendedNative.asArrayUnsafe(),
                        cells,
                        "BlendedNoise-40oct " + vol
                    );
                }

                singleThreadCellsVerified += cells;
            }

            long concurrentCellsVerified = runConcurrentLiveMixinCheck(registry, octaves, blendedSampler);

            DensityVolume faultVol = new DensityVolume(4, 11, 4, -16, -32, 16, 4, 4, 4);
            PerlinNoise faultNoise = octaves.get(0);
            DensityBuffer refBuf = DensityBuffer.createUnpooled(faultVol.size());
            DensityBuffer smoothFaultBuf = DensityBuffer.createUnpooled(faultVol.size());
            DensityBuffer tailFaultBuf = DensityBuffer.createUnpooled(faultVol.size());
            refBuf.fill(0.5f);
            smoothFaultBuf.fill(0.5f);
            tailFaultBuf.fill(0.5f);

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, true);
            faultNoise.addToVolume(refBuf, faultVol, 0.07, 0.13, 1.0f);

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, false);
            AnvilPerlinVolumeBridge.setFaultModeOverride(WorldgenLayouts.ANVIL_WORLDGEN_FAULT_SKIP_SMOOTHSTEP);
            faultNoise.addToVolume(smoothFaultBuf, faultVol, 0.07, 0.13, 1.0f);

            AnvilPerlinVolumeBridge.setFaultModeOverride(WorldgenLayouts.ANVIL_WORLDGEN_FAULT_DROP_Y_TAIL);
            faultNoise.addToVolume(tailFaultBuf, faultVol, 0.07, 0.13, 1.0f);
            AnvilPerlinVolumeBridge.setFaultModeOverride(WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE);

            int skipSmoothDiffs = countRawBitDiffs(refBuf.asArrayUnsafe(), smoothFaultBuf.asArrayUnsafe(), faultVol.size());
            if (skipSmoothDiffs <= 0) {
                throw new IllegalStateException("Negative fault control SKIP_SMOOTHSTEP produced 0 diffs");
            }

            int dropTailBodyDiffs = 0;
            int dropTailRemainderDiffs = 0;
            float[] refArr = refBuf.asArrayUnsafe();
            float[] tailArr = tailFaultBuf.asArrayUnsafe();
            int cols = faultVol.sizeX() * faultVol.sizeZ();
            int sy = faultVol.sizeY();
            int simdBody = (sy / 4) * 4;
            for (int c = 0; c < cols; c++) {
                int base = c * sy;
                for (int iy = 0; iy < simdBody; iy++) {
                    if (Float.floatToRawIntBits(refArr[base + iy]) != Float.floatToRawIntBits(tailArr[base + iy])) {
                        dropTailBodyDiffs++;
                    }
                }
                for (int iy = simdBody; iy < sy; iy++) {
                    if (Float.floatToRawIntBits(refArr[base + iy]) != Float.floatToRawIntBits(tailArr[base + iy])) {
                        dropTailRemainderDiffs++;
                    }
                }
            }
            if (dropTailBodyDiffs != 0 || dropTailRemainderDiffs <= 0) {
                throw new IllegalStateException(
                    "Negative fault control DROP_Y_TAIL unexpected diffs: body="
                        + dropTailBodyDiffs + ", tail=" + dropTailRemainderDiffs
                );
            }

            LOGGER.info(
                "WorldgenHarnessSuite parity/fault PASSED: single_thread_cells={}, concurrent_cells={}, skip_smooth_diffs={}, drop_tail_diffs={}",
                singleThreadCellsVerified,
                concurrentCellsVerified,
                skipSmoothDiffs,
                dropTailRemainderDiffs
            );
        } finally {
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, false);
            AnvilPerlinVolumeBridge.setFaultModeOverride(WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE);
            AnvilPerlinVolumeBridge.setRecordStats(false);
            AnvilPerlinVolumeBridge.resetRecordedStats();
        }
    }

    private static long runConcurrentLiveMixinCheck(
        ModuleRegistry registry,
        List<PerlinNoise> sharedOctaves,
        DensitySampler sharedBlendedSampler
    ) {
        int taskCount = 24;
        List<DensityVolume> taskVolumes = new ArrayList<>(taskCount);
        List<float[]> expectedOutputs = new ArrayList<>(taskCount);

        registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, true);
        for (int t = 0; t < taskCount; t++) {
            DensityVolume vol = new DensityVolume(5, 49, 5, (t - 12) * 16, -64, (12 - t) * 16, 4, 8, 4);
            taskVolumes.add(vol);
            DensityBuffer buf = DensityBuffer.createUnpooled(vol.size());
            sharedBlendedSampler.sampleVolume(SamplerContext.EMPTY_UNCACHED, buf, vol);
            for (int o = 0; o < sharedOctaves.size(); o++) {
                double scale = 0.01 * (1 + o);
                sharedOctaves.get(o).addToVolume(buf, vol, scale, scale * 1.5, 1.0f / (1 + o));
            }
            expectedOutputs.add(Arrays.copyOf(buf.asArrayUnsafe(), vol.size()));
        }

        registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, false);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<CompletableFuture<Long>> futures = new ArrayList<>(taskCount);
            for (int t = 0; t < taskCount; t++) {
                final int taskId = t;
                futures.add(CompletableFuture.supplyAsync(() -> {
                    DensityVolume vol = taskVolumes.get(taskId);
                    DensityBuffer buf = DensityBuffer.createUnpooled(vol.size());
                    sharedBlendedSampler.sampleVolume(SamplerContext.EMPTY_UNCACHED, buf, vol);
                    for (int o = 0; o < sharedOctaves.size(); o++) {
                        double scale = 0.01 * (1 + o);
                        sharedOctaves.get(o).addToVolume(buf, vol, scale, scale * 1.5, 1.0f / (1 + o));
                    }
                    assertZeroUlpMatch(expectedOutputs.get(taskId), buf.asArrayUnsafe(), vol.size(), "concurrent task " + taskId);
                    return (long) vol.size();
                }, pool));
            }
            long total = 0L;
            for (CompletableFuture<Long> f : futures) {
                total += f.join();
            }
            return total;
        } finally {
            pool.shutdownNow();
        }
    }

    public static void runBenchmarkSuite(ServerLevel level, String loader) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(loader, "loader");

        ModuleRegistry registry = ModuleRegistry.global();
        if (!registry.isModuleNativeActive(AnvilModuleId.WORLDGEN_IO)) {
            throw new IllegalStateException("WORLDGEN_IO must be ACTIVE_NATIVE for benchmark suite");
        }

        List<DensityVolume> chunkVolumes = new ArrayList<>(BENCH_CHUNK_VOLUMES);
        List<DensityBuffer> scratchBuffers = new ArrayList<>(BENCH_CHUNK_VOLUMES);
        for (int i = 0; i < BENCH_CHUNK_VOLUMES; i++) {
            int cx = (i % 8) - 4;
            int cz = (i / 8) - 2;
            DensityVolume vol = new DensityVolume(16, 48, 16, cx * 16, -64, cz * 16, 1, 8, 1);
            chunkVolumes.add(vol);
            scratchBuffers.add(DensityBuffer.createUnpooled(vol.size()));
        }

        List<OctaveLayer> fbmStack = new ArrayList<>(BENCH_OCTAVES);
        double freq = 0.005;
        float amp = 1.0f;
        for (int o = 0; o < BENCH_OCTAVES; o++) {
            PerlinNoise noise = (o % 2 == 0)
                ? new SmearedPerlinNoise(
                    new XoroshiroRandomSource(0x2604_F000L + o * 977L, 0x7F4A_7C15L + o * 131L),
                    684.412 * 8.0 / (1 << o)
                )
                : new PerlinNoise(
                    new XoroshiroRandomSource(0x2604_F000L + o * 977L, 0x7F4A_7C15L + o * 131L)
                );
            fbmStack.add(new OctaveLayer(noise, freq, freq * 1.5, amp));
            freq *= 2.0;
            amp *= 0.5f;
        }

        double[] javaTimesMs = new double[MEASURED_PAIRS];
        double[] nativeTimesMs = new double[MEASURED_PAIRS];
        int errorCount = 0;

        try {
            AnvilPerlinVolumeBridge.setFaultModeOverride(WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE);
            AnvilPerlinVolumeBridge.setRecordStats(false);
            AnvilPerlinVolumeBridge.resetRecordedStats();

            for (int w = 0; w < WARMUP_PAIRS; w++) {
                if ((w & 1) == 0) {
                    executeBenchmarkPass(registry, true, chunkVolumes, scratchBuffers, fbmStack);
                    executeBenchmarkPass(registry, false, chunkVolumes, scratchBuffers, fbmStack);
                } else {
                    executeBenchmarkPass(registry, false, chunkVolumes, scratchBuffers, fbmStack);
                    executeBenchmarkPass(registry, true, chunkVolumes, scratchBuffers, fbmStack);
                }
            }

            AnvilPerlinVolumeBridge.resetRecordedStats();
            for (int p = 0; p < MEASURED_PAIRS; p++) {
                PassOutcome javaOut;
                PassOutcome nativeOut;
                if ((p & 1) == 0) {
                    AnvilPerlinVolumeBridge.setRecordStats(false);
                    javaOut = executeBenchmarkPass(registry, true, chunkVolumes, scratchBuffers, fbmStack);
                    AnvilPerlinVolumeBridge.setRecordStats(true);
                    nativeOut = executeBenchmarkPass(registry, false, chunkVolumes, scratchBuffers, fbmStack);
                } else {
                    AnvilPerlinVolumeBridge.setRecordStats(true);
                    nativeOut = executeBenchmarkPass(registry, false, chunkVolumes, scratchBuffers, fbmStack);
                    AnvilPerlinVolumeBridge.setRecordStats(false);
                    javaOut = executeBenchmarkPass(registry, true, chunkVolumes, scratchBuffers, fbmStack);
                }
                javaTimesMs[p] = javaOut.elapsedMs();
                nativeTimesMs[p] = nativeOut.elapsedMs();
                if (javaOut.rawBitsChecksum() != nativeOut.rawBitsChecksum()) {
                    errorCount++;
                }
            }

            WorldgenStatsSnapshot stats = AnvilPerlinVolumeBridge.snapshotRecordedStats();
            if (stats.volumesEvaluated() <= 0L || stats.simdLanesEvaluated() <= 0L || stats.cellsAccumulated() <= 0L) {
                errorCount++;
            }

            boolean checksumMatched = (errorCount == 0);
            double[] javaSorted = Arrays.copyOf(javaTimesMs, MEASURED_PAIRS);
            double[] nativeSorted = Arrays.copyOf(nativeTimesMs, MEASURED_PAIRS);
            Arrays.sort(javaSorted);
            Arrays.sort(nativeSorted);

            double javaMedian = javaSorted[MEASURED_PAIRS / 2];
            double javaMin = javaSorted[0];
            double javaMax = javaSorted[MEASURED_PAIRS - 1];
            double nativeMedian = nativeSorted[MEASURED_PAIRS / 2];
            double nativeMin = nativeSorted[0];
            double nativeMax = nativeSorted[MEASURED_PAIRS - 1];
            double speedup = nativeMedian > 0.0 ? (javaMedian / nativeMedian) : 0.0;

            String json = String.format(
                Locale.ROOT,
                """
                {
                  "slice": "worldgen",
                  "loader": "%s",
                  "chunk_volumes_per_pass": %d,
                  "octaves_per_volume": %d,
                  "cells_per_pass": %d,
                  "warmup_pairs": %d,
                  "measured_pairs": %d,
                  "error_count": %d,
                  "checksum_matched": %s,
                  "fallback_java_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
                  "active_native_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
                  "speedup_ratio": %.3f,
                  "work_counters": {
                    "volumes_evaluated": %d,
                    "columns_evaluated": %d,
                    "simd_lanes_evaluated": %d,
                    "cells_accumulated": %d
                  }
                }
                """,
                loader,
                BENCH_CHUNK_VOLUMES,
                BENCH_OCTAVES,
                BENCH_CHUNK_VOLUMES * 16 * 48 * 16 * BENCH_OCTAVES,
                WARMUP_PAIRS,
                MEASURED_PAIRS,
                errorCount,
                checksumMatched,
                javaMedian,
                javaMin,
                javaMax,
                nativeMedian,
                nativeMin,
                nativeMax,
                speedup,
                stats.volumesEvaluated(),
                stats.columnsEvaluated(),
                stats.simdLanesEvaluated(),
                stats.cellsAccumulated()
            );

            Path outPath = Path.of("anvil-bench-worldgen-" + loader + ".json");
            Files.writeString(outPath, json, StandardCharsets.UTF_8);

            if (!checksumMatched) {
                throw new IllegalStateException("Worldgen benchmark failed validation: " + json);
            }

            LOGGER.info(
                "WorldgenHarnessSuite benchmark PASSED on {}: Java median={} ms [{}..{}], Zig median={} ms [{}..{}], speedup={}x, cells_accumulated={}",
                loader,
                String.format(Locale.ROOT, "%.3f", javaMedian),
                String.format(Locale.ROOT, "%.3f", javaMin),
                String.format(Locale.ROOT, "%.3f", javaMax),
                String.format(Locale.ROOT, "%.3f", nativeMedian),
                String.format(Locale.ROOT, "%.3f", nativeMin),
                String.format(Locale.ROOT, "%.3f", nativeMax),
                String.format(Locale.ROOT, "%.3f", speedup),
                stats.cellsAccumulated()
            );
        } catch (IOException e) {
            throw new RuntimeException("Failed writing worldgen benchmark report", e);
        } finally {
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, false);
            AnvilPerlinVolumeBridge.setFaultModeOverride(WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE);
            AnvilPerlinVolumeBridge.setRecordStats(false);
            AnvilPerlinVolumeBridge.resetRecordedStats();
        }
    }

    private static PassOutcome executeBenchmarkPass(
        ModuleRegistry registry,
        boolean fallbackJava,
        List<DensityVolume> volumes,
        List<DensityBuffer> buffers,
        List<OctaveLayer> stack
    ) {
        registry.setModuleDispatchFallbackOverride(AnvilModuleId.WORLDGEN_IO, fallbackJava);
        for (int i = 0; i < buffers.size(); i++) {
            buffers.get(i).fill(0.0f);
        }

        long t0 = System.nanoTime();
        for (int i = 0; i < volumes.size(); i++) {
            DensityVolume vol = volumes.get(i);
            DensityBuffer buf = buffers.get(i);
            for (int o = 0; o < stack.size(); o++) {
                OctaveLayer layer = stack.get(o);
                layer.noise().addToVolume(buf, vol, layer.xzScale(), layer.yScale(), layer.amplitude());
            }
        }
        long elapsedNs = System.nanoTime() - t0;

        long hash = 0x9E37_79B9_7F4A_7C15L;
        for (int i = 0; i < buffers.size(); i++) {
            float[] raw = buffers.get(i).asArrayUnsafe();
            int len = volumes.get(i).size();
            for (int k = 0; k < len; k++) {
                long bits = Integer.toUnsignedLong(Float.floatToRawIntBits(raw[k]));
                hash ^= bits + 0x9E37_79B9_7F4A_7C15L + (hash << 6) + (hash >>> 2);
            }
        }
        return new PassOutcome(elapsedNs / 1_000_000.0, hash);
    }

    private static void assertZeroUlpMatch(float[] expected, float[] actual, int len, String context) {
        for (int i = 0; i < len; i++) {
            int eb = Float.floatToRawIntBits(expected[i]);
            int ab = Float.floatToRawIntBits(actual[i]);
            if (eb != ab) {
                throw new IllegalStateException(
                    "0-ULP parity mismatch in " + context + " at cell " + i
                        + ": expected=" + expected[i] + " (0x" + Integer.toHexString(eb)
                        + "), actual=" + actual[i] + " (0x" + Integer.toHexString(ab) + ")"
                );
            }
        }
    }

    private static int countRawBitDiffs(float[] a, float[] b, int len) {
        int diffs = 0;
        for (int i = 0; i < len; i++) {
            if (Float.floatToRawIntBits(a[i]) != Float.floatToRawIntBits(b[i])) {
                diffs++;
            }
        }
        return diffs;
    }
}
