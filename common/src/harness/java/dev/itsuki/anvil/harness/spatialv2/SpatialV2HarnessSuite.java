package dev.itsuki.anvil.harness.spatialv2;

import com.google.common.collect.ImmutableList;
import dev.itsuki.anvil.harness.ParityOracle;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.spatial.v2.AnvilCachedVoxelShape;
import dev.itsuki.anvil.spatial.v2.AnvilCollisionAccess;
import dev.itsuki.anvil.spatial.v2.AnvilSpatialV2StatsSnapshot;
import dev.itsuki.anvil.spatial.v2.SpatialV2Dispatcher;
import dev.itsuki.anvil.spatial.v2.SpatialV2Layouts;
import dev.itsuki.anvil.spatial.v2.SpatialV2Native;
import it.unimi.dsi.fastutil.longs.LongSet;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.block.state.properties.WallSide;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SpatialV2HarnessSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilHarness-spatialv2");

    private static BlockPos resolveLoadedSkyAnchor(ServerLevel level, int y) {
        LongSet preForced = level.getForceLoadedChunks();
        if (!preForced.isEmpty()) {
            long packed = preForced.iterator().nextLong();
            return new BlockPos((ChunkPos.getX(packed) << 4) + 8, y, (ChunkPos.getZ(packed) << 4) + 8);
        }
        return new BlockPos(8, y, 8);
    }

    public static final int SWEEPS_PER_PASS = 2048;
    public static final int E2E_SWEEPS_PER_PASS = 512;
    public static final int WARMUP_PAIRS = 12;
    public static final int MEASURED_PAIRS = 7;

    private record SweepSpec(Vec3 movement, AABB entityBox, List<VoxelShape> colliders) {}

    private record SweepPassResult(long rollingBitsHash, long totalComponentsChecked) {}

    private SpatialV2HarnessSuite() {}

    public static void runParityAndFaultSuite(ServerLevel level) {
        Objects.requireNonNull(level, "level");

        ModuleRegistry.global().setForceFallbackOverride(false);
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
        SpatialV2Dispatcher.setFaultMode(SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_NONE);

        SpatialV2Native v2 = SpatialV2Native.tryResolveRuntime();
        if (v2 == null) {
            throw new IllegalStateException("SpatialV2Native runtime symbol lookup unavailable");
        }
        if (!(Shapes.block() instanceof AnvilCachedVoxelShape)) {
            throw new IllegalStateException("VoxelShapeCacheMixin duck interface missing on Shapes.block()");
        }

        ArmorStand probe = EntityTypes.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND);
        if (!(probe instanceof AnvilCollisionAccess collideAccess)) {
            throw new IllegalStateException("EntityCollisionMixin duck interface missing on Entity");
        }

        int hwSimd = v2.hardwareSimdLevel();
        if (System.getProperty("os.arch", "").contains("64") && !System.getProperty("os.arch", "").contains("aarch64")) {
            if (hwSimd != SpatialV2Layouts.ANVIL_SIMD_AVX2 || v2.simdLevel() != SpatialV2Layouts.ANVIL_SIMD_AVX2) {
                throw new AssertionError("Expected runtime AVX2 active on x86_64 host, got hw=" + hwSimd + " active=" + v2.simdLevel());
            }
        }

        BlockPos parityAnchor = resolveLoadedSkyAnchor(level, 160);
        List<ParityOracle.SavedBlock> savedBlocks = new ArrayList<>();
        List<Entity> spawned = new ArrayList<>();
        LongSet forced = ParityOracle.acquireForcedChunks(level, parityAnchor, 1);
        try {
            buildComplexObstacleCourse(level, parityAnchor, 11, savedBlocks);

            verifyBroadphaseSse2VsAvx2LiveParity(level, parityAnchor, v2, spawned);
            discardAll(level, spawned);

            int directSweepsVerified = verifyDirectZeroUlpMultiShapeParity(level, parityAnchor, v2, collideAccess);
            int e2eSweepsVerified = verifyEndToEndCollideBoundingBoxZeroUlpParity(level, parityAnchor, probe);
            directSweepsVerified += e2eSweepsVerified;
            long liveEntityStepsVerified = verifyLiveEntityObstacleCourseReplay(level, parityAnchor);
            verifyNegativeFaultControls(collideAccess);

            LOGGER.info(
                "SpatialV2HarnessSuite parity & fault checks PASSED (simdLevel={}, directZeroUlpSweeps={}, liveEntityTickChecks={})",
                v2.simdLevel(),
                directSweepsVerified,
                liveEntityStepsVerified
            );
        } finally {
            v2.setSimdOverrideRaw(SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO);
            SpatialV2Dispatcher.setFaultMode(SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_NONE);
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
            ModuleRegistry.global().setForceFallbackOverride(false);
            discardAll(level, spawned);
            ParityOracle.restoreBlocks(level, savedBlocks);
            ParityOracle.releaseForcedChunks(level, forced);
        }
    }

    public static void runBenchmarkSuite(ServerLevel level, String loader) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(loader, "loader");

        ModuleRegistry.global().setForceFallbackOverride(false);
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
        SpatialV2Dispatcher.setFaultMode(SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_NONE);

        SpatialV2Native v2 = SpatialV2Native.tryResolveRuntime();
        if (v2 == null) {
            throw new IllegalStateException("SpatialV2Native unavailable for benchmark");
        }
        v2.setSimdOverrideRaw(SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO);

        ArmorStand probe = EntityTypes.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND);
        if (!(probe instanceof AnvilCollisionAccess collideAccess)) {
            throw new IllegalStateException("EntityCollisionMixin missing for benchmark");
        }

        BlockPos benchAnchor = resolveLoadedSkyAnchor(level, 184);
        List<ParityOracle.SavedBlock> savedBlocks = new ArrayList<>();
        LongSet forced = ParityOracle.acquireForcedChunks(level, benchAnchor, 1);
        try {
            buildComplexObstacleCourse(level, benchAnchor, 11, savedBlocks);

            SweepSpec[] specs = buildBenchmarkSweepCorpus(level, benchAnchor, SWEEPS_PER_PASS, true);

            double[] javaMs = new double[MEASURED_PAIRS];
            double[] nativeMs = new double[MEASURED_PAIRS];
            int errors = 0;
            boolean allChecksumsMatched = true;

            int totalPairs = WARMUP_PAIRS + MEASURED_PAIRS;
            for (int pair = 0; pair < totalPairs; pair++) {
                boolean evenFirst = (pair % 2 == 0);
                SweepPassResult resJava;
                SweepPassResult resNative;
                long durJavaNs;
                long durNativeNs;

                if (evenFirst) {
                    ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, true);
                    long t0 = System.nanoTime();
                    resJava = executeCollideWithShapesPass(collideAccess, specs);
                    durJavaNs = System.nanoTime() - t0;

                    ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
                    long t1 = System.nanoTime();
                    resNative = executeCollideWithShapesPass(collideAccess, specs);
                    durNativeNs = System.nanoTime() - t1;
                } else {
                    ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
                    long t1 = System.nanoTime();
                    resNative = executeCollideWithShapesPass(collideAccess, specs);
                    durNativeNs = System.nanoTime() - t1;

                    ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, true);
                    long t0 = System.nanoTime();
                    resJava = executeCollideWithShapesPass(collideAccess, specs);
                    durJavaNs = System.nanoTime() - t0;
                }

                if (resJava.rollingBitsHash() != resNative.rollingBitsHash()
                    || resJava.totalComponentsChecked() != (long) SWEEPS_PER_PASS * 3L) {
                    errors++;
                    allChecksumsMatched = false;
                }

                if (pair >= WARMUP_PAIRS) {
                    int idx = pair - WARMUP_PAIRS;
                    javaMs[idx] = durJavaNs / 1_000_000.0;
                    nativeMs[idx] = durNativeNs / 1_000_000.0;
                }
            }

            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
            SpatialV2Dispatcher.setAccumulateStatsEnabled(true);
            SweepPassResult statsPass = executeCollideWithShapesPass(collideAccess, specs);
            AnvilSpatialV2StatsSnapshot workStats = SpatialV2Dispatcher.accumulatedStats();
            SpatialV2Dispatcher.setAccumulateStatsEnabled(false);

            if (workStats.movementsEvaluated() != SWEEPS_PER_PASS
                || workStats.simdVectorsEvaluated() <= 0L
                || workStats.boxesTested() <= 0L
                || statsPass.totalComponentsChecked() != (long) SWEEPS_PER_PASS * 3L) {
                errors++;
                allChecksumsMatched = false;
            }

            double[] e2eJavaMs = new double[MEASURED_PAIRS];
            double[] e2eNativeMs = new double[MEASURED_PAIRS];
            int e2eTotalPairs = 2 + MEASURED_PAIRS;
            for (int pair = 0; pair < e2eTotalPairs; pair++) {
                boolean evenFirst = (pair % 2 == 0);
                SweepPassResult eJava;
                SweepPassResult eNative;
                long dj;
                long dn;

                if (evenFirst) {
                    ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, true);
                    long t0 = System.nanoTime();
                    eJava = executeEndToEndCollideBoundingBoxPass(level, specs, E2E_SWEEPS_PER_PASS);
                    dj = System.nanoTime() - t0;

                    ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
                    long t1 = System.nanoTime();
                    eNative = executeEndToEndCollideBoundingBoxPass(level, specs, E2E_SWEEPS_PER_PASS);
                    dn = System.nanoTime() - t1;
                } else {
                    ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
                    long t1 = System.nanoTime();
                    eNative = executeEndToEndCollideBoundingBoxPass(level, specs, E2E_SWEEPS_PER_PASS);
                    dn = System.nanoTime() - t1;

                    ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, true);
                    long t0 = System.nanoTime();
                    eJava = executeEndToEndCollideBoundingBoxPass(level, specs, E2E_SWEEPS_PER_PASS);
                    dj = System.nanoTime() - t0;
                }

                if (eJava.rollingBitsHash() != eNative.rollingBitsHash()) {
                    errors++;
                    allChecksumsMatched = false;
                }
                if (pair >= 2) {
                    int idx = pair - 2;
                    e2eJavaMs[idx] = dj / 1_000_000.0;
                    e2eNativeMs[idx] = dn / 1_000_000.0;
                }
            }

            Arrays.sort(javaMs);
            Arrays.sort(nativeMs);
            Arrays.sort(e2eJavaMs);
            Arrays.sort(e2eNativeMs);

            double medJava = javaMs[MEASURED_PAIRS / 2];
            double medNative = nativeMs[MEASURED_PAIRS / 2];
            double speedup = medJava / Math.max(0.001, medNative);

            double medE2eJava = e2eJavaMs[MEASURED_PAIRS / 2];
            double medE2eNative = e2eNativeMs[MEASURED_PAIRS / 2];
            double e2eSpeedup = medE2eJava / Math.max(0.001, medE2eNative);

            String json = formatBenchmarkJson(
                loader,
                SWEEPS_PER_PASS,
                MEASURED_PAIRS,
                errors,
                allChecksumsMatched,
                medJava,
                javaMs[0],
                javaMs[MEASURED_PAIRS - 1],
                medNative,
                nativeMs[0],
                nativeMs[MEASURED_PAIRS - 1],
                speedup,
                E2E_SWEEPS_PER_PASS,
                medE2eJava,
                e2eJavaMs[0],
                e2eJavaMs[MEASURED_PAIRS - 1],
                medE2eNative,
                e2eNativeMs[0],
                e2eNativeMs[MEASURED_PAIRS - 1],
                e2eSpeedup,
                workStats
            );

            Path outPath = Path.of("anvil-bench-spatialv2-" + loader + ".json");
            try {
                Files.writeString(outPath, json, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new RuntimeException("Failed writing spatialv2 bench JSON: " + outPath, e);
            }

            LOGGER.info(
                "SpatialV2Bench [{}] sweeps={} pairs={} errors={} checksumMatch={} "
                    + "FALLBACK_JAVA={}ms [{}..{}] -> ACTIVE_NATIVE={}ms [{}..{}] ({}x) "
                    + "e2eCollideBoundingBox={}ms -> {}ms ({}x) stats={}",
                loader,
                SWEEPS_PER_PASS,
                MEASURED_PAIRS,
                errors,
                allChecksumsMatched,
                fmt(medJava),
                fmt(javaMs[0]),
                fmt(javaMs[MEASURED_PAIRS - 1]),
                fmt(medNative),
                fmt(nativeMs[0]),
                fmt(nativeMs[MEASURED_PAIRS - 1]),
                fmt(speedup),
                fmt(medE2eJava),
                fmt(medE2eNative),
                fmt(e2eSpeedup),
                workStats
            );

            if (errors != 0 || !allChecksumsMatched) {
                throw new AssertionError("SpatialV2 benchmark failed parity or work-counter validation: " + json);
            }
        } finally {
            SpatialV2Dispatcher.setAccumulateStatsEnabled(false);
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
            ParityOracle.restoreBlocks(level, savedBlocks);
            ParityOracle.releaseForcedChunks(level, forced);
        }
    }

    private static void verifyBroadphaseSse2VsAvx2LiveParity(
        ServerLevel level,
        BlockPos center,
        SpatialV2Native v2,
        List<Entity> spawnedOut
    ) {
        Random rng = new Random(0x51CE_5A72_1111L);
        for (int i = 0; i < 96; i++) {
            double x = center.getX() + (rng.nextDouble() - 0.5) * 20.0;
            double y = center.getY() + 1.5 + rng.nextDouble() * 3.0;
            double z = center.getZ() + (rng.nextDouble() - 0.5) * 20.0;
            Entity e = ParityOracle.createDiverseEntity(level, i, x, y, z, false);
            if (e != null) {
                level.addFreshEntity(e);
                spawnedOut.add(e);
            }
        }
        level.getEntityManager().tick();

        for (int q = 0; q < 128; q++) {
            double qx = center.getX() + (rng.nextDouble() - 0.5) * 22.0;
            double qy = center.getY() + 1.0 + rng.nextDouble() * 4.0;
            double qz = center.getZ() + (rng.nextDouble() - 0.5) * 22.0;
            double r = 2.0 + rng.nextDouble() * 8.0;
            AABB qBox = new AABB(qx - r, qy - r, qz - r, qx + r, qy + r, qz + r);

            if (v2.setSimdOverrideRaw(SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO) != AnvilLayouts.ANVIL_OK) {
                throw new AssertionError("Failed setting AUTO SIMD override");
            }
            List<Entity> hitsAuto = (q % 2 == 0)
                ? level.getEntities((Entity) null, qBox, e -> true)
                : new ArrayList<>(level.getEntities(EntityTypeTest.forClass(ItemEntity.class), qBox, e -> true));

            if (v2.setSimdOverrideRaw(SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_FORCE_BASELINE) != AnvilLayouts.ANVIL_OK) {
                throw new AssertionError("Failed setting FORCE_BASELINE SIMD override");
            }
            List<Entity> hitsBaseline = (q % 2 == 0)
                ? level.getEntities((Entity) null, qBox, e -> true)
                : new ArrayList<>(level.getEntities(EntityTypeTest.forClass(ItemEntity.class), qBox, e -> true));

            if (hitsAuto.size() != hitsBaseline.size()) {
                throw new AssertionError("SSE2 vs AVX2 broadphase count mismatch on q=" + q);
            }
            for (int k = 0; k < hitsAuto.size(); k++) {
                if (hitsAuto.get(k) != hitsBaseline.get(k)) {
                    throw new AssertionError("SSE2 vs AVX2 broadphase entity order mismatch at k=" + k + " on q=" + q);
                }
            }
        }
        v2.setSimdOverrideRaw(SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO);
    }

    private static int verifyDirectZeroUlpMultiShapeParity(
        ServerLevel level,
        BlockPos center,
        SpatialV2Native v2,
        AnvilCollisionAccess collideAccess
    ) {
        SweepSpec[] extCorpus = buildBenchmarkSweepCorpus(level, center, 1024, true);
        SweepSpec[] anyCorpus = buildBenchmarkSweepCorpus(level, center, 512, false);
        SweepSpec[] corpus = new SweepSpec[extCorpus.length + anyCorpus.length];
        System.arraycopy(extCorpus, 0, corpus, 0, extCorpus.length);
        System.arraycopy(anyCorpus, 0, corpus, extCorpus.length, anyCorpus.length);
        int verified = 0;

        for (int simdOverride : new int[]{
            SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO,
            SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_FORCE_BASELINE
        }) {
            v2.setSimdOverrideRaw(simdOverride);
            for (int i = 0; i < corpus.length; i++) {
                SweepSpec spec = corpus[i];

                ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, true);
                Vec3 vanillaVec = collideAccess.anvilCollideWithShapes(spec.movement(), spec.entityBox(), spec.colliders());
                Direction.Axis axis = Direction.Axis.VALUES[i % 3];
                double axisDelta = spec.movement().get(axis);
                double vanillaAxis = Shapes.collide(axis, spec.entityBox(), spec.colliders(), axisDelta);

                ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
                Vec3 nativeVec = collideAccess.anvilCollideWithShapes(spec.movement(), spec.entityBox(), spec.colliders());
                double nativeAxis = Shapes.collide(axis, spec.entityBox(), spec.colliders(), axisDelta);

                assertZeroUlpVec(vanillaVec, nativeVec, "directSweep override=" + simdOverride + " i=" + i);
                assertZeroUlp(vanillaAxis, nativeAxis, "directAxis override=" + simdOverride + " i=" + i);
                verified++;
            }
        }
        v2.setSimdOverrideRaw(SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO);

        List<VoxelShape> grazeBlock = List.of(Shapes.block().move(center.getX() + 1.0, center.getY() + 2.0, center.getZ()));
        double[] epsOffsets = new double[]{-2.0E-7, -1.0E-7, -0.5E-7, 0.0, 0.5E-7, 1.0E-7, 2.0E-7};
        for (double oy : epsOffsets) {
            for (double ox : epsOffsets) {
                AABB grazeBox = new AABB(
                    center.getX() + 0.2 + ox,
                    center.getY() + 3.0 + oy,
                    center.getZ() + 0.2,
                    center.getX() + 1.0 + ox,
                    center.getY() + 3.8 + oy,
                    center.getZ() + 0.8
                );
                for (double d : new double[]{0.6, -0.6, 1.0E-7, -1.0E-7, 0.5E-7, -0.5E-7, 0.0, -0.0, Double.NaN}) {
                    Vec3 mv = new Vec3(d, oy * 8.0, -d);
                    ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, true);
                    Vec3 vExp = collideAccess.anvilCollideWithShapes(mv, grazeBox, grazeBlock);
                    double aExp = Shapes.collide(Direction.Axis.X, grazeBox, grazeBlock, d);

                    ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
                    Vec3 vAct = collideAccess.anvilCollideWithShapes(mv, grazeBox, grazeBlock);
                    double aAct = Shapes.collide(Direction.Axis.X, grazeBox, grazeBlock, d);

                    assertZeroUlpVec(vExp, vAct, "graze ox=" + ox + " oy=" + oy + " d=" + d);
                    assertZeroUlp(aExp, aAct, "grazeAxis ox=" + ox + " oy=" + oy + " d=" + d);
                    verified++;
                }
            }
        }
        return verified;
    }

    private static int verifyEndToEndCollideBoundingBoxZeroUlpParity(
        ServerLevel level,
        BlockPos center,
        Entity probe
    ) {
        List<ParityOracle.SavedBlock> extraSaved = new ArrayList<>();
        BlockPos scafPos = center.offset(2, 1, 2);
        BlockPos snowPos = center.offset(-2, 1, -2);
        BlockPos webPos = center.offset(0, 1, -2);
        setTrackedBlock(level, scafPos, Blocks.SCAFFOLDING.defaultBlockState(), extraSaved);
        setTrackedBlock(level, snowPos, Blocks.POWDER_SNOW.defaultBlockState(), extraSaved);
        setTrackedBlock(level, webPos, Blocks.COBWEB.defaultBlockState(), extraSaved);

        try {
            SweepSpec[] corpus = buildBenchmarkSweepCorpus(level, center, 384, true);
            List<VoxelShape> sampleEntityCollider = List.of(
                Shapes.box(
                    center.getX() - 0.4,
                    center.getY() + 1.0,
                    center.getZ() - 0.4,
                    center.getX() + 0.4,
                    center.getY() + 2.2,
                    center.getZ() + 0.4
                )
            );
            SpatialV2Dispatcher.setAccumulateStatsEnabled(true);
            int verified = 0;
            for (int i = 0; i < corpus.length; i++) {
                SweepSpec s = corpus[i];
                Entity entArg = (i % 2 == 0) ? probe : null;
                List<VoxelShape> entCols = (i % 4 == 0) ? sampleEntityCollider : List.of();
                if (entArg != null) {
                    entArg.setPos(
                        (s.entityBox().minX + s.entityBox().maxX) * 0.5,
                        s.entityBox().minY,
                        (s.entityBox().minZ + s.entityBox().maxZ) * 0.5
                    );
                }

                ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, true);
                Vec3 expEnt = Entity.collideBoundingBox(entArg, s.movement(), s.entityBox(), level, entCols);
                Vec3 expCtx = Entity.collideBoundingBox(
                    net.minecraft.world.phys.shapes.CollisionContext.empty(),
                    s.movement(),
                    s.entityBox(),
                    level,
                    entCols
                );

                ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
                Vec3 actEnt = Entity.collideBoundingBox(entArg, s.movement(), s.entityBox(), level, entCols);
                Vec3 actCtx = Entity.collideBoundingBox(
                    net.minecraft.world.phys.shapes.CollisionContext.empty(),
                    s.movement(),
                    s.entityBox(),
                    level,
                    entCols
                );

                assertZeroUlpVec(expEnt, actEnt, "e2eEntity i=" + i);
                assertZeroUlpVec(expCtx, actCtx, "e2eContext i=" + i);
                verified += 2;
            }
            AnvilSpatialV2StatsSnapshot snap = SpatialV2Dispatcher.accumulatedStats();
            SpatialV2Dispatcher.setAccumulateStatsEnabled(false);
            if (snap.movementsEvaluated() < 300L) {
                throw new AssertionError("Expected AnvilBlockCollisionSweeper native dispatch >=300, got " + snap);
            }
            return verified;
        } finally {
            SpatialV2Dispatcher.setAccumulateStatsEnabled(false);
            ParityOracle.restoreBlocks(level, extraSaved);
        }
    }

    private static long verifyLiveEntityObstacleCourseReplay(ServerLevel level, BlockPos center) {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, true);
        long[] vanillaTrace = runObstacleCourseEntitySimulation(level, center);

        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);
        long[] nativeTrace = runObstacleCourseEntitySimulation(level, center);

        if (vanillaTrace.length != nativeTrace.length) {
            throw new AssertionError("Replay trace length mismatch: " + vanillaTrace.length + " vs " + nativeTrace.length);
        }
        for (int i = 0; i < vanillaTrace.length; i++) {
            if (vanillaTrace[i] != nativeTrace[i]) {
                throw new AssertionError(
                    "Live ServerLevel entity obstacle course 0 ULP mismatch at entry " + i
                        + ": vanilla=0x" + Long.toHexString(vanillaTrace[i])
                        + " vs native=0x" + Long.toHexString(nativeTrace[i])
                );
            }
        }
        return vanillaTrace.length / 6L;
    }

    private static long[] runObstacleCourseEntitySimulation(ServerLevel level, BlockPos center) {
        List<Entity> cohort = new ArrayList<>(24);
        int entityCount = 24;
        int ticks = 28;
        long[] trace = new long[entityCount * ticks * 6];
        int cursor = 0;

        try {
            for (int i = 0; i < entityCount; i++) {
                int gx = (i % 6) - 3;
                int gz = (i / 6) - 2;
                double sx = center.getX() + gx * 1.75 + 0.5;
                double sy = center.getY() + 2.25;
                double sz = center.getZ() + gz * 1.75 + 0.5;

                Entity e;
                if (i % 2 == 0) {
                    ArmorStand stand = EntityTypes.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND);
                    if (stand == null) {
                        throw new IllegalStateException("Failed creating ArmorStand");
                    }
                    stand.setPos(sx, sy, sz);
                    e = stand;
                } else {
                    ItemEntity item = new ItemEntity(level, sx, sy, sz, new ItemStack(Items.DIAMOND));
                    item.setPickUpDelay(32767);
                    item.setDeltaMovement(Vec3.ZERO);
                    e = item;
                }
                level.addFreshEntity(e);
                cohort.add(e);
            }
            level.getEntityManager().tick();

            for (int t = 0; t < ticks; t++) {
                for (int i = 0; i < cohort.size(); i++) {
                    Entity e = cohort.get(i);
                    double angle = (i * 0.65) + (t * 0.23);
                    double vx = Math.cos(angle) * 0.42;
                    double vy = (t % 7 == 0) ? 0.36 : -0.22;
                    double vz = Math.sin(angle) * 0.42;
                    e.move(MoverType.SELF, new Vec3(vx, vy, vz));

                    AABB bb = e.getBoundingBox();
                    trace[cursor++] = Double.doubleToRawLongBits(bb.minX);
                    trace[cursor++] = Double.doubleToRawLongBits(bb.minY);
                    trace[cursor++] = Double.doubleToRawLongBits(bb.minZ);
                    trace[cursor++] = Double.doubleToRawLongBits(bb.maxX);
                    trace[cursor++] = Double.doubleToRawLongBits(bb.maxY);
                    trace[cursor++] = Double.doubleToRawLongBits(bb.maxZ);
                }
            }
            return trace;
        } finally {
            discardAll(level, cohort);
        }
    }

    private static void verifyNegativeFaultControls(AnvilCollisionAccess collideAccess) {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, false);

        List<VoxelShape> singleBlock = List.of(Shapes.block().move(1.0, 0.0, 0.0));
        AABB grazeBox = new AABB(0.0, 1.0 - 0.5E-7, 0.0, 0.5, 2.0, 0.5);
        Vec3 xMove = new Vec3(1.0, 0.0, 0.0);

        Vec3 cleanGraze = collideAccess.anvilCollideWithShapes(xMove, grazeBox, singleBlock);
        assertZeroUlp(1.0, cleanGraze.x, "cleanGraze.x");

        SpatialV2Dispatcher.setFaultMode(SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_IGNORE_EPSILON);
        Vec3 faultEps = collideAccess.anvilCollideWithShapes(xMove, grazeBox, singleBlock);
        if (Double.doubleToRawLongBits(faultEps.x) == Double.doubleToRawLongBits(cleanGraze.x)) {
            throw new AssertionError("ANVIL_SPATIAL_V2_FAULT_IGNORE_EPSILON failed to trip boundary grazing parity");
        }
        assertZeroUlp(0.5, faultEps.x, "faultEps.x");

        SpatialV2Dispatcher.setFaultMode(SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_NONE);
        List<VoxelShape> cornerPillar = List.of(Shapes.block().move(1.0, 0.0, 1.0));
        AABB entityBox = new AABB(0.2, 0.0, 0.2, 0.8, 1.8, 0.8);
        Vec3 diagMove = new Vec3(0.4, 0.0, 0.5);

        Vec3 cleanDiag = collideAccess.anvilCollideWithShapes(diagMove, entityBox, cornerPillar);
        SpatialV2Dispatcher.setFaultMode(SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_SWAP_XZ_ORDER);
        Vec3 faultDiag = collideAccess.anvilCollideWithShapes(diagMove, entityBox, cornerPillar);
        if (Double.doubleToRawLongBits(faultDiag.x) == Double.doubleToRawLongBits(cleanDiag.x)
            || Double.doubleToRawLongBits(faultDiag.z) == Double.doubleToRawLongBits(cleanDiag.z)) {
            throw new AssertionError("ANVIL_SPATIAL_V2_FAULT_SWAP_XZ_ORDER failed to trip diagonal corner sweep parity");
        }

        SpatialV2Dispatcher.setFaultMode(SpatialV2Layouts.ANVIL_SPATIAL_V2_FAULT_NONE);
        Vec3 recoveredDiag = collideAccess.anvilCollideWithShapes(diagMove, entityBox, cornerPillar);
        assertZeroUlpVec(cleanDiag, recoveredDiag, "faultResetRecovery");
    }

    private static SweepSpec[] buildBenchmarkSweepCorpus(
        ServerLevel level,
        BlockPos center,
        int count,
        boolean requireExteriorStart
    ) {
        SweepSpec[] specs = new SweepSpec[count];
        Random rng = new Random(requireExteriorStart ? 0x2604_5A72_BEEFL : 0x2604_5A72_CAFEL);

        int filled = 0;
        int attempts = 0;
        int maxAttempts = count * 40;
        while (filled < count && attempts < maxAttempts) {
            attempts++;
            double x = center.getX() + (rng.nextDouble() - 0.5) * 18.0;
            double y = center.getY() + (requireExteriorStart ? 2.05 : 1.01) + rng.nextDouble() * 1.35;
            double z = center.getZ() + (rng.nextDouble() - 0.5) * 18.0;
            double hw = 0.25 + rng.nextDouble() * 0.2;
            double hh = 0.8 + rng.nextDouble() * 0.9;
            AABB box = new AABB(x - hw, y, z - hw, x + hw, y + hh, z + hw);
            if (requireExteriorStart && !level.noCollision(box)) {
                continue;
            }

            double dx = (rng.nextDouble() - 0.5) * 2.6;
            double dy = requireExteriorStart ? (-1.45 - rng.nextDouble() * 0.85) : (-0.75 + rng.nextDouble() * 1.1);
            double dz = (rng.nextDouble() - 0.5) * 2.6;
            if (Math.abs(dx) < 0.08) dx = Math.copySign(0.45, dx == 0.0 ? 1.0 : dx);
            if (Math.abs(dz) < 0.08) dz = Math.copySign(0.55, dz == 0.0 ? -1.0 : dz);
            Vec3 mv = new Vec3(dx, dy, dz);

            ImmutableList.Builder<VoxelShape> builder = ImmutableList.builder();
            for (VoxelShape s : level.getBlockCollisions(null, box.expandTowards(mv))) {
                builder.add(s);
            }
            List<VoxelShape> colliders = builder.build();
            if (colliders.size() >= 5) {
                specs[filled++] = new SweepSpec(mv, box, colliders);
            }
        }

        if (filled < count) {
            throw new IllegalStateException("Collected insufficient non-trivial collider neighborhoods: " + filled);
        }
        return specs;
    }

    private static SweepPassResult executeCollideWithShapesPass(AnvilCollisionAccess access, SweepSpec[] specs) {
        long hash = 0x9E37_79B9_7F4A_7C15L;
        long comps = 0L;
        for (int i = 0; i < specs.length; i++) {
            SweepSpec s = specs[i];
            Vec3 out = access.anvilCollideWithShapes(s.movement(), s.entityBox(), s.colliders());
            hash = mix64(hash ^ Double.doubleToRawLongBits(out.x));
            hash = mix64(hash ^ Double.doubleToRawLongBits(out.y));
            hash = mix64(hash ^ Double.doubleToRawLongBits(out.z));
            comps += 3L;
        }
        return new SweepPassResult(hash, comps);
    }

    private static SweepPassResult executeEndToEndCollideBoundingBoxPass(
        ServerLevel level,
        SweepSpec[] specs,
        int limit
    ) {
        long hash = 0x9E37_79B9_7F4A_7C15L;
        long comps = 0L;
        int n = Math.min(limit, specs.length);
        for (int i = 0; i < n; i++) {
            SweepSpec s = specs[i];
            Vec3 out = Entity.collideBoundingBox((Entity) null, s.movement(), s.entityBox(), level, List.of());
            hash = mix64(hash ^ Double.doubleToRawLongBits(out.x));
            hash = mix64(hash ^ Double.doubleToRawLongBits(out.y));
            hash = mix64(hash ^ Double.doubleToRawLongBits(out.z));
            comps += 3L;
        }
        return new SweepPassResult(hash, comps);
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58_476D_1CE4_E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D0_49BB_1331_11EBL;
        return z ^ (z >>> 31);
    }

    private static void buildComplexObstacleCourse(
        ServerLevel level,
        BlockPos center,
        int halfExtent,
        List<ParityOracle.SavedBlock> savedOut
    ) {
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState bottomSlab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
        BlockState topSlab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
        BlockState cauldron = Blocks.CAULDRON.defaultBlockState();
        BlockState hopper = Blocks.HOPPER.defaultBlockState();

        BlockState fenceCross = Blocks.OAK_FENCE.defaultBlockState()
            .setValue(CrossCollisionBlock.NORTH, Boolean.TRUE)
            .setValue(CrossCollisionBlock.EAST, Boolean.TRUE);
        BlockState wallCorner = Blocks.COBBLESTONE_WALL.defaultBlockState()
            .setValue(WallBlock.UP, Boolean.TRUE)
            .setValue(WallBlock.SOUTH, WallSide.LOW)
            .setValue(WallBlock.WEST, WallSide.LOW);

        Direction[] horizontals = new Direction[]{Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
        StairsShape[] stairShapes = new StairsShape[]{
            StairsShape.STRAIGHT,
            StairsShape.INNER_LEFT,
            StairsShape.OUTER_RIGHT
        };

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int yBase = center.getY();

        for (int dx = -halfExtent; dx <= halfExtent; dx++) {
            for (int dz = -halfExtent; dz <= halfExtent; dz++) {
                boolean border = Math.abs(dx) == halfExtent || Math.abs(dz) == halfExtent;

                setTrackedBlock(level, cursor.set(center.getX() + dx, yBase, center.getZ() + dz), stone, savedOut);

                for (int dy = 1; dy <= 5; dy++) {
                    BlockState target = border ? stone : air;
                    if (!border && dy == 1) {
                        int pat = Math.floorMod(dx * 7 + dz * 13, 11);
                        target = switch (pat) {
                            case 0, 1, 2 -> Blocks.OAK_STAIRS.defaultBlockState()
                                .setValue(StairBlock.FACING, horizontals[Math.floorMod(dx + dz, 4)])
                                .setValue(StairBlock.HALF, Half.BOTTOM)
                                .setValue(StairBlock.SHAPE, stairShapes[Math.floorMod(dx * 3 + dz, 3)]);
                            case 3 -> bottomSlab;
                            case 4 -> topSlab;
                            case 5 -> fenceCross;
                            case 6 -> wallCorner;
                            case 7 -> cauldron;
                            case 8 -> hopper;
                            default -> air;
                        };
                    } else if (!border && dy == 2 && Math.floorMod(dx * 5 + dz * 11, 9) == 0) {
                        target = Blocks.OAK_STAIRS.defaultBlockState()
                            .setValue(StairBlock.FACING, horizontals[Math.floorMod(dx, 4)])
                            .setValue(StairBlock.HALF, Half.TOP)
                            .setValue(StairBlock.SHAPE, StairsShape.STRAIGHT);
                    }
                    setTrackedBlock(level, cursor.set(center.getX() + dx, yBase + dy, center.getZ() + dz), target, savedOut);
                }
            }
        }
    }

    private static void setTrackedBlock(
        ServerLevel level,
        BlockPos pos,
        BlockState next,
        List<ParityOracle.SavedBlock> savedOut
    ) {
        BlockPos imm = pos.immutable();
        savedOut.add(new ParityOracle.SavedBlock(imm, level.getBlockState(imm)));
        level.setBlock(imm, next, 2);
    }

    private static void discardAll(ServerLevel level, List<Entity> entities) {
        for (Entity e : entities) {
            if (e != null && !e.isRemoved()) {
                e.discard();
            }
        }
        entities.clear();
        level.getEntityManager().tick();
    }

    private static void assertZeroUlp(double expected, double actual, String label) {
        long eb = Double.doubleToRawLongBits(expected);
        long ab = Double.doubleToRawLongBits(actual);
        if (eb != ab) {
            throw new AssertionError(
                "0 ULP violation on " + label + ": expected=" + expected + " (0x" + Long.toHexString(eb)
                    + ") vs actual=" + actual + " (0x" + Long.toHexString(ab) + ")"
            );
        }
    }

    private static void assertZeroUlpVec(Vec3 expected, Vec3 actual, String label) {
        assertZeroUlp(expected.x, actual.x, label + ".x");
        assertZeroUlp(expected.y, actual.y, label + ".y");
        assertZeroUlp(expected.z, actual.z, label + ".z");
    }

    private static String formatBenchmarkJson(
        String loader,
        int sweepsPerPass,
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
        int e2eSweepsPerPass,
        double e2eJavaMedianMs,
        double e2eJavaMinMs,
        double e2eJavaMaxMs,
        double e2eNativeMedianMs,
        double e2eNativeMinMs,
        double e2eNativeMaxMs,
        double e2eSpeedupRatio,
        AnvilSpatialV2StatsSnapshot stats
    ) {
        return String.format(
            Locale.ROOT,
            """
            {
              "slice": "spatialv2",
              "loader": "%s",
              "sweeps_per_pass": %d,
              "measured_pairs": %d,
              "error_count": %d,
              "checksum_matched": %s,
              "fallback_java_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
              "active_native_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
              "speedup_ratio": %.3f,
              "end_to_end_collide_bounding_box_ms": {
                "sweeps_per_pass": %d,
                "fallback_java_median": %.3f,
                "fallback_java_min": %.3f,
                "fallback_java_max": %.3f,
                "active_native_median": %.3f,
                "active_native_min": %.3f,
                "active_native_max": %.3f,
                "speedup_ratio": %.3f
              },
              "work_counters": {
                "movements_evaluated": %d,
                "axis_sweeps_evaluated": %d,
                "shapes_visited": %d,
                "boxes_tested": %d,
                "simd_vectors_evaluated": %d,
                "active_simd_level": %d
              }
            }
            """,
            loader,
            sweepsPerPass,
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
            e2eSweepsPerPass,
            e2eJavaMedianMs,
            e2eJavaMinMs,
            e2eJavaMaxMs,
            e2eNativeMedianMs,
            e2eNativeMinMs,
            e2eNativeMaxMs,
            e2eSpeedupRatio,
            stats.movementsEvaluated(),
            stats.axisSweepsEvaluated(),
            stats.shapesVisited(),
            stats.boxesTested(),
            stats.simdVectorsEvaluated(),
            stats.activeSimdLevel()
        );
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }
}
