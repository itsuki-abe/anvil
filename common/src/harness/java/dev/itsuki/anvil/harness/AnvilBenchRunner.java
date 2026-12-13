package dev.itsuki.anvil.harness;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilQueryStatsSnapshot;
import dev.itsuki.anvil.spatial.AnvilLevelAccess;
import dev.itsuki.anvil.spatial.AnvilTrackedStorage;
import dev.itsuki.anvil.spatial.AnvilWorldBridge;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AnvilBenchRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilBench");

    public static final int DEFAULT_ENTITY_COUNT = 1024;
    public static final int DEFAULT_QUERY_COUNT = 1024;
    public static final int DEFAULT_WARMUP_PAIRS = 12;
    public static final int DEFAULT_MEASURED_PAIRS = 7;
    private static final int TICKS_PER_SERVER_PASS = 40;

    public record BenchReport(
        int entityCount,
        int queryCountPerPass,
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
        double serverTickJavaMedianMs,
        double serverTickJavaMinMs,
        double serverTickJavaMaxMs,
        double serverTickNativeMedianMs,
        double serverTickNativeMinMs,
        double serverTickNativeMaxMs,
        double serverTickSavedPct,
        long serverTickQueriesPerTick,
        AnvilQueryStatsSnapshot nativeWorkStats
    ) {
        public String toJson() {
            return String.format(
                Locale.ROOT,
                """
                {
                  "entity_count": %d,
                  "queries_per_pass": %d,
                  "measured_pairs": %d,
                  "error_count": %d,
                  "checksum_matched": %s,
                  "fallback_java_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
                  "active_native_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
                  "speedup_ratio": %.3f,
                  "server_tick_ms": {
                    "fallback_java_median": %.3f,
                    "fallback_java_min": %.3f,
                    "fallback_java_max": %.3f,
                    "active_native_median": %.3f,
                    "active_native_min": %.3f,
                    "active_native_max": %.3f,
                    "time_saved_pct": %.1f,
                    "queries_per_tick": %d
                  },
                  "work_counters": {
                    "queries_executed": %d,
                    "dirty_slots_flushed": %d,
                    "sections_visited": %d,
                    "simd_vectors_evaluated": %d,
                    "entities_tested": %d,
                    "intersections_emitted": %d
                  }
                }
                """,
                entityCount,
                queryCountPerPass,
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
                serverTickJavaMedianMs,
                serverTickJavaMinMs,
                serverTickJavaMaxMs,
                serverTickNativeMedianMs,
                serverTickNativeMinMs,
                serverTickNativeMaxMs,
                serverTickSavedPct,
                serverTickQueriesPerTick,
                nativeWorkStats.queriesExecuted(),
                nativeWorkStats.dirtySlotsFlushed(),
                nativeWorkStats.sectionsVisited(),
                nativeWorkStats.simdVectorsEvaluated(),
                nativeWorkStats.entitiesTested(),
                nativeWorkStats.intersectionsEmitted()
            );
        }
    }

    private record QuerySpec(AABB box, int kind) {}

    private record QueryPassResult(long rollingHash, long totalHits) {}

    private AnvilBenchRunner() {}

    public static BenchReport runCrowdedBroadphaseBench(ServerLevel level, BlockPos center, Path optionalReportFile) {
        return runCrowdedBroadphaseBench(
            level,
            center,
            DEFAULT_ENTITY_COUNT,
            DEFAULT_QUERY_COUNT,
            DEFAULT_WARMUP_PAIRS,
            DEFAULT_MEASURED_PAIRS,
            optionalReportFile
        );
    }

    public static BenchReport runCrowdedBroadphaseBench(
        ServerLevel level,
        BlockPos center,
        int entityCount,
        int queryCount,
        int warmupPairs,
        int measuredPairs,
        Path optionalReportFile
    ) {
        if (measuredPairs < 5) {
            throw new IllegalArgumentException("benchmark-checklist requires >= 5 alternating pairs, got " + measuredPairs);
        }

        ModuleRegistry.global().setForceFallbackOverride(false);
        ModuleRegistry.global().setQueryDispatchFallbackOverride(false);
        AnvilTrackedStorage storage = ((AnvilLevelAccess) level).anvilGetTrackedStorage();
        if (storage == null) {
            throw new IllegalStateException("EntitySectionStorage Mixin hook missing");
        }
        AnvilWorldBridge bridge = storage.anvilEnsureBridge();
        if (bridge == null) {
            throw new IllegalStateException("AnvilWorldBridge native handle unavailable");
        }

        List<ParityOracle.SavedBlock> savedBlocks = new ArrayList<>();
        List<Entity> spawned = new ArrayList<>(entityCount + 256);
        Random rng = new Random(0xA471_BEEF_2604L);

        LongSet newlyForced = ParityOracle.acquireForcedChunks(level, center, 2);
        try {
            ParityOracle.buildWalledStonePen(level, center, 26, 8, savedBlocks);

            int churnExtra = Math.max(64, entityCount / 4);
            int initialBatch = entityCount + churnExtra;
            for (int i = 0; i < initialBatch; i++) {
                double x = center.getX() + (rng.nextDouble() - 0.5) * 48.0;
                double y = center.getY() + 0.5 + rng.nextDouble() * 4.0;
                double z = center.getZ() + (rng.nextDouble() - 0.5) * 48.0;
                Entity e = ParityOracle.createDiverseEntity(level, i, x, y, z, true);
                if (e != null) {
                    e.tickCount = i % 20;
                    level.addFreshEntity(e);
                    spawned.add(e);
                }
            }
            level.getEntityManager().tick();

            List<Integer> churnOrder = new ArrayList<>(spawned.size());
            for (int i = 0; i < spawned.size(); i++) {
                churnOrder.add(i);
            }
            Collections.shuffle(churnOrder, rng);
            List<Entity> activeEntities = new ArrayList<>(entityCount);
            for (int i = 0; i < churnOrder.size(); i++) {
                Entity candidate = spawned.get(churnOrder.get(i));
                if (i < churnExtra) {
                    candidate.discard();
                } else {
                    activeEntities.add(candidate);
                }
            }
            level.getEntityManager().tick();

            for (int settle = 0; settle < 3; settle++) {
                level.resetEmptyTime();
                level.tick(() -> true);
            }

            QuerySpec[] queries = new QuerySpec[queryCount];
            for (int q = 0; q < queryCount; q++) {
                double qx = center.getX() + (rng.nextDouble() - 0.5) * 48.0;
                double qy = center.getY() + rng.nextDouble() * 8.0;
                double qz = center.getZ() + (rng.nextDouble() - 0.5) * 48.0;
                double r = 2.5 + rng.nextDouble() * 9.5;
                AABB box = new AABB(qx - r, qy - r, qz - r, qx + r, qy + r, qz + r);
                queries[q] = new QuerySpec(box, q % 5);
            }

            double[] javaMs = new double[measuredPairs];
            double[] nativeMs = new double[measuredPairs];
            int errors = 0;
            boolean allChecksumsMatched = true;

            int totalPairs = warmupPairs + measuredPairs;
            for (int pair = 0; pair < totalPairs; pair++) {
                boolean evenFirst = (pair % 2 == 0);
                QueryPassResult resJava;
                QueryPassResult resNative;
                long durJavaNs;
                long durNativeNs;

                if (evenFirst) {
                    ModuleRegistry.global().setQueryDispatchFallbackOverride(true);
                    applyDeterministicJiggle(activeEntities, pair);
                    long t0 = System.nanoTime();
                    resJava = executeQueryPass(level, queries);
                    durJavaNs = System.nanoTime() - t0;

                    ModuleRegistry.global().setQueryDispatchFallbackOverride(false);
                    applyDeterministicJiggle(activeEntities, pair);
                    long t1 = System.nanoTime();
                    resNative = executeQueryPass(level, queries);
                    durNativeNs = System.nanoTime() - t1;
                } else {
                    ModuleRegistry.global().setQueryDispatchFallbackOverride(false);
                    applyDeterministicJiggle(activeEntities, pair);
                    long t1 = System.nanoTime();
                    resNative = executeQueryPass(level, queries);
                    durNativeNs = System.nanoTime() - t1;

                    ModuleRegistry.global().setQueryDispatchFallbackOverride(true);
                    applyDeterministicJiggle(activeEntities, pair);
                    long t0 = System.nanoTime();
                    resJava = executeQueryPass(level, queries);
                    durJavaNs = System.nanoTime() - t0;
                }

                if (resJava.rollingHash() != resNative.rollingHash()
                    || resJava.totalHits() != resNative.totalHits()
                    || resNative.totalHits() <= 0L) {
                    errors++;
                    allChecksumsMatched = false;
                }

                if (pair >= warmupPairs) {
                    int idx = pair - warmupPairs;
                    javaMs[idx] = durJavaNs / 1_000_000.0;
                    nativeMs[idx] = durNativeNs / 1_000_000.0;
                }
            }
            ModuleRegistry.global().setQueryDispatchFallbackOverride(false);

            applyDeterministicJiggle(activeEntities, totalPairs - 1);
            bridge.setAccumulateStatsEnabled(true);
            QueryPassResult counterCheck = executeQueryPass(level, queries);
            AnvilQueryStatsSnapshot capturedQueryStats = bridge.accumulatedStats();
            bridge.setAccumulateStatsEnabled(false);
            if (capturedQueryStats.queriesExecuted() != queryCount || counterCheck.totalHits() <= 0L) {
                errors++;
                allChecksumsMatched = false;
            }

            double[] tickJavaMs = new double[measuredPairs];
            double[] tickNativeMs = new double[measuredPairs];
            int tickWarmupPairs = 1;
            int totalTickPairs = tickWarmupPairs + measuredPairs;

            for (int pair = 0; pair < totalTickPairs; pair++) {
                boolean evenFirst = (pair % 2 == 0);
                long tickJavaNs;
                long tickNativeNs;

                if (evenFirst) {
                    tickJavaNs = runSymmetricServerTickWindow(level, storage, true);
                    tickNativeNs = runSymmetricServerTickWindow(level, storage, false);
                } else {
                    tickNativeNs = runSymmetricServerTickWindow(level, storage, false);
                    tickJavaNs = runSymmetricServerTickWindow(level, storage, true);
                }

                if (pair >= tickWarmupPairs) {
                    int idx = pair - tickWarmupPairs;
                    tickJavaMs[idx] = (tickJavaNs / 1_000_000.0) / TICKS_PER_SERVER_PASS;
                    tickNativeMs[idx] = (tickNativeNs / 1_000_000.0) / TICKS_PER_SERVER_PASS;
                }
            }

            ModuleRegistry.global().setForceFallbackOverride(false);
            storage.anvilEnsureBridge();
            bridge.setAccumulateStatsEnabled(true);
            level.resetEmptyTime();
            level.tick(() -> true);
            AnvilQueryStatsSnapshot singleTickStats = bridge.accumulatedStats();
            bridge.setAccumulateStatsEnabled(false);
            long liveAlive = activeEntities.stream().filter(e -> !e.isRemoved()).count();
            if (singleTickStats.queriesExecuted() <= 0L || liveAlive != activeEntities.size()) {
                errors++;
                allChecksumsMatched = false;
            }

            Arrays.sort(javaMs);
            Arrays.sort(nativeMs);
            Arrays.sort(tickJavaMs);
            Arrays.sort(tickNativeMs);

            double medJava = javaMs[measuredPairs / 2];
            double medNative = nativeMs[measuredPairs / 2];
            double medTickJava = tickJavaMs[measuredPairs / 2];
            double medTickNative = tickNativeMs[measuredPairs / 2];
            double tickSavedPct = ((medTickJava - medTickNative) / Math.max(0.001, medTickJava)) * 100.0;

            BenchReport report = new BenchReport(
                activeEntities.size(),
                queryCount,
                measuredPairs,
                errors,
                allChecksumsMatched,
                medJava,
                javaMs[0],
                javaMs[measuredPairs - 1],
                medNative,
                nativeMs[0],
                nativeMs[measuredPairs - 1],
                medJava / Math.max(0.001, medNative),
                medTickJava,
                tickJavaMs[0],
                tickJavaMs[measuredPairs - 1],
                medTickNative,
                tickNativeMs[0],
                tickNativeMs[measuredPairs - 1],
                tickSavedPct,
                singleTickStats.queriesExecuted(),
                capturedQueryStats
            );

            LOGGER.info(
                "AnvilBench entities={} queries={} pairs={} errors={} checksumMatch={} "
                    + "FALLBACK_JAVA={}ms [{}..{}] -> ACTIVE_NATIVE={}ms [{}..{}] ({}x) "
                    + "serverTick={}ms [{}..{}] -> {}ms [{}..{}] (saved={}%, tickQueries={}) stats={}",
                report.entityCount(),
                report.queryCountPerPass(),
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
                fmt(report.serverTickJavaMedianMs()),
                fmt(report.serverTickJavaMinMs()),
                fmt(report.serverTickJavaMaxMs()),
                fmt(report.serverTickNativeMedianMs()),
                fmt(report.serverTickNativeMinMs()),
                fmt(report.serverTickNativeMaxMs()),
                fmt(report.serverTickSavedPct()),
                report.serverTickQueriesPerTick(),
                report.nativeWorkStats()
            );

            if (optionalReportFile != null) {
                try {
                    if (optionalReportFile.getParent() != null) {
                        Files.createDirectories(optionalReportFile.getParent());
                    }
                    Files.writeString(optionalReportFile, report.toJson(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    LOGGER.warn("Failed writing bench report {}: {}", optionalReportFile, e.getMessage());
                }
            }

            if (report.errorCount() != 0 || !report.checksumMatched()) {
                throw new AssertionError("Benchmark parity/work-counter check failed: " + report);
            }
            return report;
        } finally {
            ModuleRegistry.global().setQueryDispatchFallbackOverride(false);
            ModuleRegistry.global().setForceFallbackOverride(false);
            for (Entity e : spawned) {
                if (!e.isRemoved()) {
                    e.discard();
                }
            }
            level.getEntityManager().tick();
            ParityOracle.restoreBlocks(level, savedBlocks);
            ParityOracle.releaseForcedChunks(level, newlyForced);
        }
    }

    private static long runSymmetricServerTickWindow(
        ServerLevel level,
        AnvilTrackedStorage storage,
        boolean fallbackJava
    ) {
        ModuleRegistry.global().setForceFallbackOverride(fallbackJava);
        if (!fallbackJava) {
            storage.anvilEnsureBridge();
        }
        long t0 = System.nanoTime();
        for (int t = 0; t < TICKS_PER_SERVER_PASS; t++) {
            level.resetEmptyTime();
            level.tick(() -> true);
        }
        return System.nanoTime() - t0;
    }

    private static void applyDeterministicJiggle(List<Entity> entities, int pairIndex) {
        double shift = ((pairIndex & 3) - 1.5) * 0.125;
        int limit = Math.min(64, entities.size());
        for (int i = 0; i < limit; i++) {
            Entity e = entities.get(i);
            if (!e.isRemoved()) {
                AABB bb = e.getBoundingBox();
                double w = (bb.maxX - bb.minX) * 0.5;
                double h = bb.maxY - bb.minY;
                double cx = Math.floor(e.getX()) + 0.5 + shift;
                double cy = e.getY();
                double cz = Math.floor(e.getZ()) + 0.5 - shift;
                e.setBoundingBox(new AABB(cx - w, cy, cz - w, cx + w, cy + h, cz + w));
            }
        }
    }

    private static QueryPassResult executeQueryPass(ServerLevel level, QuerySpec[] queries) {
        long rollingHash = 1L;
        long totalHits = 0L;
        for (QuerySpec q : queries) {
            List<? extends Entity> res = switch (q.kind()) {
                case 0 -> level.getEntities((Entity) null, q.box(), e -> true);
                case 1 -> level.getEntities(EntityTypeTest.forClass(LivingEntity.class), q.box(), e -> true);
                case 2 -> level.getEntities(EntityTypeTest.forClass(Mob.class), q.box(), e -> true);
                case 3 -> level.getEntities(EntityTypeTest.forClass(ItemEntity.class), q.box(), e -> true);
                default -> level.getEntities(EntityTypeTest.forClass(ArmorStand.class), q.box(), e -> true);
            };
            int n = res.size();
            rollingHash = rollingHash * 31L + n;
            for (int i = 0; i < n; i++) {
                rollingHash = rollingHash * 31L + res.get(i).getId();
            }
            totalHits += n;
        }
        return new QueryPassResult(rollingHash, totalHits);
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }
}
