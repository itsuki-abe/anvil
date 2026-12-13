package dev.itsuki.anvil.harness;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilQueryStatsSnapshot;
import dev.itsuki.anvil.spatial.AnvilLevelAccess;
import dev.itsuki.anvil.spatial.AnvilTrackedStorage;
import dev.itsuki.anvil.spatial.AnvilWorldBridge;
import java.io.IOException;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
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
        double e2ePushTickJavaMedianMs,
        double e2ePushTickNativeMedianMs,
        double e2ePushTickReductionPct,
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
                  "e2e_entity_push_tick_ms": {
                    "fallback_java_median": %.3f,
                    "active_native_median": %.3f,
                    "time_saved_pct": %.1f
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
                e2ePushTickJavaMedianMs,
                e2ePushTickNativeMedianMs,
                e2ePushTickReductionPct,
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
        AnvilTrackedStorage storage = ((AnvilLevelAccess) level).anvilGetTrackedStorage();
        if (storage == null) {
            throw new IllegalStateException("EntitySectionStorage Mixin hook missing");
        }
        AnvilWorldBridge bridge = storage.anvilEnsureBridge();
        if (bridge == null) {
            throw new IllegalStateException("AnvilWorldBridge native handle unavailable");
        }

        ParityOracle.ensureChunksLoadedReadOnly(level, center, 3);

        List<Entity> spawned = new ArrayList<>(entityCount);
        Random rng = new Random(0xA471_BEEF_2604L);

        try {
            for (int i = 0; i < entityCount; i++) {
                double x = center.getX() + (rng.nextDouble() - 0.5) * 64.0;
                double y = center.getY() + rng.nextDouble() * 32.0;
                double z = center.getZ() + (rng.nextDouble() - 0.5) * 64.0;
                Entity e = ParityOracle.createDiverseEntity(level, i, x, y, z);
                if (e != null) {
                    e.setNoGravity(true);
                    level.addFreshEntity(e);
                    spawned.add(e);
                }
            }
            level.getEntityManager().tick();

            QuerySpec[] queries = new QuerySpec[queryCount];
            for (int q = 0; q < queryCount; q++) {
                double qx = center.getX() + (rng.nextDouble() - 0.5) * 60.0;
                double qy = center.getY() + rng.nextDouble() * 28.0;
                double qz = center.getZ() + (rng.nextDouble() - 0.5) * 60.0;
                double r = 2.5 + rng.nextDouble() * 9.5;
                AABB box = new AABB(qx - r, qy - r, qz - r, qx + r, qy + r, qz + r);
                queries[q] = new QuerySpec(box, q % 5);
            }

            double[] javaMs = new double[measuredPairs];
            double[] nativeMs = new double[measuredPairs];
            double[] e2eJavaMs = new double[measuredPairs];
            double[] e2eNativeMs = new double[measuredPairs];
            int errors = 0;
            boolean allChecksumsMatched = true;
            AnvilQueryStatsSnapshot capturedStats = AnvilQueryStatsSnapshot.ZERO;

            int totalPairs = warmupPairs + measuredPairs;
            for (int pair = 0; pair < totalPairs; pair++) {
                boolean evenFirst = (pair % 2 == 0);
                long hitsJava;
                long hitsNative;
                long durJavaNs;
                long durNativeNs;
                long e2eJavaNs;
                long e2eNativeNs;

                if (evenFirst) {
                    ModuleRegistry.global().setForceFallbackOverride(true);
                    applyDeterministicJiggle(spawned, pair);
                    long t0 = System.nanoTime();
                    hitsJava = executeQueryPass(level, queries);
                    durJavaNs = System.nanoTime() - t0;

                    long te0 = System.nanoTime();
                    long pushJava = executeEndToEndPushPass(level, spawned);
                    e2eJavaNs = System.nanoTime() - te0;

                    ModuleRegistry.global().setForceFallbackOverride(false);
                    storage.anvilEnsureBridge();
                    applyDeterministicJiggle(spawned, pair);
                    long t1 = System.nanoTime();
                    hitsNative = executeQueryPass(level, queries);
                    durNativeNs = System.nanoTime() - t1;

                    long te1 = System.nanoTime();
                    long pushNative = executeEndToEndPushPass(level, spawned);
                    e2eNativeNs = System.nanoTime() - te1;

                    if (pushJava != pushNative) {
                        errors++;
                        allChecksumsMatched = false;
                    }
                } else {
                    ModuleRegistry.global().setForceFallbackOverride(false);
                    storage.anvilEnsureBridge();
                    applyDeterministicJiggle(spawned, pair);
                    long t1 = System.nanoTime();
                    hitsNative = executeQueryPass(level, queries);
                    durNativeNs = System.nanoTime() - t1;

                    long te1 = System.nanoTime();
                    long pushNative = executeEndToEndPushPass(level, spawned);
                    e2eNativeNs = System.nanoTime() - te1;

                    ModuleRegistry.global().setForceFallbackOverride(true);
                    applyDeterministicJiggle(spawned, pair);
                    long t0 = System.nanoTime();
                    hitsJava = executeQueryPass(level, queries);
                    durJavaNs = System.nanoTime() - t0;

                    long te0 = System.nanoTime();
                    long pushJava = executeEndToEndPushPass(level, spawned);
                    e2eJavaNs = System.nanoTime() - te0;

                    if (pushJava != pushNative) {
                        errors++;
                        allChecksumsMatched = false;
                    }
                }

                if (hitsJava != hitsNative || hitsNative <= 0L) {
                    errors++;
                    allChecksumsMatched = false;
                }

                if (pair >= warmupPairs) {
                    int idx = pair - warmupPairs;
                    javaMs[idx] = durJavaNs / 1_000_000.0;
                    nativeMs[idx] = durNativeNs / 1_000_000.0;
                    e2eJavaMs[idx] = e2eJavaNs / 1_000_000.0;
                    e2eNativeMs[idx] = e2eNativeNs / 1_000_000.0;
                }
            }

            ModuleRegistry.global().setForceFallbackOverride(false);
            storage.anvilEnsureBridge();
            applyDeterministicJiggle(spawned, totalPairs - 1);
            bridge.setAccumulateStatsEnabled(true);
            long counterCheckHits = executeQueryPass(level, queries);
            capturedStats = bridge.accumulatedStats();
            bridge.setAccumulateStatsEnabled(false);
            if (capturedStats.queriesExecuted() != queryCount || counterCheckHits <= 0L) {
                errors++;
                allChecksumsMatched = false;
            }

            Arrays.sort(javaMs);
            Arrays.sort(nativeMs);
            Arrays.sort(e2eJavaMs);
            Arrays.sort(e2eNativeMs);

            double medJava = javaMs[measuredPairs / 2];
            double medNative = nativeMs[measuredPairs / 2];
            double medE2eJava = e2eJavaMs[measuredPairs / 2];
            double medE2eNative = e2eNativeMs[measuredPairs / 2];
            double e2eReductionPct = ((medE2eJava - medE2eNative) / Math.max(0.001, medE2eJava)) * 100.0;

            BenchReport report = new BenchReport(
                spawned.size(),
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
                medE2eJava,
                medE2eNative,
                e2eReductionPct,
                capturedStats
            );

            LOGGER.info(
                "AnvilBench entities={} queries={} pairs={} errors={} checksumMatch={} "
                    + "FALLBACK_JAVA={}ms [{}..{}] -> ACTIVE_NATIVE={}ms [{}..{}] ({}x) "
                    + "e2ePushTick={}ms->{}ms (saved={}%) stats={}",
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
                fmt(report.e2ePushTickJavaMedianMs()),
                fmt(report.e2ePushTickNativeMedianMs()),
                fmt(report.e2ePushTickReductionPct()),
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
            String jfrOut = System.getProperty("anvil.profile.jfr");
            if (jfrOut != null && !jfrOut.isBlank()) {
                runUnreportedJfrProfile(level, storage, queries, Path.of(jfrOut));
            }
            return report;
        } finally {
            ModuleRegistry.global().setForceFallbackOverride(false);
            for (Entity e : spawned) {
                if (!e.isRemoved()) {
                    e.discard();
                }
            }

        }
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

    private static long executeQueryPass(ServerLevel level, QuerySpec[] queries) {
        long totalHits = 0L;
        for (QuerySpec q : queries) {
            List<? extends Entity> res = switch (q.kind()) {
                case 0 -> level.getEntities((Entity) null, q.box(), e -> true);
                case 1 -> level.getEntities(EntityTypeTest.forClass(LivingEntity.class), q.box(), e -> true);
                case 2 -> level.getEntities(EntityTypeTest.forClass(Mob.class), q.box(), e -> true);
                case 3 -> level.getEntities(EntityTypeTest.forClass(ItemEntity.class), q.box(), e -> true);
                default -> level.getEntities(EntityTypeTest.forClass(ArmorStand.class), q.box(), e -> true);
            };
            totalHits += res.size();
        }
        return totalHits;
    }

    private static long executeEndToEndPushPass(ServerLevel level, List<Entity> entities) {
        long interactions = 0L;
        double sink = 0.0;
        for (Entity actor : entities) {
            if (!(actor instanceof LivingEntity)) {
                continue;
            }
            AABB pushBox = actor.getBoundingBox().inflate(0.2, 0.0, 0.2);
            List<Entity> pushable = level.getPushableEntities(actor, pushBox);
            for (Entity other : pushable) {
                double dx = other.getX() - actor.getX();
                double dz = other.getZ() - actor.getZ();
                double d = Math.max(Math.abs(dx), Math.abs(dz));
                if (d >= 0.01) {
                    sink += (dx + dz) / Math.sqrt(d);
                    interactions++;
                }
            }
        }
        return interactions ^ (Double.doubleToRawLongBits(sink) & 0xFFL);
    }

    private static void runUnreportedJfrProfile(
        ServerLevel level,
        AnvilTrackedStorage storage,
        QuerySpec[] queries,
        Path jfrPath
    ) {
        ModuleRegistry.global().setForceFallbackOverride(false);
        storage.anvilEnsureBridge();
        try (Recording rec = new Recording(Configuration.getConfiguration("profile"))) {
            rec.setToDisk(true);
            rec.start();
            long sink = 0L;
            for (int iter = 0; iter < 400; iter++) {
                sink ^= executeQueryPass(level, queries);
            }
            rec.stop();
            if (jfrPath.getParent() != null) {
                Files.createDirectories(jfrPath.getParent());
            }
            rec.dump(jfrPath);
            LOGGER.info("Wrote un-reported JFR profile to {} (sink={})", jfrPath, sink);
        } catch (Exception e) {
            LOGGER.warn("JFR profile capture failed: {}", e.getMessage());
        }
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }
}
