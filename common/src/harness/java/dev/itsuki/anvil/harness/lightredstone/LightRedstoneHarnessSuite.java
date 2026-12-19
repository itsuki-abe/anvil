package dev.itsuki.anvil.harness.lightredstone;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.harness.ParityOracle;
import dev.itsuki.anvil.lightredstone.AnvilBlockLightBridge;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import java.lang.foreign.MemorySegment;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import it.unimi.dsi.fastutil.longs.LongSet;
import dev.itsuki.anvil.lightredstone.AnvilBlockLightEngineAccess;
import dev.itsuki.anvil.lightredstone.AnvilRedstoneWireSolver;
import dev.itsuki.anvil.lightredstone.AnvilSkyLightBridge;
import dev.itsuki.anvil.lightredstone.LightRedstoneLayouts;
import dev.itsuki.anvil.lightredstone.LightRedstoneStatsSnapshot;
import dev.itsuki.anvil.lightredstone.RedstoneStatsSnapshot;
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
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.LightBlock;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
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
                    LevelChunk lc = new LevelChunk(level, new ChunkPos(cx, cz));
                    lc.initializeLightSources();
                    chunksByPos.put(ck, lc);
                }
            }
        }

        void clearVolumeToAir() {
            BlockState air = Blocks.AIR.defaultBlockState();
            for (int cx = MIN_CX - 1; cx <= MAX_CX + 1; cx++) {
                for (int cz = MIN_CZ - 1; cz <= MAX_CZ + 1; cz++) {
                    LevelChunk chunk = chunksByPos.get(ChunkPos.pack(cx, cz));
                    if (chunk == null) {
                        continue;
                    }
                    for (int sy = MIN_SY - 1; sy <= MAX_SY + 1; sy++) {
                        int secIdx = chunk.getSectionIndexFromSectionY(sy);
                        if (secIdx < 0 || secIdx >= chunk.getSections().length) {
                            continue;
                        }
                        LevelChunkSection section = chunk.getSection(secIdx);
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
                    chunk.getSkyLightSources().fillFrom(chunk);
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

        void setSkyVoxel(int x, int y, int z, BlockState state) {
            int cx = SectionPos.blockToSectionCoord(x);
            int sy = SectionPos.blockToSectionCoord(y);
            int cz = SectionPos.blockToSectionCoord(z);
            LevelChunk chunk = chunksByPos.get(ChunkPos.pack(cx, cz));
            if (chunk == null) {
                throw new IllegalArgumentException("Out-of-arena coordinates: " + x + "," + y + "," + z);
            }
            int lx = x & 15;
            int lz = z & 15;
            LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(sy));
            section.setBlockState(lx, y & 15, lz, state, false);
            chunk.getSkyLightSources().update(chunk, lx, y, lz);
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

        SkyLightEngine createInitializedSkyEngine(LongOpenHashSet affectedTracker) {
            for (LevelChunk chunk : chunksByPos.values()) {
                chunk.getSkyLightSources().fillFrom(chunk);
            }
            LightChunkGetter getter = new LightChunkGetter() {
                @Override
                public LightChunk getChunkForLighting(int cx, int cz) {
                    return chunksByPos.get(ChunkPos.pack(cx, cz));
                }

                @Override
                public void onLightUpdate(LightLayer layer, SectionPos pos) {
                    if (affectedTracker != null && layer == LightLayer.SKY) {
                        affectedTracker.add(pos.asLong());
                    }
                }

                @Override
                public BlockGetter getLevel() {
                    return level;
                }
            };

            SkyLightEngine engine = new SkyLightEngine(getter);
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, true);
            try {
                for (int cx = MIN_CX; cx <= MAX_CX; cx++) {
                    for (int cz = MIN_CZ; cz <= MAX_CZ; cz++) {
                        for (int sy = MIN_SY - 1; sy <= MAX_SY; sy++) {
                            engine.updateSectionStatus(SectionPos.of(cx, sy, cz), false);
                        }
                        ChunkPos cp = new ChunkPos(cx, cz);
                        engine.setLightEnabled(cp, true);
                    }
                }
                engine.runLightUpdates();
                for (int cx = MIN_CX; cx <= MAX_CX; cx++) {
                    for (int cz = MIN_CZ; cz <= MAX_CZ; cz++) {
                        engine.propagateLightSources(new ChunkPos(cx, cz));
                    }
                }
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
                        case 15 -> Blocks.GLOWSTONE.defaultBlockState();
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
                if (offThreadStats.batchesExecuted() != 1L || offThreadWork.get() <= 0) {
                    throw new AssertionError("Background worker thread call did not execute natively: stats=" + offThreadStats);
                }
                secChecked = assertZeroDataLayerDiff("phase5-worker-thread-native", engineJava, engineNative);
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
            long skySec = runSkyLightParityAndFaultSuite(arena);
            totalSectionsCompared += skySec;
            totalNibblesCompared += skySec * 4096L;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        } finally {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);
        }

        runServerLevelThreadedLightAndCloseRegression(level);
        runRedstoneWireParityAndFaultSuite(level);

        LOGGER.info(
            "LightRedstoneHarnessSuite PASS: sections_compared={} nibbles_compared={} (0 diff) + BlockLight/SkyLight/RedstoneWire parity & fault controls verified",
            totalSectionsCompared,
            totalNibblesCompared
        );
    }

    private static long runSkyLightParityAndFaultSuite(IsolatedLightArena arena) {
        arena.clearVolumeToAir();
        int baseZ = (MIN_CZ + 2) << 4;
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState tinted = Blocks.TINTED_GLASS.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();

        for (int x = -12; x <= 12; x++) {
            for (int z = baseZ - 12; z <= baseZ + 12; z++) {
                arena.setSkyVoxel(x, 20, z, stone);
                arena.setSkyVoxel(x, -28, z, stone);
            }
        }

        LongOpenHashSet skyAffectedJava = new LongOpenHashSet();
        LongOpenHashSet skyAffectedNative = new LongOpenHashSet();
        SkyLightEngine skyJava = arena.createInitializedSkyEngine(skyAffectedJava);
        SkyLightEngine skyNative = arena.createInitializedSkyEngine(skyAffectedNative);
        long totalSections = 0L;

        try {
            AnvilSkyLightBridge skyBridge =
                ((AnvilBlockLightEngineAccess) (Object) skyNative).anvilEnsureSkyLightBridge();
            if (skyBridge == null) {
                throw new AssertionError("AnvilSkyLightBridge unavailable on SkyLightEngine");
            }

            totalSections += assertZeroDataLayerDiff("sky-phase0-init", skyJava, skyNative);

            List<BlockPos> skylightOpenings = List.of(
                new BlockPos(0, 20, baseZ),
                new BlockPos(1, 20, baseZ),
                new BlockPos(-4, 20, baseZ + 3),
                new BlockPos(6, 20, baseZ - 5)
            );
            for (BlockPos p : skylightOpenings) {
                arena.setSkyVoxel(p.getX(), p.getY(), p.getZ(), air);
            }
            checkAll(skyJava, skyNative, skylightOpenings);
            skyBridge.setAccumulateStatsEnabled(true);
            int wj1 = runJavaUpdates(skyJava);
            int wn1 = runNativeUpdates(skyNative);
            LightRedstoneStatsSnapshot st1 = skyBridge.accumulatedStats();
            skyBridge.setAccumulateStatsEnabled(false);

            if (st1.batchesExecuted() != 1L || st1.increaseSteps() <= 0L) {
                throw new AssertionError("SkyLight phase 1 roof opening did not run natively: " + st1);
            }
            if (wj1 != wn1 || !skyAffectedJava.equals(skyAffectedNative)) {
                throw new AssertionError("SkyLight phase 1 work/affected mismatch: java=" + wj1 + " native=" + wn1);
            }
            totalSections += assertZeroDataLayerDiff("sky-phase1-roof-open-multi-section", skyJava, skyNative);
            skyAffectedJava.clear();
            skyAffectedNative.clear();

            List<BlockPos> caveObstacles = new ArrayList<>();
            for (int x = -3; x <= 3; x++) {
                BlockPos p = new BlockPos(x, 2, baseZ);
                arena.setSkyVoxel(p.getX(), p.getY(), p.getZ(), (x == 0) ? tinted : stone);
                caveObstacles.add(p);
            }
            BlockPos closeMain = new BlockPos(1, 20, baseZ);
            arena.setSkyVoxel(closeMain.getX(), closeMain.getY(), closeMain.getZ(), stone);
            caveObstacles.add(closeMain);

            checkAll(skyJava, skyNative, caveObstacles);
            skyBridge.setAccumulateStatsEnabled(true);
            int wj2 = runJavaUpdates(skyJava);
            int wn2 = runNativeUpdates(skyNative);
            LightRedstoneStatsSnapshot st2 = skyBridge.accumulatedStats();
            skyBridge.setAccumulateStatsEnabled(false);

            if (st2.batchesExecuted() != 1L || st2.decreaseSteps() <= 0L) {
                throw new AssertionError("SkyLight phase 2 roof close + dampener did not run natively: " + st2);
            }
            if (wj2 != wn2 || !skyAffectedJava.equals(skyAffectedNative)) {
                throw new AssertionError("SkyLight phase 2 work/affected mismatch: java=" + wj2 + " native=" + wn2);
            }
            totalSections += assertZeroDataLayerDiff("sky-phase2-roof-close-and-tinted-glass", skyJava, skyNative);
            skyAffectedJava.clear();
            skyAffectedNative.clear();

            BlockPos partialSlab = new BlockPos(-4, 10, baseZ + 3);
            arena.setSkyVoxel(partialSlab.getX(), partialSlab.getY(), partialSlab.getZ(), Blocks.OAK_SLAB.defaultBlockState());
            checkAll(skyJava, skyNative, List.of(partialSlab));
            skyBridge.setAccumulateStatsEnabled(true);
            runJavaUpdates(skyJava);
            runNativeUpdates(skyNative);
            LightRedstoneStatsSnapshot stPartial = skyBridge.accumulatedStats();
            skyBridge.setAccumulateStatsEnabled(false);
            if (stPartial.batchesExecuted() != 0L) {
                throw new AssertionError("SkyLight partial occluder must fall back to Vanilla: " + stPartial);
            }
            totalSections += assertZeroDataLayerDiff("sky-phase3-partial-fallback", skyJava, skyNative);

            arena.setSkyVoxel(partialSlab.getX(), partialSlab.getY(), partialSlab.getZ(), air);
            checkAll(skyJava, skyNative, List.of(partialSlab));
            runJavaUpdates(skyJava);
            runNativeUpdates(skyNative);

            for (int dcx = -1; dcx <= 1; dcx++) {
                for (int dcz = (MIN_CZ + 2) - 1; dcz <= (MIN_CZ + 2) + 1; dcz++) {
                    for (int dsy = MIN_SY - 1; dsy <= MIN_SY + 1; dsy++) {
                        SectionPos spDrop = SectionPos.of(dcx, dsy, dcz);
                        skyJava.updateSectionStatus(spDrop, true);
                        skyNative.updateSectionStatus(spDrop, true);
                    }
                }
            }
            SectionPos reEnableTarget = SectionPos.of(0, MIN_SY + 1, MIN_CZ + 2);
            skyJava.updateSectionStatus(reEnableTarget, false);
            skyNative.updateSectionStatus(reEnableTarget, false);
            skyJava.updateSectionStatus(SectionPos.of(0, MIN_SY, MIN_CZ + 2), true);
            skyNative.updateSectionStatus(SectionPos.of(0, MIN_SY, MIN_CZ + 2), true);
            runJavaUpdates(skyJava);
            runNativeUpdates(skyNative);

            BlockPos aboveUnstored = new BlockPos(6, (MIN_SY + 1) << 4, baseZ + 2);
            arena.setSkyVoxel(aboveUnstored.getX(), aboveUnstored.getY(), aboveUnstored.getZ(), stone);
            checkAll(skyJava, skyNative, List.of(aboveUnstored));
            skyBridge.setAccumulateStatsEnabled(true);
            runJavaUpdates(skyJava);
            runNativeUpdates(skyNative);
            LightRedstoneStatsSnapshot stEmptyBelow = skyBridge.accumulatedStats();
            skyBridge.setAccumulateStatsEnabled(false);
            if (stEmptyBelow.batchesExecuted() != 0L) {
                throw new AssertionError("SkyLight empty-section-below boundary must fall back to Vanilla: " + stEmptyBelow);
            }
            totalSections += assertZeroDataLayerDiff("sky-phase4-empty-below-fallback", skyJava, skyNative);
        } finally {
            ((AnvilBlockLightEngineAccess) (Object) skyJava).anvilCloseLightBridge();
            ((AnvilBlockLightEngineAccess) (Object) skyNative).anvilCloseLightBridge();
        }

        arena.clearVolumeToAir();
        for (int x = -6; x <= 6; x++) {
            for (int z = baseZ - 6; z <= baseZ + 6; z++) {
                if (x != 0 || z != baseZ) {
                    arena.setSkyVoxel(x, 12, z, stone);
                }
            }
        }
        arena.setSkyVoxel(0, 12, baseZ, stone);
        SkyLightEngine skyRef = arena.createInitializedSkyEngine(null);
        SkyLightEngine skyFault = arena.createInitializedSkyEngine(null);
        try {
            AnvilSkyLightBridge faultBridge =
                ((AnvilBlockLightEngineAccess) (Object) skyFault).anvilEnsureSkyLightBridge();
            Objects.requireNonNull(faultBridge, "faultBridge");
            BlockPos shaft = new BlockPos(0, 12, baseZ);
            arena.setSkyVoxel(0, 12, baseZ, air);
            checkAll(skyRef, skyFault, List.of(shaft));
            runJavaUpdates(skyRef);
            try {
                faultBridge.setFaultMode(LightRedstoneLayouts.ANVIL_LIGHT_FAULT_WRONG_ATTENUATION);
                runNativeUpdates(skyFault);
            } finally {
                faultBridge.setFaultMode(LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE);
            }
            long diffs = countDataLayerNibbleDiffs(skyRef, skyFault);
            if (diffs <= 0L) {
                throw new AssertionError("SkyLight negative control WRONG_ATTENUATION was NOT detected!");
            }
            LOGGER.info("SkyLight negative control WRONG_ATTENUATION detected {} nibble diffs as predicted", diffs);
        } finally {
            ((AnvilBlockLightEngineAccess) (Object) skyRef).anvilCloseLightBridge();
            ((AnvilBlockLightEngineAccess) (Object) skyFault).anvilCloseLightBridge();
        }

        return totalSections;
    }

    private static final class DisposableCloseProbeChunkSource extends ChunkSource {
        private final Level level;
        private final LevelLightEngine lightEngine;

        DisposableCloseProbeChunkSource(Level level, LevelLightEngine lightEngine) {
            this.level = level;
            this.lightEngine = lightEngine;
        }

        @Override
        public ChunkAccess getChunk(int x, int z, ChunkStatus targetStatus, boolean loadOrGenerate) {
            return null;
        }

        @Override
        public void tick(BooleanSupplier haveTime, boolean tickChunks) {}

        @Override
        public String gatherStats() {
            return "DisposableCloseProbeChunkSource";
        }

        @Override
        public int getLoadedChunksCount() {
            return 0;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return this.lightEngine;
        }

        @Override
        public BlockGetter getLevel() {
            return this.level;
        }
    }

    private static abstract class DisposableCloseProbeLevel extends Level {
        ChunkSource probeChunkSource;
        LevelLightEngine probeLightEngine;

        private DisposableCloseProbeLevel() {
            super(null, null, null, null, false, 0);
        }

        @Override
        public ChunkSource getChunkSource() {
            return this.probeChunkSource;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return this.probeLightEngine;
        }

        @Override
        protected LevelEntityGetter<Entity> getEntities() {
            return null;
        }
    }

    private static volatile Class<?> cachedConcreteCloseProbeClass;

    private static DisposableCloseProbeLevel allocateCloseProbeLevel(LevelLightEngine lightEngine) {
        try {
            Class<?> concrete = cachedConcreteCloseProbeClass;
            if (concrete == null) {
                String superInternal = DisposableCloseProbeLevel.class.getName().replace('.', '/');
                String subName = DisposableCloseProbeLevel.class.getName() + "Concrete";
                java.lang.constant.ClassDesc selfDesc = java.lang.constant.ClassDesc.of(subName);
                java.lang.constant.ClassDesc superDesc = java.lang.constant.ClassDesc.ofInternalName(superInternal);
                byte[] bytes = java.lang.classfile.ClassFile.of().build(selfDesc, cb -> {
                    cb.withFlags(java.lang.classfile.ClassFile.ACC_FINAL);
                    cb.withSuperclass(superDesc);
                });
                concrete = java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
                cachedConcreteCloseProbeClass = concrete;
            }
            Class<?> rfClass = Class.forName("sun.reflect.ReflectionFactory");
            Object rf = rfClass.getMethod("getReflectionFactory").invoke(null);
            java.lang.reflect.Method newCtor = rfClass.getMethod(
                "newConstructorForSerialization",
                Class.class,
                java.lang.reflect.Constructor.class
            );
            java.lang.reflect.Constructor<?> objCtor = Object.class.getDeclaredConstructor();
            java.lang.reflect.Constructor<?> serCtor =
                (java.lang.reflect.Constructor<?>) newCtor.invoke(rf, concrete, objCtor);
            serCtor.setAccessible(true);
            DisposableCloseProbeLevel inst = (DisposableCloseProbeLevel) serCtor.newInstance();
            inst.probeLightEngine = lightEngine;
            inst.probeChunkSource = new DisposableCloseProbeChunkSource(inst, lightEngine);
            return inst;
        } catch (Exception e) {
            throw new AssertionError("Failed allocating DisposableCloseProbeLevel", e);
        }
    }

    private static void flushServerThreadedLight(
        ServerLevel level,
        ThreadedLevelLightEngine threadedEngine,
        int cx,
        int cz
    ) {
        threadedEngine.tryScheduleUpdate();
        CompletableFuture<?> pending = threadedEngine.waitForPendingTasks(cx, cz);
        threadedEngine.tryScheduleUpdate();
        long deadlineNs = System.nanoTime() + 10_000_000_000L;
        while (!pending.isDone()) {
            if (System.nanoTime() > deadlineNs) {
                throw new AssertionError("Timed out flushing ThreadedLevelLightEngine tasks for chunk " + cx + "," + cz);
            }
            level.getChunkSource().pollTask();
            threadedEngine.tryScheduleUpdate();
            Thread.onSpinWait();
        }
        pending.join();
    }

    private static void runServerLevelThreadedLightAndCloseRegression(ServerLevel level) {
        List<String> errs = new ArrayList<>();
        BlockPos anchor = resolveLoadedAnchor(level, 4);
        LongSet forced = ParityOracle.acquireForcedChunks(level, anchor, 2);
        int ox = anchor.getX() + 48;
        int oy = anchor.getY();
        int oz = anchor.getZ() + 48;
        int cx = SectionPos.blockToSectionCoord(ox + 4);
        int cz = SectionPos.blockToSectionCoord(oz + 4);

        try {
            if (!(level.getChunkSource().getLightEngine() instanceof ThreadedLevelLightEngine threadedEngine)) {
                throw new AssertionError("Expected ThreadedLevelLightEngine on ServerLevel");
            }
            LayerLightEventListener blockListener = threadedEngine.getLayerListener(LightLayer.BLOCK);
            LayerLightEventListener skyListener = threadedEngine.getLayerListener(LightLayer.SKY);
            if (!(blockListener instanceof AnvilBlockLightEngineAccess blockAccess)) {
                throw new AssertionError("ServerLevel BlockLightEngine missing AnvilBlockLightEngineAccess");
            }
            if (!(skyListener instanceof AnvilBlockLightEngineAccess skyAccess)) {
                throw new AssertionError("ServerLevel SkyLightEngine missing AnvilBlockLightEngineAccess");
            }

            clearWorldRegion(level, ox - 2, oy, oz - 2, ox + 10, oy + 8, oz + 10);
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState air = Blocks.AIR.defaultBlockState();
            for (int dx = 0; dx <= 8; dx++) {
                for (int dz = 0; dz <= 8; dz++) {
                    for (int dy = 0; dy <= 6; dy++) {
                        boolean shell = (dx == 0 || dx == 8 || dz == 0 || dz == 8 || dy == 0 || dy == 6);
                        level.setBlock(new BlockPos(ox + dx, oy + dy, oz + dz), shell ? stone : air, 3);
                    }
                }
            }
            flushServerThreadedLight(level, threadedEngine, cx, cz);

            AnvilBlockLightBridge blockBridge = blockAccess.anvilEnsureLightBridge();
            AnvilSkyLightBridge skyBridge = skyAccess.anvilEnsureSkyLightBridge();
            if (blockBridge != null) {
                blockBridge.setAccumulateStatsEnabled(true);
            }
            if (skyBridge != null) {
                skyBridge.setAccumulateStatsEnabled(true);
            }

            BlockPos lampPos = new BlockPos(ox + 2, oy + 2, oz + 2);
            BlockPos roofHole = new BlockPos(ox + 6, oy + 6, oz + 6);
            level.setBlock(lampPos, Blocks.GLOWSTONE.defaultBlockState(), 3);
            level.setBlock(roofHole, air, 3);
            flushServerThreadedLight(level, threadedEngine, cx, cz);

            long blockBatches = (blockBridge != null) ? blockBridge.accumulatedStats().batchesExecuted() : 0L;
            long skyBatches = (skyBridge != null) ? skyBridge.accumulatedStats().batchesExecuted() : 0L;
            if (blockBridge != null) {
                blockBridge.setAccumulateStatsEnabled(false);
            }
            if (skyBridge != null) {
                skyBridge.setAccumulateStatsEnabled(false);
            }

            clearWorldRegion(level, ox - 2, oy, oz - 2, ox + 10, oy + 8, oz + 10);
            flushServerThreadedLight(level, threadedEngine, cx, cz);

            if (blockBatches <= 0L || skyBatches <= 0L) {
                errs.add(
                    "ServerLevel ThreadedLevelLightEngine native batches did not run (blockBatches="
                        + blockBatches
                        + ", skyBatches="
                        + skyBatches
                        + ")"
                );
            }
        } finally {
            ParityOracle.releaseForcedChunks(level, forced);
        }

        AnvilBootstrap.initializeRuntime();
        AnvilNative coreNative = AnvilNative.bind(AnvilBootstrap.symbolLookup());
        MemorySegment engineSeg = MemorySegment.ofAddress(AnvilBootstrap.engineHandle());
        try (IsolatedLightArena closeArena = new IsolatedLightArena(level)) {
            LightChunkGetter getter = new LightChunkGetter() {
                @Override
                public LightChunk getChunkForLighting(int qx, int qz) {
                    return closeArena.chunksByPos.get(ChunkPos.pack(qx, qz));
                }

                @Override
                public BlockGetter getLevel() {
                    return level;
                }
            };
            long baselineBytes = coreNative.allocatedBytes(engineSeg);
            LevelLightEngine probeLightEngine = new LevelLightEngine(getter, true, true);
            AnvilBlockLightBridge probeBlockBridge =
                ((AnvilBlockLightEngineAccess) probeLightEngine.getLayerListener(LightLayer.BLOCK))
                    .anvilEnsureLightBridge();
            AnvilSkyLightBridge probeSkyBridge =
                ((AnvilBlockLightEngineAccess) probeLightEngine.getLayerListener(LightLayer.SKY))
                    .anvilEnsureSkyLightBridge();
            if (probeBlockBridge == null || probeSkyBridge == null) {
                throw new AssertionError("Probe light bridges failed to initialize");
            }
            long activeBytes = coreNative.allocatedBytes(engineSeg);
            if (activeBytes <= baselineBytes) {
                throw new AssertionError("Expected native memory increase for block+sky bridges");
            }
            DisposableCloseProbeLevel probeLevel = allocateCloseProbeLevel(probeLightEngine);
            try {
                probeLevel.close();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            long afterCloseBytes = coreNative.allocatedBytes(engineSeg);
            boolean blockClosed = probeBlockBridge.isClosed();
            boolean skyClosed = probeSkyBridge.isClosed();
            if (!blockClosed) {
                probeBlockBridge.close();
            }
            if (!skyClosed) {
                probeSkyBridge.close();
            }
            if (!blockClosed || !skyClosed || afterCloseBytes != baselineBytes) {
                errs.add(
                    "Level.close() leaked light bridge memory (blockClosed="
                        + blockClosed
                        + ", skyClosed="
                        + skyClosed
                        + ", baselineBytes="
                        + baselineBytes
                        + ", afterCloseBytes="
                        + afterCloseBytes
                        + ")"
                );
            }
        }

        if (!errs.isEmpty()) {
            throw new AssertionError(String.join("; ", errs));
        }
    }

    private static BlockPos resolveLoadedAnchor(ServerLevel level, int y) {
        LongSet preForced = level.getForceLoadedChunks();
        if (!preForced.isEmpty()) {
            long packed = preForced.iterator().nextLong();
            return new BlockPos((ChunkPos.getX(packed) << 4) + 4, y, (ChunkPos.getZ(packed) << 4) + 4);
        }
        return new BlockPos(4, y, 4);
    }

    private static void runRedstoneWireParityAndFaultSuite(ServerLevel level) {
        BlockPos anchor = resolveLoadedAnchor(level, 140);
        LongSet forced = ParityOracle.acquireForcedChunks(level, anchor, 4);
        int baseY = anchor.getY();
        int javaBaseX = anchor.getX() - 32;
        int nativeBaseX = anchor.getX();
        int faultBaseX = anchor.getX() + 32;
        int baseZ = anchor.getZ();

        try {
            clearWorldRegion(level, javaBaseX - 4, baseY - 2, baseZ - 4, javaBaseX + 26, baseY + 6, baseZ + 24);
            clearWorldRegion(level, nativeBaseX - 4, baseY - 2, baseZ - 4, nativeBaseX + 26, baseY + 6, baseZ + 24);

            AnvilRedstoneWireSolver.setFaultMode(LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_NONE);
            AnvilRedstoneWireSolver.setAccumulateStatsEnabled(true);

            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, true);
            try {
                exerciseRedstoneCircuitScenario(level, javaBaseX, baseY, baseZ);
            } finally {
                ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);
            }

            exerciseRedstoneCircuitScenario(level, nativeBaseX, baseY, baseZ);
            RedstoneStatsSnapshot rsStats = AnvilRedstoneWireSolver.accumulatedStats();
            AnvilRedstoneWireSolver.setAccumulateStatsEnabled(false);

            if (rsStats.networksSolved() <= 0L || rsStats.wiresEvaluated() <= 0L || rsStats.wiresChanged() <= 0L) {
                throw new AssertionError("Native RedstoneWire solver did not execute on ServerLevel: " + rsStats);
            }

            assertIdenticalRegionStates(
                level,
                javaBaseX,
                nativeBaseX,
                baseY - 1,
                baseY + 5,
                baseZ - 2,
                baseZ + 22,
                24
            );

            clearWorldRegion(level, faultBaseX - 2, baseY - 2, baseZ - 2, faultBaseX + 18, baseY + 4, baseZ + 6);
            for (int dx = 0; dx <= 10; dx++) {
                level.setBlock(new BlockPos(faultBaseX + dx, baseY, baseZ), Blocks.STONE.defaultBlockState(), 2);
                if (dx >= 1) {
                    level.setBlock(new BlockPos(faultBaseX + dx, baseY + 1, baseZ), Blocks.REDSTONE_WIRE.defaultBlockState(), 2);
                }
            }
            try {
                AnvilRedstoneWireSolver.setFaultMode(LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_DECAY_BY_TWO);
                level.setBlock(new BlockPos(faultBaseX, baseY + 1, baseZ), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
            } finally {
                AnvilRedstoneWireSolver.setFaultMode(LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_NONE);
            }
            int faultWire2 = level.getBlockState(new BlockPos(faultBaseX + 2, baseY + 1, baseZ))
                .getValue(RedstoneWireBlock.POWER);
            if (faultWire2 != 13) {
                throw new AssertionError("Redstone negative control DECAY_BY_TWO failed: expected 13, got " + faultWire2);
            }

            clearWorldRegion(level, javaBaseX - 4, baseY - 2, baseZ - 4, javaBaseX + 26, baseY + 6, baseZ + 24);
            clearWorldRegion(level, nativeBaseX - 4, baseY - 2, baseZ - 4, nativeBaseX + 26, baseY + 6, baseZ + 24);
            clearWorldRegion(level, faultBaseX - 2, baseY - 2, baseZ - 2, faultBaseX + 18, baseY + 4, baseZ + 6);

            LOGGER.info("RedstoneWire ServerLevel parity + DECAY_BY_TWO fault control PASS: stats={}", rsStats);
        } finally {
            ParityOracle.releaseForcedChunks(level, forced);
        }
    }

    private static void exerciseRedstoneCircuitScenario(ServerLevel level, int ox, int oy, int oz) {
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState wire = Blocks.REDSTONE_WIRE.defaultBlockState();
        BlockState glowstone = Blocks.GLOWSTONE.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();

        for (int dx = 0; dx <= 20; dx++) {
            for (int dz = 0; dz <= 18; dz++) {
                level.setBlock(new BlockPos(ox + dx, oy, oz + dz), stone, 2);
            }
        }

        for (int dx = 1; dx <= 17; dx++) {
            level.setBlock(new BlockPos(ox + dx, oy + 1, oz + 1), wire, 3);
        }
        level.setBlock(new BlockPos(ox + 10, oy + 1, oz + 2), wire, 3);
        level.setBlock(new BlockPos(ox + 10, oy + 1, oz + 3), Blocks.REDSTONE_LAMP.defaultBlockState(), 3);
        level.setBlock(new BlockPos(ox + 6, oy + 1, oz + 2), wire, 3);
        level.setBlock(new BlockPos(ox + 6, oy + 1, oz + 3), Blocks.IRON_TRAPDOOR.defaultBlockState(), 3);
        level.setBlock(new BlockPos(ox + 4, oy + 1, oz + 2), wire, 3);
        level.setBlock(new BlockPos(ox + 4, oy + 1, oz + 3), Blocks.HOPPER.defaultBlockState(), 3);
        BlockPos repeaterPos = new BlockPos(ox + 14, oy + 1, oz + 1);
        level.setBlock(
            repeaterPos,
            Blocks.REPEATER.defaultBlockState().setValue(DiodeBlock.FACING, Direction.WEST),
            3
        );
        level.setBlock(new BlockPos(ox, oy + 1, oz + 1), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);

        if (!level.getBlockState(new BlockPos(ox + 10, oy + 1, oz + 3)).getValue(RedstoneLampBlock.LIT)) {
            throw new AssertionError("Redstone lamp failed to light at ox=" + ox);
        }
        if (!level.getBlockState(new BlockPos(ox + 6, oy + 1, oz + 3)).getValue(TrapDoorBlock.OPEN)) {
            throw new AssertionError("Iron trapdoor failed to open at ox=" + ox);
        }
        if (level.getBlockState(new BlockPos(ox + 4, oy + 1, oz + 3)).getValue(HopperBlock.ENABLED)) {
            throw new AssertionError("Hopper failed to lock at ox=" + ox);
        }
        if (!level.getBlockTicks().hasScheduledTick(repeaterPos, Blocks.REPEATER)) {
            throw new AssertionError("Repeater failed to schedule tick at ox=" + ox);
        }

        for (int dx = 2; dx <= 8; dx++) {
            for (int dz = 5; dz <= 10; dz++) {
                if (dx == 2 || dx == 8 || dz == 5 || dz == 10 || dx == 5) {
                    level.setBlock(new BlockPos(ox + dx, oy + 1, oz + dz), wire, 3);
                }
            }
        }
        BlockState floorLeverOn = Blocks.LEVER.defaultBlockState()
            .setValue(LeverBlock.FACE, AttachFace.FLOOR)
            .setValue(LeverBlock.FACING, Direction.NORTH)
            .setValue(LeverBlock.POWERED, true);
        level.setBlock(new BlockPos(ox + 1, oy + 1, oz + 5), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
        level.setBlock(new BlockPos(ox + 9, oy + 1, oz + 10), floorLeverOn, 3);
        level.updateNeighborsAt(new BlockPos(ox + 9, oy + 1, oz + 10), Blocks.LEVER);
        level.setBlock(new BlockPos(ox + 1, oy + 1, oz + 5), air, 3);

        level.setBlock(new BlockPos(ox + 3, oy + 1, oz + 14), stone, 3);
        level.setBlock(new BlockPos(ox + 4, oy + 1, oz + 14), stone, 3);
        level.setBlock(new BlockPos(ox + 4, oy + 2, oz + 14), stone, 3);
        level.setBlock(new BlockPos(ox + 2, oy + 1, oz + 14), wire, 3);
        level.setBlock(new BlockPos(ox + 3, oy + 2, oz + 14), wire, 3);
        level.setBlock(new BlockPos(ox + 4, oy + 3, oz + 14), wire, 3);
        level.setBlock(new BlockPos(ox + 1, oy + 1, oz + 14), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);

        level.setBlock(new BlockPos(ox + 12, oy + 1, oz + 14), wire, 3);
        level.setBlock(new BlockPos(ox + 13, oy + 1, oz + 14), glowstone, 3);
        level.setBlock(new BlockPos(ox + 13, oy + 2, oz + 14), wire, 3);
        level.setBlock(new BlockPos(ox + 14, oy + 1, oz + 14), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
        level.setBlock(new BlockPos(ox + 14, oy + 1, oz + 14), air, 3);
        level.setBlock(new BlockPos(ox + 14, oy + 2, oz + 14), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);

        BlockPos trapLeverPos = new BlockPos(ox + 1, oy + 1, oz + 17);
        BlockPos trapW0 = new BlockPos(ox + 2, oy + 1, oz + 17);
        BlockPos trapSupport = new BlockPos(ox + 3, oy, oz + 17);
        BlockPos trapW1 = new BlockPos(ox + 3, oy + 1, oz + 17);
        BlockPos trapW2 = new BlockPos(ox + 4, oy + 1, oz + 17);
        BlockPos trapW3 = new BlockPos(ox + 5, oy + 1, oz + 17);
        BlockState closedTopTrapdoor = Blocks.OAK_TRAPDOOR.defaultBlockState()
            .setValue(TrapDoorBlock.FACING, Direction.NORTH)
            .setValue(TrapDoorBlock.HALF, Half.TOP)
            .setValue(TrapDoorBlock.OPEN, false)
            .setValue(TrapDoorBlock.POWERED, false);
        BlockState trapLeverOn = Blocks.LEVER.defaultBlockState()
            .setValue(LeverBlock.FACE, AttachFace.FLOOR)
            .setValue(LeverBlock.FACING, Direction.EAST)
            .setValue(LeverBlock.POWERED, true);
        BlockState ewWire = wire
            .setValue(RedstoneWireBlock.EAST, RedstoneSide.SIDE)
            .setValue(RedstoneWireBlock.WEST, RedstoneSide.SIDE);
        level.setBlock(trapSupport, closedTopTrapdoor, 3);
        level.setBlock(trapW1, ewWire, 3);
        level.setBlock(trapW2, ewWire, 3);
        level.setBlock(trapW3, ewWire, 3);
        level.setBlock(trapLeverPos, trapLeverOn, 3);
        level.setBlock(trapW0, ewWire, 3);

        if (!level.getBlockState(trapSupport).getValue(TrapDoorBlock.OPEN)) {
            throw new AssertionError("Cascading trapdoor failed to open at ox=" + ox);
        }
        if (!level.getBlockState(trapW1).isAir()) {
            throw new AssertionError("Wire W1 atop opened trapdoor failed to pop at ox=" + ox);
        }
        int w2Power = level.getBlockState(trapW2).getValue(RedstoneWireBlock.POWER);
        int w3Power = level.getBlockState(trapW3).getValue(RedstoneWireBlock.POWER);
        if (w2Power != 0 || w3Power != 0) {
            throw new AssertionError(
                "Ghost power retained after cascading wire break at ox=" + ox + ": W2=" + w2Power + " W3=" + w3Power
            );
        }
    }

    private static void assertIdenticalRegionStates(
        ServerLevel level,
        int javaOx,
        int nativeOx,
        int minY,
        int maxY,
        int minZ,
        int maxZ,
        int spanX
    ) {
        for (int dx = 0; dx <= spanX; dx++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockState sj = level.getBlockState(new BlockPos(javaOx + dx, y, z));
                    BlockState sn = level.getBlockState(new BlockPos(nativeOx + dx, y, z));
                    if (sj != sn) {
                        throw new AssertionError(
                            "Redstone state mismatch at offset=(" + dx + "," + y + "," + z + ") java=" + sj + " native=" + sn
                        );
                    }
                }
            }
        }
    }

    private static void clearWorldRegion(
        ServerLevel level,
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int y = maxY; y >= minY; y--) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (!level.getBlockState(p).isAir()) {
                        level.setBlock(p, air, 2);
                    }
                }
            }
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

        runRedstoneGridBenchmark(level, loader);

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

    private static void runRedstoneGridBenchmark(ServerLevel level, String loader) {
        BlockPos anchor = resolveLoadedAnchor(level, 148);
        LongSet forced = ParityOracle.acquireForcedChunks(level, anchor, 2);
        int ox = anchor.getX();
        int oy = anchor.getY();
        int oz = anchor.getZ();
        int grid = 9;
        try {
        clearWorldRegion(level, ox - 2, oy - 1, oz - 2, ox + grid + 2, oy + 3, oz + grid + 2);
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState wire = Blocks.REDSTONE_WIRE.defaultBlockState();
        BlockState rsBlock = Blocks.REDSTONE_BLOCK.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();

        for (int dx = 0; dx <= grid + 1; dx++) {
            for (int dz = 0; dz <= grid + 1; dz++) {
                level.setBlock(new BlockPos(ox + dx, oy, oz + dz), stone, 2);
            }
        }
        for (int dx = 1; dx <= grid; dx++) {
            for (int dz = 1; dz <= grid; dz++) {
                level.setBlock(new BlockPos(ox + dx, oy + 1, oz + dz), wire, 2);
            }
        }
        BlockPos srcA = new BlockPos(ox, oy + 1, oz + 1);
        BlockPos srcB = new BlockPos(ox + grid + 1, oy + 1, oz + grid);

        double[] javaMs = new double[MEASURED_PAIRS];
        double[] nativeMs = new double[MEASURED_PAIRS];

        for (int pair = 0; pair < WARMUP_PAIRS + MEASURED_PAIRS; pair++) {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, true);
            long tJ0 = System.nanoTime();
            level.setBlock(srcA, rsBlock, 3);
            level.setBlock(srcB, rsBlock, 3);
            level.setBlock(srcA, air, 3);
            level.setBlock(srcB, air, 3);
            long durJ = System.nanoTime() - tJ0;
            long hashJ = hashWireGrid(level, ox, oy + 1, oz, grid);

            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);
            long tN0 = System.nanoTime();
            level.setBlock(srcA, rsBlock, 3);
            level.setBlock(srcB, rsBlock, 3);
            level.setBlock(srcA, air, 3);
            level.setBlock(srcB, air, 3);
            long durN = System.nanoTime() - tN0;
            long hashN = hashWireGrid(level, ox, oy + 1, oz, grid);

            if (hashJ != hashN) {
                throw new AssertionError("Redstone grid benchmark checksum mismatch!");
            }
            if (pair >= WARMUP_PAIRS) {
                int idx = pair - WARMUP_PAIRS;
                javaMs[idx] = durJ / 1_000_000.0;
                nativeMs[idx] = durN / 1_000_000.0;
            }
        }
        clearWorldRegion(level, ox - 2, oy - 1, oz - 2, ox + grid + 2, oy + 3, oz + grid + 2);
        Arrays.sort(javaMs);
        Arrays.sort(nativeMs);
        double medJ = javaMs[MEASURED_PAIRS / 2];
        double medN = nativeMs[MEASURED_PAIRS / 2];
        LOGGER.info(
            "RedstoneWireGridBench loader={} 9x9_cycles FALLBACK_JAVA={}ms -> ACTIVE_NATIVE={}ms ({}x)",
            loader,
            fmt(medJ),
            fmt(medN),
            fmt(medJ / Math.max(0.001, medN))
        );
        } finally {
            ParityOracle.releaseForcedChunks(level, forced);
        }
    }

    private static long hashWireGrid(ServerLevel level, int ox, int y, int oz, int grid) {
        long h = 0xcbf29ce484222325L;
        for (int dx = 1; dx <= grid; dx++) {
            for (int dz = 1; dz <= grid; dz++) {
                int p = level.getBlockState(new BlockPos(ox + dx, y, oz + dz)).getValue(RedstoneWireBlock.POWER);
                h = (h ^ p) * 0x100000001b3L;
            }
        }
        return h;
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

    private static void checkAll(LightEngine<?, ?> engineA, LightEngine<?, ?> engineB, List<BlockPos> positions) {
        for (BlockPos pos : positions) {
            engineA.checkBlock(pos);
            engineB.checkBlock(pos);
        }
    }

    private static int runJavaUpdates(LightEngine<?, ?> engine) {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, true);
        try {
            return engine.runLightUpdates();
        } finally {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);
        }
    }

    private static int runNativeUpdates(LightEngine<?, ?> engine) {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.LIGHTING_REDSTONE, false);
        return engine.runLightUpdates();
    }

    private static long assertZeroDataLayerDiff(
        String phaseLabel,
        LightEngine<?, ?> engineJava,
        LightEngine<?, ?> engineNative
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

    private static long countDataLayerNibbleDiffs(LightEngine<?, ?> engineJava, LightEngine<?, ?> engineNative) {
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
