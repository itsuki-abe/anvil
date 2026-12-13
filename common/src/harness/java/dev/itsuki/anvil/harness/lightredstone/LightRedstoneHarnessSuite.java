package dev.itsuki.anvil.harness.lightredstone;

import dev.itsuki.anvil.lightredstone.AnvilBlockLightBridge;
import dev.itsuki.anvil.lightredstone.AnvilBlockLightEngineAccess;
import dev.itsuki.anvil.lightredstone.LightRedstoneLayouts;
import dev.itsuki.anvil.lightredstone.LightRedstoneStatsSnapshot;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LightBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.BlockLightEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LightRedstoneHarnessSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilHarness-lightredstone");

    private static final int MIN_CX = -2;
    private static final int MAX_CX = 1;
    private static final int MIN_SY = -2;
    private static final int MAX_SY = 1;
    private static final int MIN_CZ = -2;
    private static final int MAX_CZ = 1;

    private static final int WARMUP_PAIRS = 12;
    private static final int MEASURED_PAIRS = 7;
    private static final int WAVES_PER_BENCH_PASS = 6;
    private static final int LATTICE_NODE_COUNT = 96;

    private record PassOutcome(long rollingChecksum, long totalWorkSteps) {}

    public record LightBenchReport(
        String loader,
        int latticeNodes,
        int wavesPerPass,
        int measuredPairs,
        int errorCount,
        boolean checksumMatched,
        double javaMedianMs,
        double javaMinMs,
        double javaMaxMs,
        double nativeMedianMs,
        double nativeMinMs,
        double nativeMaxMs,
        double speedupRatio,
        LightRedstoneStatsSnapshot workStats
    ) {
        public String toJson() {
            return String.format(
                Locale.ROOT,
                """
                {
                  "slice": "lightredstone",
                  "loader": "%s",
                  "lattice_nodes": %d,
                  "waves_per_pass": %d,
                  "measured_pairs": %d,
                  "error_count": %d,
                  "checksum_matched": %s,
                  "fallback_java_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
                  "active_native_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
                  "speedup_ratio": %.3f,
                  "work_counters": {
                    "batches_executed": %d,
                    "nodes_checked": %d,
                    "decrease_steps": %d,
                    "increase_steps": %d,
                    "nibbles_written": %d
                  }
                }
                """,
                loader,
                latticeNodes,
                wavesPerPass,
                measuredPairs,
                errorCount,
                checksumMatched,
                javaMedianMs,
                javaMinMs,
                javaMaxMs,
                nativeMedianMs,
                nativeMinMs,
                nativeMaxMs,
                speedupRatio,
                workStats.batchesExecuted(),
                workStats.nodesChecked(),
                workStats.decreaseSteps(),
                workStats.increaseSteps(),
                workStats.nibblesWritten()
            );
        }
    }

    private static final class IsolatedLightArena implements AutoCloseable {
        final ServerLevel level;
        final Long2ObjectOpenHashMap<LevelChunk> chunksByPos = new Long2ObjectOpenHashMap<>();

        IsolatedLightArena(ServerLevel level) {
            this.level = level;
            for (int cx = MIN_CX - 1; cx <= MAX_CX + 1; cx++) {
                for (int cz = MIN_CZ - 1; cz <= MAX_CZ + 1; cz++) {
                    long ck = ChunkPos.pack(cx, cz);
                    chunksByPos.put(ck, new LevelChunk(level, new ChunkPos(cx, cz)));
                }
            }
        }

        void clearVolumeToAir() {
            BlockState air = Blocks.AIR.defaultBlockState();
            for (int cx = MIN_CX; cx <= MAX_CX; cx++) {
                for (int cz = MIN_CZ; cz <= MAX_CZ; cz++) {
                    LevelChunk chunk = chunksByPos.get(ChunkPos.pack(cx, cz));
                    for (int sy = MIN_SY; sy <= MAX_SY; sy++) {
                        LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(sy));
                        if (!section.hasOnlyAir()) {
                            for (int ly = 0; ly < 16; ly++) {
                                for (int lz = 0; lz < 16; lz++) {
                                    for (int lx = 0; lx < 16; lx++) {
                                        if (!section.getBlockState(lx, ly, lz).isAir()) {
                                            section.setBlockState(lx, ly, lz, air, false);
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        void setVoxel(int x, int y, int z, BlockState state) {
            int cx = SectionPos.blockToSectionCoord(x);
            int sy = SectionPos.blockToSectionCoord(y);
            int cz = SectionPos.blockToSectionCoord(z);
            LevelChunk chunk = chunksByPos.get(ChunkPos.pack(cx, cz));
            if (chunk == null) {
                throw new IllegalArgumentException("Out-of-arena coordinates: " + x + "," + y + "," + z);
            }
            LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(sy));
            section.setBlockState(x & 15, y & 15, z & 15, state, false);
        }

        BlockLightEngine createInitializedEngine(LongOpenHashSet affectedTracker) {
            LightChunkGetter getter = new LightChunkGetter() {
                @Override
                public LightChunk getChunkForLighting(int cx, int cz) {
                    return chunksByPos.get(ChunkPos.pack(cx, cz));
                }

                @Override
                public void onLightUpdate(LightLayer layer, SectionPos pos) {
                    if (affectedTracker != null && layer == LightLayer.BLOCK) {
                        affectedTracker.add(pos.asLong());
                    }
                }

                @Override
                public BlockGetter getLevel() {
                    return level;
                }
            };

            BlockLightEngine engine = new BlockLightEngine(getter);
            for (int cx = MIN_CX; cx <= MAX_CX; cx++) {
                for (int cz = MIN_CZ; cz <= MAX_CZ; cz++) {
                    for (int sy = MIN_SY; sy <= MAX_SY; sy++) {
                        engine.updateSectionStatus(SectionPos.of(cx, sy, cz), false);
                    }
                    engine.setLightEnabled(new ChunkPos(cx, cz), true);
                }
            }
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, true);
            try {
                engine.runLightUpdates();
            } finally {
                ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);
            }
            if (affectedTracker != null) {
                affectedTracker.clear();
            }
            return engine;
        }

        @Override
        public void close() {
            chunksByPos.clear();
        }
    }

    private LightRedstoneHarnessSuite() {}

    public static void runParityAndFaultSuite(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        ModuleRegistry.global().setForceFallbackOverride(false);
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);
        if (!ModuleRegistry.global().isModuleNativeActive(AnvilModuleId.LIGHTING_REDSTONE)) {
            throw new AssertionError("LIGHTING_REDSTONE is not ACTIVE_NATIVE");
        }

        long totalSectionsCompared = 0L;
        long totalNibblesCompared = 0L;

        try (IsolatedLightArena arena = new IsolatedLightArena(level)) {
            LongOpenHashSet affectedJava = new LongOpenHashSet();
            LongOpenHashSet affectedNative = new LongOpenHashSet();
            BlockLightEngine engineJava = arena.createInitializedEngine(affectedJava);
            BlockLightEngine engineNative = arena.createInitializedEngine(affectedNative);
            try {
                AnvilBlockLightBridge bridge =
                    ((AnvilBlockLightEngineAccess) (Object) engineNative).anvilEnsureLightBridge();
                if (bridge == null) {
                    throw new AssertionError("AnvilBlockLightBridge unavailable on BlockLightEngine");
                }

                int baseZ = (MIN_CZ + 2) << 4;
                List<BlockPos> placedEmitters = new ArrayList<>();

                for (int strength = 1; strength <= 15; strength++) {
                    int x = -15 + (strength * 2);
                    int y = (strength % 2 == 0) ? -1 : 0;
                    int z = baseZ + ((strength % 3) - 1) * 3;
                    BlockState emitterState = switch (strength) {
                        case 15 -> (strength == 15) ? Blocks.GLOWSTONE.defaultBlockState() : Blocks.SEA_LANTERN.defaultBlockState();
                        case 14 -> Blocks.TORCH.defaultBlockState();
                        case 10 -> Blocks.SOUL_TORCH.defaultBlockState();
                        case 7 -> Blocks.REDSTONE_TORCH.defaultBlockState();
                        default -> Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, strength);
                    };
                    BlockPos pos = new BlockPos(x, y, z);
                    arena.setVoxel(x, y, z, emitterState);
                    placedEmitters.add(pos);
                }

                BlockPos negCornerLamp = new BlockPos(-1, -1, baseZ - 1);
                BlockPos posCornerLamp = new BlockPos(0, 0, baseZ);
                arena.setVoxel(negCornerLamp.getX(), negCornerLamp.getY(), negCornerLamp.getZ(), Blocks.SEA_LANTERN.defaultBlockState());
                arena.setVoxel(posCornerLamp.getX(), posCornerLamp.getY(), posCornerLamp.getZ(), Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, 13));
                placedEmitters.add(negCornerLamp);
                placedEmitters.add(posCornerLamp);

                checkAll(engineJava, engineNative, placedEmitters);
                bridge.setAccumulateStatsEnabled(true);
                int workJ1 = runJavaUpdates(engineJava);
                int workN1 = runNativeUpdates(engineNative);
                LightRedstoneStatsSnapshot stats1 = bridge.accumulatedStats();
                bridge.setAccumulateStatsEnabled(false);

                if (stats1.batchesExecuted() != 1L || stats1.nibblesWritten() <= 0L) {
                    throw new AssertionError("Phase 1 native BFS did not execute: " + stats1);
                }
                if (workJ1 != workN1) {
                    throw new AssertionError("Phase 1 work count mismatch: java=" + workJ1 + " native=" + workN1);
                }
                if (!affectedJava.equals(affectedNative)) {
                    throw new AssertionError("Phase 1 onLightUpdate sections mismatch");
                }
                long secChecked = assertZeroDataLayerDiff("phase1-multi-emitter-placement", engineJava, engineNative);
                totalSectionsCompared += secChecked;
                totalNibblesCompared += secChecked * 4096L;
                affectedJava.clear();
                affectedNative.clear();

                List<BlockPos> wallBlocks = new ArrayList<>();
                BlockState stone = Blocks.STONE.defaultBlockState();
                BlockState tinted = Blocks.TINTED_GLASS.defaultBlockState();
                BlockState water = Blocks.WATER.defaultBlockState();
                for (int y = -6; y <= 6; y++) {
                    for (int z = baseZ - 8; z <= baseZ + 8; z++) {
                        int x = 2;
                        BlockPos wp = new BlockPos(x, y, z);
                        if (!placedEmitters.contains(wp)) {
                            BlockState ws = (y == 0 && z == baseZ) ? water : ((Math.abs(z - baseZ) == 4) ? tinted : stone);
                            arena.setVoxel(x, y, z, ws);
                            wallBlocks.add(wp);
                        }
                    }
                }
                for (int x = -12; x <= 12; x++) {
                    for (int y = -4; y <= 4; y++) {
                        int z = baseZ + 2;
                        BlockPos wp = new BlockPos(x, y, z);
                        if (!placedEmitters.contains(wp)) {
                            arena.setVoxel(x, y, z, stone);
                            wallBlocks.add(wp);
                        }
                    }
                }

                checkAll(engineJava, engineNative, wallBlocks);
                bridge.setAccumulateStatsEnabled(true);
                int workJ2 = runJavaUpdates(engineJava);
                int workN2 = runNativeUpdates(engineNative);
                LightRedstoneStatsSnapshot stats2 = bridge.accumulatedStats();
                bridge.setAccumulateStatsEnabled(false);

                if (stats2.batchesExecuted() != 1L || stats2.decreaseSteps() <= 0L) {
                    throw new AssertionError("Phase 2 corridor occlusion native BFS did not execute: " + stats2);
                }
                if (workJ2 != workN2 || !affectedJava.equals(affectedNative)) {
                    throw new AssertionError("Phase 2 work/affected mismatch: java=" + workJ2 + " native=" + workN2);
                }
                secChecked = assertZeroDataLayerDiff("phase2-stone-corridors-and-dampeners", engineJava, engineNative);
                totalSectionsCompared += secChecked;
                totalNibblesCompared += secChecked * 4096L;
                affectedJava.clear();
                affectedNative.clear();

                List<BlockPos> removals = new ArrayList<>();
                BlockState air = Blocks.AIR.defaultBlockState();
                for (int i = 0; i < placedEmitters.size(); i += 2) {
                    BlockPos ep = placedEmitters.get(i);
                    arena.setVoxel(ep.getX(), ep.getY(), ep.getZ(), air);
                    removals.add(ep);
                }
                for (int i = 0; i < wallBlocks.size(); i += 3) {
                    BlockPos wp = wallBlocks.get(i);
                    arena.setVoxel(wp.getX(), wp.getY(), wp.getZ(), air);
                    removals.add(wp);
                }

                checkAll(engineJava, engineNative, removals);
                bridge.setAccumulateStatsEnabled(true);
                int workJ3 = runJavaUpdates(engineJava);
                int workN3 = runNativeUpdates(engineNative);
                LightRedstoneStatsSnapshot stats3 = bridge.accumulatedStats();
                bridge.setAccumulateStatsEnabled(false);

                if (stats3.batchesExecuted() != 1L || stats3.decreaseSteps() <= 0L || stats3.increaseSteps() <= 0L) {
                    throw new AssertionError("Phase 3 removal & re-flood native BFS did not execute: " + stats3);
                }
                if (workJ3 != workN3 || !affectedJava.equals(affectedNative)) {
                    throw new AssertionError("Phase 3 work/affected mismatch: java=" + workJ3 + " native=" + workN3);
                }
                secChecked = assertZeroDataLayerDiff("phase3-light-and-wall-removal", engineJava, engineNative);
                totalSectionsCompared += secChecked;
                totalNibblesCompared += secChecked * 4096L;
                affectedJava.clear();
                affectedNative.clear();

                List<BlockPos> partialOccluders = List.of(
                    new BlockPos(-3, 0, baseZ),
                    new BlockPos(-2, 0, baseZ),
                    new BlockPos(1, -1, baseZ - 1),
                    new BlockPos(1, 0, baseZ - 1)
                );
                BlockState slab = Blocks.OAK_SLAB.defaultBlockState();
                BlockState stair = Blocks.OAK_STAIRS.defaultBlockState()
                    .setValue(StairBlock.FACING, Direction.EAST)
                    .setValue(StairBlock.HALF, Half.TOP);
                for (int i = 0; i < partialOccluders.size(); i++) {
                    BlockPos pp = partialOccluders.get(i);
                    arena.setVoxel(pp.getX(), pp.getY(), pp.getZ(), (i % 2 == 0) ? slab : stair);
                }

                checkAll(engineJava, engineNative, partialOccluders);
                bridge.setAccumulateStatsEnabled(true);
                int workJ4 = runJavaUpdates(engineJava);
                int workN4 = runNativeUpdates(engineNative);
                LightRedstoneStatsSnapshot stats4 = bridge.accumulatedStats();
                bridge.setAccumulateStatsEnabled(false);

                if (stats4.batchesExecuted() != 0L) {
                    throw new AssertionError("Phase 4 partial occluder must fall back cleanly to Vanilla, got stats=" + stats4);
                }
                if (workJ4 != workN4 || !affectedJava.equals(affectedNative)) {
                    throw new AssertionError("Phase 4 partial occluder fallback work/affected mismatch");
                }
                secChecked = assertZeroDataLayerDiff("phase4-partial-occluder-fallback", engineJava, engineNative);
                totalSectionsCompared += secChecked;
                totalNibblesCompared += secChecked * 4096L;
                affectedJava.clear();
                affectedNative.clear();

                for (BlockPos pp : partialOccluders) {
                    arena.setVoxel(pp.getX(), pp.getY(), pp.getZ(), air);
                }
                checkAll(engineJava, engineNative, partialOccluders);
                runJavaUpdates(engineJava);
                runNativeUpdates(engineNative);
                affectedJava.clear();
                affectedNative.clear();

                BlockPos resumeLamp = new BlockPos(-6, 3, baseZ - 4);
                arena.setVoxel(resumeLamp.getX(), resumeLamp.getY(), resumeLamp.getZ(), Blocks.GLOWSTONE.defaultBlockState());
                checkAll(engineJava, engineNative, List.of(resumeLamp));
                bridge.setAccumulateStatsEnabled(true);
                runJavaUpdates(engineJava);
                runNativeUpdates(engineNative);
                LightRedstoneStatsSnapshot resumeStats = bridge.accumulatedStats();
                bridge.setAccumulateStatsEnabled(false);
                if (resumeStats.batchesExecuted() != 1L) {
                    throw new AssertionError("Native acceleration did not resume after removing partial occluders: " + resumeStats);
                }
                secChecked = assertZeroDataLayerDiff("phase4b-post-partial-occluder-resume", engineJava, engineNative);
                totalSectionsCompared += secChecked;
                totalNibblesCompared += secChecked * 4096L;
                affectedJava.clear();
                affectedNative.clear();

                BlockPos offThreadLamp = new BlockPos(9, -5, baseZ + 5);
                arena.setVoxel(offThreadLamp.getX(), offThreadLamp.getY(), offThreadLamp.getZ(), Blocks.SEA_LANTERN.defaultBlockState());
                checkAll(engineJava, engineNative, List.of(offThreadLamp));
                runJavaUpdates(engineJava);

                bridge.setAccumulateStatsEnabled(true);
                AtomicInteger offThreadWork = new AtomicInteger(-1);
                AtomicReference<Throwable> offThreadErr = new AtomicReference<>();
                Thread worker = new Thread(() -> {
                    try {
                        offThreadWork.set(runNativeUpdates(engineNative));
                    } catch (Throwable t) {
                        offThreadErr.set(t);
                    }
                }, "anvil-lightredstone-offthread-probe");
                worker.start();
                worker.join();
                LightRedstoneStatsSnapshot offThreadStats = bridge.accumulatedStats();
                bridge.setAccumulateStatsEnabled(false);

                if (offThreadErr.get() != null) {
                    throw new AssertionError("Off-thread runLightUpdates threw exception", offThreadErr.get());
                }
                if (offThreadStats.batchesExecuted() != 0L || offThreadWork.get() <= 0) {
                    throw new AssertionError("Off-thread call did not fall back to Vanilla cleanly: stats=" + offThreadStats);
                }
                secChecked = assertZeroDataLayerDiff("phase5-offthread-fallback", engineJava, engineNative);
                totalSectionsCompared += secChecked;
                totalNibblesCompared += secChecked * 4096L;

                ChunkPos propChunk = new ChunkPos(0, MIN_CZ + 2);
                BlockPos preQueuedExtra = new BlockPos(4, 2, baseZ + 3);
                arena.setVoxel(preQueuedExtra.getX(), preQueuedExtra.getY(), preQueuedExtra.getZ(), Blocks.GLOWSTONE.defaultBlockState());
                engineJava.propagateLightSources(propChunk);
                engineNative.propagateLightSources(propChunk);
                checkAll(engineJava, engineNative, List.of(preQueuedExtra));
                bridge.setAccumulateStatsEnabled(true);
                runJavaUpdates(engineJava);
                runNativeUpdates(engineNative);
                LightRedstoneStatsSnapshot preQueuedStats = bridge.accumulatedStats();
                bridge.setAccumulateStatsEnabled(false);
                if (preQueuedStats.batchesExecuted() != 0L) {
                    throw new AssertionError("Pre-queued increaseQueue must delegate to Vanilla, got " + preQueuedStats);
                }
                secChecked = assertZeroDataLayerDiff("phase5b-prequeued-fallback", engineJava, engineNative);
                totalSectionsCompared += secChecked;
                totalNibblesCompared += secChecked * 4096L;

                long borderChunkKey = ChunkPos.pack(MAX_CX + 1, MIN_CZ + 2);
                LevelChunk borderChunk = arena.chunksByPos.remove(borderChunkKey);
                try {
                    BlockPos borderLamp = new BlockPos((MAX_CX << 4) + 15, 0, baseZ + 6);
                    arena.setVoxel(borderLamp.getX(), borderLamp.getY(), borderLamp.getZ(), Blocks.SEA_LANTERN.defaultBlockState());
                    checkAll(engineJava, engineNative, List.of(borderLamp));
                    bridge.setAccumulateStatsEnabled(true);
                    runJavaUpdates(engineJava);
                    runNativeUpdates(engineNative);
                    LightRedstoneStatsSnapshot unloadedStats = bridge.accumulatedStats();
                    bridge.setAccumulateStatsEnabled(false);
                    if (unloadedStats.batchesExecuted() != 0L) {
                        throw new AssertionError("Unloaded neighbor chunk must delegate to Vanilla, got " + unloadedStats);
                    }
                    secChecked = assertZeroDataLayerDiff("phase5c-unloaded-neighbor-fallback", engineJava, engineNative);
                    totalSectionsCompared += secChecked;
                    totalNibblesCompared += secChecked * 4096L;
                } finally {
                    if (borderChunk != null) {
                        arena.chunksByPos.put(borderChunkKey, borderChunk);
                    }
                }
            } finally {
                ((AnvilBlockLightEngineAccess) (Object) engineJava).anvilCloseLightBridge();
                ((AnvilBlockLightEngineAccess) (Object) engineNative).anvilCloseLightBridge();
            }

            runNegativeFaultControls(arena);

            LOGGER.info(
                "LightRedstoneHarnessSuite PASS: sections_compared={} nibbles_compared={} (0 diff) + 2 negative fault controls verified",
                totalSectionsCompared,
                totalNibblesCompared
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        } finally {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);
        }
    }

    private static void runNegativeFaultControls(IsolatedLightArena arena) {
        arena.clearVolumeToAir();
        int baseZ = (MIN_CZ + 2) << 4;

        BlockLightEngine refJava1 = arena.createInitializedEngine(null);
        BlockLightEngine faultNative1 = arena.createInitializedEngine(null);
        try {
            AnvilBlockLightBridge bridge1 =
                ((AnvilBlockLightEngineAccess) (Object) faultNative1).anvilEnsureLightBridge();
            Objects.requireNonNull(bridge1, "bridge1");

            BlockPos lamp = new BlockPos(0, 0, baseZ);
            arena.setVoxel(lamp.getX(), lamp.getY(), lamp.getZ(), Blocks.GLOWSTONE.defaultBlockState());
            checkAll(refJava1, faultNative1, List.of(lamp));

            runJavaUpdates(refJava1);
            try {
                bridge1.setFaultMode(LightRedstoneLayouts.ANVIL_LIGHT_FAULT_WRONG_ATTENUATION);
                runNativeUpdates(faultNative1);
            } finally {
                bridge1.setFaultMode(LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE);
            }
            if (bridge1.faultMode() != LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE) {
                throw new AssertionError("Fault mode failed to reset after WRONG_ATTENUATION");
            }
            long diffs1 = countDataLayerNibbleDiffs(refJava1, faultNative1);
            if (diffs1 <= 0L) {
                throw new AssertionError("Negative control ANVIL_LIGHT_FAULT_WRONG_ATTENUATION was NOT detected!");
            }
            LOGGER.info("LightRedstone negative control WRONG_ATTENUATION detected {} nibble diffs as predicted", diffs1);
        } finally {
            ((AnvilBlockLightEngineAccess) (Object) refJava1).anvilCloseLightBridge();
            ((AnvilBlockLightEngineAccess) (Object) faultNative1).anvilCloseLightBridge();
        }

        arena.clearVolumeToAir();
        BlockLightEngine refJava2 = arena.createInitializedEngine(null);
        BlockLightEngine faultNative2 = arena.createInitializedEngine(null);
        try {
            AnvilBlockLightBridge bridge2 =
                ((AnvilBlockLightEngineAccess) (Object) faultNative2).anvilEnsureLightBridge();
            Objects.requireNonNull(bridge2, "bridge2");

            BlockPos mainLamp = new BlockPos(-2, -4, baseZ);
            BlockPos secondaryLamp = new BlockPos(6, -4, baseZ);
            arena.setVoxel(mainLamp.getX(), mainLamp.getY(), mainLamp.getZ(), Blocks.GLOWSTONE.defaultBlockState());
            arena.setVoxel(
                secondaryLamp.getX(),
                secondaryLamp.getY(),
                secondaryLamp.getZ(),
                Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, 10)
            );
            checkAll(refJava2, faultNative2, List.of(mainLamp, secondaryLamp));
            runJavaUpdates(refJava2);
            runNativeUpdates(faultNative2);
            assertZeroDataLayerDiff("fault2-pre-setup", refJava2, faultNative2);

            arena.setVoxel(mainLamp.getX(), mainLamp.getY(), mainLamp.getZ(), Blocks.AIR.defaultBlockState());
            checkAll(refJava2, faultNative2, List.of(mainLamp));
            runJavaUpdates(refJava2);
            try {
                bridge2.setFaultMode(LightRedstoneLayouts.ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE);
                runNativeUpdates(faultNative2);
            } finally {
                bridge2.setFaultMode(LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE);
            }
            if (bridge2.faultMode() != LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE) {
                throw new AssertionError("Fault mode failed to reset after SKIP_DECREASE_REQUEUE");
            }
            long diffs2 = countDataLayerNibbleDiffs(refJava2, faultNative2);
            if (diffs2 <= 0L) {
                throw new AssertionError("Negative control ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE was NOT detected!");
            }
            LOGGER.info("LightRedstone negative control SKIP_DECREASE_REQUEUE detected {} nibble diffs as predicted", diffs2);

            arena.clearVolumeToAir();
            BlockLightEngine cleanJ = arena.createInitializedEngine(null);
            BlockLightEngine cleanN = arena.createInitializedEngine(null);
            try {
                BlockPos recPos = new BlockPos(-1, 2, baseZ + 1);
                arena.setVoxel(recPos.getX(), recPos.getY(), recPos.getZ(), Blocks.SEA_LANTERN.defaultBlockState());
                checkAll(cleanJ, cleanN, List.of(recPos));
                runJavaUpdates(cleanJ);
                runNativeUpdates(cleanN);
                assertZeroDataLayerDiff("post-fault-recovery", cleanJ, cleanN);
            } finally {
                ((AnvilBlockLightEngineAccess) (Object) cleanJ).anvilCloseLightBridge();
                ((AnvilBlockLightEngineAccess) (Object) cleanN).anvilCloseLightBridge();
            }
        } finally {
            ((AnvilBlockLightEngineAccess) (Object) refJava2).anvilCloseLightBridge();
            ((AnvilBlockLightEngineAccess) (Object) faultNative2).anvilCloseLightBridge();
        }
    }

    public static void runBenchmarkSuite(ServerLevel level, String loader) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(loader, "loader");

        ModuleRegistry.global().setForceFallbackOverride(false);
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);

        try (IsolatedLightArena arena = new IsolatedLightArena(level)) {
            int baseZ = (MIN_CZ + 1) << 4;
            Random rng = new Random(0x2604_A471_B17EL);

            BlockPos[] latticePositions = new BlockPos[LATTICE_NODE_COUNT];
            BlockState[] activeStates = new BlockState[LATTICE_NODE_COUNT];
            boolean[] isWallNode = new boolean[LATTICE_NODE_COUNT];

            BlockState stone = Blocks.STONE.defaultBlockState();
            for (int px = -24; px <= 20; px += 8) {
                for (int pz = baseZ - 8; pz <= baseZ + 32; pz += 8) {
                    for (int py = -20; py <= 12; py++) {
                        if ((py & 3) != 0) {
                            arena.setVoxel(px, py, pz, stone);
                        }
                    }
                }
            }

            for (int i = 0; i < LATTICE_NODE_COUNT; i++) {
                int gx = -22 + ((i % 8) * 6) + (rng.nextInt(3) - 1);
                int gy = -18 + (((i / 8) % 4) * 9) + (rng.nextInt(3) - 1);
                int gz = (baseZ - 6) + ((i / 32) * 14) + (rng.nextInt(3) - 1);
                latticePositions[i] = new BlockPos(gx, gy, gz);
                if (i % 4 == 3) {
                    isWallNode[i] = true;
                    activeStates[i] = stone;
                } else {
                    isWallNode[i] = false;
                    int strength = 8 + (i % 8);
                    activeStates[i] = (strength == 15)
                        ? Blocks.GLOWSTONE.defaultBlockState()
                        : Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, strength);
                }
            }

            List<SectionPos> checksumSections = new ArrayList<>(64);
            for (int cx = MIN_CX; cx <= MAX_CX; cx++) {
                for (int sy = MIN_SY; sy <= MAX_SY; sy++) {
                    for (int cz = MIN_CZ; cz <= MAX_CZ; cz++) {
                        checksumSections.add(SectionPos.of(cx, sy, cz));
                    }
                }
            }

            BlockLightEngine benchEngineJava = arena.createInitializedEngine(null);
            BlockLightEngine benchEngineNative = arena.createInitializedEngine(null);
            try {
                AnvilBlockLightBridge bridge =
                    ((AnvilBlockLightEngineAccess) (Object) benchEngineNative).anvilEnsureLightBridge();
                if (bridge == null) {
                    throw new AssertionError("AnvilBlockLightBridge unavailable for benchmark");
                }

                double[] javaMs = new double[MEASURED_PAIRS];
                double[] nativeMs = new double[MEASURED_PAIRS];
                int errors = 0;
                boolean allChecksumsMatched = true;

                int totalPairs = WARMUP_PAIRS + MEASURED_PAIRS;
                for (int pair = 0; pair < totalPairs; pair++) {
                    boolean evenFirst = (pair % 2 == 0);
                    PassOutcome outJava;
                    PassOutcome outNative;
                    long[] durJavaNs = {0L};
                    long[] durNativeNs = {0L};

                    if (evenFirst) {
                        outJava = executeLatticeBenchPass(
                            arena,
                            benchEngineJava,
                            true,
                            pair,
                            latticePositions,
                            activeStates,
                            isWallNode,
                            checksumSections,
                            durJavaNs,
                            null
                        );
                        outNative = executeLatticeBenchPass(
                            arena,
                            benchEngineNative,
                            false,
                            pair,
                            latticePositions,
                            activeStates,
                            isWallNode,
                            checksumSections,
                            durNativeNs,
                            null
                        );
                    } else {
                        outNative = executeLatticeBenchPass(
                            arena,
                            benchEngineNative,
                            false,
                            pair,
                            latticePositions,
                            activeStates,
                            isWallNode,
                            checksumSections,
                            durNativeNs,
                            null
                        );
                        outJava = executeLatticeBenchPass(
                            arena,
                            benchEngineJava,
                            true,
                            pair,
                            latticePositions,
                            activeStates,
                            isWallNode,
                            checksumSections,
                            durJavaNs,
                            null
                        );
                    }

                    if (outJava.rollingChecksum() != outNative.rollingChecksum()
                        || outJava.totalWorkSteps() != outNative.totalWorkSteps()
                        || outNative.totalWorkSteps() <= 0L) {
                        errors++;
                        allChecksumsMatched = false;
                        LOGGER.error(
                            "LightRedstone bench pair {} mismatch: java={} native={}",
                            pair,
                            outJava,
                            outNative
                        );
                    }

                    if (pair >= WARMUP_PAIRS) {
                        int idx = pair - WARMUP_PAIRS;
                        javaMs[idx] = durJavaNs[0] / 1_000_000.0;
                        nativeMs[idx] = durNativeNs[0] / 1_000_000.0;
                    }
                }

                long[] statsDummyNs = {0L};
                PassOutcome statsOutcome = executeLatticeBenchPass(
                    arena,
                    benchEngineNative,
                    false,
                    totalPairs - 1,
                    latticePositions,
                    activeStates,
                    isWallNode,
                    checksumSections,
                    statsDummyNs,
                    bridge
                );
                LightRedstoneStatsSnapshot capturedStats = bridge.accumulatedStats();
                bridge.setAccumulateStatsEnabled(false);

                if (capturedStats.batchesExecuted() != WAVES_PER_BENCH_PASS
                    || capturedStats.nodesChecked() <= 0L
                    || capturedStats.decreaseSteps() <= 0L
                    || capturedStats.increaseSteps() <= 0L
                    || capturedStats.nibblesWritten() <= 0L
                    || statsOutcome.totalWorkSteps() <= 0L) {
                    errors++;
                    allChecksumsMatched = false;
                }

                Arrays.sort(javaMs);
                Arrays.sort(nativeMs);
                double medJava = javaMs[MEASURED_PAIRS / 2];
                double medNative = nativeMs[MEASURED_PAIRS / 2];

                LightBenchReport report = new LightBenchReport(
                    loader,
                    LATTICE_NODE_COUNT,
                    WAVES_PER_BENCH_PASS,
                    MEASURED_PAIRS,
                    errors,
                    allChecksumsMatched,
                    medJava,
                    javaMs[0],
                    javaMs[MEASURED_PAIRS - 1],
                    medNative,
                    nativeMs[0],
                    nativeMs[MEASURED_PAIRS - 1],
                    medJava / Math.max(0.001, medNative),
                    capturedStats
                );

                Path outFile = Path.of("anvil-bench-lightredstone-" + loader + ".json");
                try {
                    Files.writeString(outFile, report.toJson(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new AssertionError("Failed writing " + outFile, e);
                }

                LOGGER.info(
                    "LightRedstoneBench loader={} pairs={} errors={} checksumMatch={} "
                        + "FALLBACK_JAVA={}ms [{}..{}] -> ACTIVE_NATIVE={}ms [{}..{}] ({}x) stats={}",
                    loader,
                    report.measuredPairs(),
                    report.errorCount(),
                    report.checksumMatched(),
                    fmt(report.javaMedianMs()),
                    fmt(report.javaMinMs()),
                    fmt(report.javaMaxMs()),
                    fmt(report.nativeMedianMs()),
                    fmt(report.nativeMinMs()),
                    fmt(report.nativeMaxMs()),
                    fmt(report.speedupRatio()),
                    report.workStats()
                );

                if (report.errorCount() != 0 || !report.checksumMatched()) {
                    throw new AssertionError("LightRedstone benchmark verification failed: " + report);
                }
            } finally {
                ((AnvilBlockLightEngineAccess) (Object) benchEngineJava).anvilCloseLightBridge();
                ((AnvilBlockLightEngineAccess) (Object) benchEngineNative).anvilCloseLightBridge();
            }
        } finally {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);
        }
    }

    private static PassOutcome executeLatticeBenchPass(
        IsolatedLightArena arena,
        BlockLightEngine engine,
        boolean fallbackJava,
        int pairIndex,
        BlockPos[] latticePositions,
        BlockState[] activeStates,
        boolean[] isWallNode,
        List<SectionPos> checksumSections,
        long[] outElapsedNs,
        AnvilBlockLightBridge statsBridgeToArm
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, fallbackJava);

        for (int i = 0; i < latticePositions.length; i++) {
            BlockPos pos = latticePositions[i];
            boolean baselineActive = ((i + pairIndex) % 3) == 0;
            BlockState target = baselineActive ? activeStates[i] : air;
            arena.setVoxel(pos.getX(), pos.getY(), pos.getZ(), target);
            engine.checkBlock(pos);
        }
        engine.runLightUpdates();
        if (statsBridgeToArm != null) {
            statsBridgeToArm.setAccumulateStatsEnabled(true);
        }

        long elapsedNs = 0L;
        long rollingHash = 0xcbf29ce484222325L;
        long totalWork = 0L;

        for (int wave = 0; wave < WAVES_PER_BENCH_PASS; wave++) {
            for (int i = 0; i < latticePositions.length; i++) {
                if (((i + wave + pairIndex) & 1) == 0) {
                    BlockPos pos = latticePositions[i];
                    boolean turnOn = isWallNode[i] ? ((wave & 1) == 1) : ((wave & 1) == 0);
                    arena.setVoxel(pos.getX(), pos.getY(), pos.getZ(), turnOn ? activeStates[i] : air);
                    engine.checkBlock(pos);
                }
            }

            long t0 = System.nanoTime();
            int work = engine.runLightUpdates();
            elapsedNs += (System.nanoTime() - t0);

            totalWork += work;
            rollingHash = (rollingHash ^ work) * 0x100000001b3L;
        }

        for (SectionPos sp : checksumSections) {
            DataLayer layer = engine.getDataLayerData(sp);
            rollingHash = (rollingHash ^ sp.asLong()) * 0x100000001b3L;
            if (layer == null || layer.isEmpty()) {
                rollingHash = (rollingHash ^ 0xFFL) * 0x100000001b3L;
            } else {
                for (int ly = 0; ly < 16; ly++) {
                    for (int lz = 0; lz < 16; lz++) {
                        for (int lx = 0; lx < 16; lx += 2) {
                            int n0 = layer.get(lx, ly, lz);
                            int n1 = layer.get(lx + 1, ly, lz);
                            int packed = (n1 << 4) | n0;
                            rollingHash = (rollingHash ^ packed) * 0x100000001b3L;
                        }
                    }
                }
            }
        }

        outElapsedNs[0] = elapsedNs;
        return new PassOutcome(rollingHash, totalWork);
    }

    private static void checkAll(BlockLightEngine engineA, BlockLightEngine engineB, List<BlockPos> positions) {
        for (BlockPos pos : positions) {
            engineA.checkBlock(pos);
            engineB.checkBlock(pos);
        }
    }

    private static int runJavaUpdates(BlockLightEngine engine) {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, true);
        try {
            return engine.runLightUpdates();
        } finally {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);
        }
    }

    private static int runNativeUpdates(BlockLightEngine engine) {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);
        return engine.runLightUpdates();
    }

    private static long assertZeroDataLayerDiff(
        String phaseLabel,
        BlockLightEngine engineJava,
        BlockLightEngine engineNative
    ) {
        long sectionsChecked = 0L;
        for (int cx = MIN_CX - 1; cx <= MAX_CX + 1; cx++) {
            for (int sy = MIN_SY - 1; sy <= MAX_SY + 1; sy++) {
                for (int cz = MIN_CZ - 1; cz <= MAX_CZ + 1; cz++) {
                    SectionPos sp = SectionPos.of(cx, sy, cz);
                    DataLayer dlJ = engineJava.getDataLayerData(sp);
                    DataLayer dlN = engineNative.getDataLayerData(sp);
                    if ((dlJ == null) != (dlN == null)) {
                        throw new AssertionError(
                            phaseLabel + ": DataLayer presence mismatch at " + sp + " java=" + (dlJ != null) + " native=" + (dlN != null)
                        );
                    }
                    if (dlJ != null) {
                        sectionsChecked++;
                        for (int ly = 0; ly < 16; ly++) {
                            for (int lz = 0; lz < 16; lz++) {
                                for (int lx = 0; lx < 16; lx++) {
                                    int vj = dlJ.get(lx, ly, lz);
                                    int vn = dlN.get(lx, ly, lz);
                                    if (vj != vn) {
                                        throw new AssertionError(
                                            phaseLabel + ": nibble mismatch at section=(" + cx + "," + sy + "," + cz
                                                + ") local=(" + lx + "," + ly + "," + lz + ") java=" + vj + " native=" + vn
                                        );
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (sectionsChecked <= 0L) {
            throw new AssertionError(phaseLabel + ": refused 0-section parity check");
        }
        return sectionsChecked;
    }

    private static long countDataLayerNibbleDiffs(BlockLightEngine engineJava, BlockLightEngine engineNative) {
        long diffs = 0L;
        for (int cx = MIN_CX - 1; cx <= MAX_CX + 1; cx++) {
            for (int sy = MIN_SY - 1; sy <= MAX_SY + 1; sy++) {
                for (int cz = MIN_CZ - 1; cz <= MAX_CZ + 1; cz++) {
                    SectionPos sp = SectionPos.of(cx, sy, cz);
                    DataLayer dlJ = engineJava.getDataLayerData(sp);
                    DataLayer dlN = engineNative.getDataLayerData(sp);
                    if (dlJ != null && dlN != null) {
                        for (int ly = 0; ly < 16; ly++) {
                            for (int lz = 0; lz < 16; lz++) {
                                for (int lx = 0; lx < 16; lx++) {
                                    if (dlJ.get(lx, ly, lz) != dlN.get(lx, ly, lz)) {
                                        diffs++;
                                    }
                                }
                            }
                        }
                    } else if (dlJ != dlN) {
                        diffs += 4096L;
                    }
                }
            }
        }
        return diffs;
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }
}
