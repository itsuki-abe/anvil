package dev.itsuki.anvil.harness;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.spatial.AnvilLevelAccess;
import dev.itsuki.anvil.spatial.AnvilTrackedStorage;
import dev.itsuki.anvil.spatial.AnvilWorldBridge;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Continuation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ParityOracle {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilParityOracle");

    public record ParityVerdict(
        boolean passed,
        long queriesVerified,
        long intersectionsVerified,
        String vanillaReplaySha256,
        String nativeReplaySha256,
        String diagnostic
    ) {
        public static ParityVerdict ok(
            long queriesVerified,
            long intersectionsVerified,
            String digest
        ) {
            return new ParityVerdict(true, queriesVerified, intersectionsVerified, digest, digest, "0 diff");
        }

        public static ParityVerdict fail(
            long queriesVerified,
            long intersectionsVerified,
            String vanillaSha,
            String nativeSha,
            String diagnostic
        ) {
            return new ParityVerdict(false, queriesVerified, intersectionsVerified, vanillaSha, nativeSha, diagnostic);
        }
    }

    public record SavedBlock(BlockPos pos, BlockState state) {}

    private ParityOracle() {}

    public static ParityVerdict evaluateWorkloadCount(long queriesExecuted, long intersectionsEmitted, String detail) {
        if (queriesExecuted <= 0L) {
            return ParityVerdict.fail(0L, 0L, "", "", "refused empty workload: 0 spatial queries executed");
        }
        return ParityVerdict.ok(queriesExecuted, intersectionsEmitted, detail);
    }

    public static ParityVerdict runLiveShadowAndReplaySuite(ServerLevel level, BlockPos anchor) {
        ModuleRegistry.global().setForceFallbackOverride(false);
        ModuleRegistry.global().setQueryDispatchFallbackOverride(false);
        if (!ModuleRegistry.global().isEntitySpatialNativeActive()) {
            return ParityVerdict.fail(0L, 0L, "", "", "ENTITY_SPATIAL is not in ACTIVE_NATIVE state");
        }

        AnvilTrackedStorage storage = ((AnvilLevelAccess) level).anvilGetTrackedStorage();
        if (storage == null) {
            return ParityVerdict.fail(0L, 0L, "", "", "EntitySectionStorage Mixin hook absent");
        }
        AnvilWorldBridge bridge = storage.anvilEnsureBridge();
        if (bridge == null) {
            return ParityVerdict.fail(0L, 0L, "", "", "AnvilWorldBridge failed to initialize");
        }

        LongSet newlyForced = acquireForcedChunks(level, anchor, 2);
        try {
            ParityVerdict shadowVerdict = runShadowQueryVerification(
                level,
                storage,
                bridge,
                anchor,
                AnvilLayouts.ANVIL_FAULT_NONE,
                true
            );
            if (!shadowVerdict.passed()) {
                return shadowVerdict;
            }

            verifyMidQueryMutationAndBoundaryContracts(level, storage, anchor);

            String vanillaDigest;
            String nativeDigest;
            try {
                ModuleRegistry.global().setForceFallbackOverride(true);
                vanillaDigest = runDeterministicPhysicsReplay(level, anchor, 0x2604_A471_1111L);

                ModuleRegistry.global().setForceFallbackOverride(false);
                storage.anvilEnsureBridge();
                nativeDigest = runDeterministicPhysicsReplay(level, anchor, 0x2604_A471_1111L);
            } finally {
                ModuleRegistry.global().setForceFallbackOverride(false);
                storage.anvilEnsureBridge();
            }

            if (!vanillaDigest.equals(nativeDigest)) {
                return ParityVerdict.fail(
                    shadowVerdict.queriesVerified(),
                    shadowVerdict.intersectionsVerified(),
                    vanillaDigest,
                    nativeDigest,
                    "REPLAY_PARITY SHA-256 mismatch: vanilla=" + vanillaDigest + " native=" + nativeDigest
                );
            }

            LOGGER.info(
                "ParityOracle PASS: queries={}, hits={}, replay_sha256={}",
                shadowVerdict.queriesVerified(),
                shadowVerdict.intersectionsVerified(),
                nativeDigest
            );
            return new ParityVerdict(
                true,
                shadowVerdict.queriesVerified(),
                shadowVerdict.intersectionsVerified(),
                vanillaDigest,
                nativeDigest,
                "0 diff across SHADOW_PARITY, live ServerLevel.tick, boundary contracts, and REPLAY_PARITY"
            );
        } finally {
            releaseForcedChunks(level, newlyForced);
        }
    }

    public static void runNegativeFaultControlsSuite(ServerLevel level, BlockPos anchor) {
        ParityVerdict emptyVerdict = evaluateWorkloadCount(0L, 0L, "");
        if (emptyVerdict.passed() || !emptyVerdict.diagnostic().contains("0 spatial queries")) {
            throw new AssertionError("Empty-work control failed to refuse 0-query input: " + emptyVerdict);
        }

        AnvilTrackedStorage storage = ((AnvilLevelAccess) level).anvilGetTrackedStorage();
        AnvilWorldBridge bridge = storage.anvilEnsureBridge();
        if (bridge == null) {
            throw new AssertionError("AnvilWorldBridge unavailable for negative controls");
        }

        LongSet newlyForced = acquireForcedChunks(level, anchor, 2);
        try {
            int[] faultModes = {
                AnvilLayouts.ANVIL_FAULT_INCLUSIVE_MAX_X,
                AnvilLayouts.ANVIL_FAULT_REVERSE_SECTION_ORDER,
                AnvilLayouts.ANVIL_FAULT_SKIP_SCALAR_TAIL
            };
            String[] faultNames = {
                "INCLUSIVE_MAX_X",
                "REVERSE_SECTION_ORDER",
                "SKIP_SCALAR_TAIL"
            };

            for (int i = 0; i < faultModes.length; i++) {
                int mode = faultModes[i];
                String name = faultNames[i];
                ParityVerdict verdict = runShadowQueryVerification(level, storage, bridge, anchor, mode, false);
                if (bridge.faultMode() != AnvilLayouts.ANVIL_FAULT_NONE) {
                    throw new AssertionError("Fault mode was not restored to ANVIL_FAULT_NONE after " + name);
                }
                if (verdict.passed()) {
                    throw new AssertionError("Negative fault control " + name + " was NOT detected by ParityOracle!");
                }
                LOGGER.info("ParityOracle negative control {} detected mismatch as expected: {}", name, verdict.diagnostic());
            }

            ParityVerdict postRecovery = runShadowQueryVerification(
                level,
                storage,
                bridge,
                anchor,
                AnvilLayouts.ANVIL_FAULT_NONE,
                false
            );
            if (!postRecovery.passed()) {
                throw new AssertionError("Post-fault recovery check failed: " + postRecovery.diagnostic());
            }
        } finally {
            releaseForcedChunks(level, newlyForced);
        }
    }

    private static void verifyMidQueryMutationAndBoundaryContracts(
        ServerLevel level,
        AnvilTrackedStorage storage,
        BlockPos anchor
    ) {
        List<Integer> vanilla1A = runMidQuerySlotReuseScenario(level, storage, anchor, true);
        List<Integer> native1A = runMidQuerySlotReuseScenario(level, storage, anchor, false);
        if (!vanilla1A.equals(native1A) || vanilla1A.size() != 1) {
            throw new AssertionError("Mid-query slot-reuse parity mismatch: vanilla=" + vanilla1A + " native=" + native1A);
        }

        List<Integer> vanilla1B = runMidQueryMoveOutsideBoxScenario(level, storage, anchor, true);
        List<Integer> native1B = runMidQueryMoveOutsideBoxScenario(level, storage, anchor, false);
        if (!vanilla1B.equals(native1B) || vanilla1B.size() != 1) {
            throw new AssertionError("Mid-query move-outside-box parity mismatch: vanilla=" + vanilla1B + " native=" + native1B);
        }

        verifyInterfaceTypeTestAndOffThreadFallback(level, anchor);
    }

    private static List<Integer> runMidQuerySlotReuseScenario(
        ServerLevel level,
        AnvilTrackedStorage storage,
        BlockPos anchor,
        boolean fallbackJava
    ) {
        ModuleRegistry.global().setForceFallbackOverride(fallbackJava);
        if (!fallbackJava) {
            storage.anvilEnsureBridge();
        }
        List<Entity> cleanup = new ArrayList<>();
        try {
            double y = anchor.getY() + 2.0;
            double z = anchor.getZ() + 2.5;
            ArmorStand entityA = new ArmorStand(level, anchor.getX() + 2.5, y, z);
            ArmorStand entityB = new ArmorStand(level, anchor.getX() + 18.5, y, z);
            entityA.setNoGravity(true);
            entityB.setNoGravity(true);
            level.addFreshEntity(entityA);
            level.addFreshEntity(entityB);
            cleanup.add(entityA);
            cleanup.add(entityB);
            level.getEntityManager().tick();

            AABB queryBox = new AABB(anchor.getX(), y - 1.0, z - 2.0, anchor.getX() + 24.0, y + 3.0, z + 2.0);
            List<Integer> visitedOrder = new ArrayList<>();
            level.getEntities((Entity) null, queryBox, e -> {
                if (e == entityA) {
                    visitedOrder.add(1);
                    entityB.discard();
                    ArmorStand farSpawn = new ArmorStand(level, anchor.getX() + 512.5, y, z);
                    farSpawn.setNoGravity(true);
                    level.addFreshEntity(farSpawn);
                    cleanup.add(farSpawn);
                    return true;
                }
                if (e == entityB) {
                    visitedOrder.add(2);
                    return true;
                }
                if (cleanup.contains(e)) {
                    visitedOrder.add(3);
                    return true;
                }
                return false;
            });
            return visitedOrder;
        } finally {
            for (Entity e : cleanup) {
                if (!e.isRemoved()) {
                    e.discard();
                }
            }
            level.getEntityManager().tick();
            ModuleRegistry.global().setForceFallbackOverride(false);
            storage.anvilEnsureBridge();
        }
    }

    private static List<Integer> runMidQueryMoveOutsideBoxScenario(
        ServerLevel level,
        AnvilTrackedStorage storage,
        BlockPos anchor,
        boolean fallbackJava
    ) {
        ModuleRegistry.global().setForceFallbackOverride(fallbackJava);
        if (!fallbackJava) {
            storage.anvilEnsureBridge();
        }
        List<Entity> cleanup = new ArrayList<>();
        try {
            double y = anchor.getY() + 2.0;
            double z = anchor.getZ() + 2.5;
            ArmorStand entityA = new ArmorStand(level, anchor.getX() + 2.5, y, z);
            ArmorStand entityB = new ArmorStand(level, anchor.getX() + 18.5, y, z);
            entityA.setNoGravity(true);
            entityB.setNoGravity(true);
            level.addFreshEntity(entityA);
            level.addFreshEntity(entityB);
            cleanup.add(entityA);
            cleanup.add(entityB);
            level.getEntityManager().tick();

            AABB queryBox = new AABB(anchor.getX(), y - 1.0, z - 2.0, anchor.getX() + 24.0, y + 3.0, z + 2.0);
            List<Integer> visitedOrder = new ArrayList<>();
            level.getEntities((Entity) null, queryBox, e -> {
                if (e == entityA) {
                    visitedOrder.add(1);
                    entityB.setPos(anchor.getX() + 30.5, y, z);
                    return true;
                }
                if (e == entityB) {
                    visitedOrder.add(2);
                    return true;
                }
                return false;
            });
            return visitedOrder;
        } finally {
            for (Entity e : cleanup) {
                if (!e.isRemoved()) {
                    e.discard();
                }
            }
            level.getEntityManager().tick();
            ModuleRegistry.global().setForceFallbackOverride(false);
            storage.anvilEnsureBridge();
        }
    }

    private static void verifyInterfaceTypeTestAndOffThreadFallback(ServerLevel level, BlockPos anchor) {
        List<Entity> cleanup = new ArrayList<>();
        try {
            double x = anchor.getX() + 4.5;
            double y = anchor.getY() + 2.0;
            double z = anchor.getZ() + 4.5;
            var zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
            if (zombie != null) {
                zombie.setNoAi(true);
                zombie.setNoGravity(true);
                zombie.setPos(x, y, z);
                level.addFreshEntity(zombie);
                cleanup.add(zombie);
            }
            ArmorStand stand = new ArmorStand(level, x + 1.0, y, z);
            stand.setNoGravity(true);
            level.addFreshEntity(stand);
            cleanup.add(stand);
            level.getEntityManager().tick();

            @SuppressWarnings("unchecked")
            Class<? extends Entity> rawEnemyClass = (Class<? extends Entity>) (Class<?>) Enemy.class;
            EntityTypeTest<Entity, Entity> enemyTest = new EntityTypeTest<>() {
                @Override
                public Entity tryCast(Entity entity) {
                    return entity instanceof Enemy ? entity : null;
                }

                @Override
                public Class<? extends Entity> getBaseClass() {
                    return rawEnemyClass;
                }
            };

            AABB box = new AABB(x - 3.0, y - 2.0, z - 3.0, x + 4.0, y + 4.0, z + 3.0);
            boolean threwIllegalArg = false;
            try {
                level.getEntities(enemyTest, box, e -> true);
            } catch (IllegalArgumentException expected) {
                threwIllegalArg = true;
            }
            if (!threwIllegalArg) {
                throw new AssertionError("Expected IllegalArgumentException for interface Enemy EntityTypeTest");
            }

            List<Entity> ownerHits = level.getEntities((Entity) null, box, e -> cleanup.contains(e));
            AtomicReference<List<Entity>> workerHits = new AtomicReference<>();
            AtomicReference<Throwable> workerErr = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    workerHits.set(level.getEntities((Entity) null, box, e -> cleanup.contains(e)));
                } catch (Throwable t) {
                    workerErr.set(t);
                }
            }, "anvil-gametest-offthread-reader");
            worker.start();
            worker.join();

            if (workerErr.get() != null) {
                throw new AssertionError("Off-thread getEntities threw exception", workerErr.get());
            }
            if (!ownerHits.equals(workerHits.get())) {
                throw new AssertionError("Off-thread Vanilla fallback mismatch: owner=" + ownerHits + " worker=" + workerHits.get());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        } finally {
            for (Entity e : cleanup) {
                if (!e.isRemoved()) {
                    e.discard();
                }
            }
            level.getEntityManager().tick();
        }
    }

    private static ParityVerdict runShadowQueryVerification(
        ServerLevel level,
        AnvilTrackedStorage storage,
        AnvilWorldBridge bridge,
        BlockPos anchor,
        int injectedFaultMode,
        boolean runLiveServerTicks
    ) {
        List<Entity> spawned = new ArrayList<>();
        List<SavedBlock> savedBlocks = new ArrayList<>();
        AtomicLong observedQueries = new AtomicLong(0L);
        AtomicLong observedHits = new AtomicLong(0L);
        AtomicReference<String> firstMismatch = new AtomicReference<>(null);

        try {
            if (runLiveServerTicks) {
                buildWalledStonePen(level, anchor, 24, 6, savedBlocks);
            }
            spawnDiverseCrossSectionScene(level, anchor, spawned, 0xBEEF_2604_77L, runLiveServerTicks);

            double ty = anchor.getY() + 2.0;
            double tz = anchor.getZ() + 4.5;
            Entity touchingTarget = new ArmorStand(level, anchor.getX() + 4.3, ty, tz);
            touchingTarget.setNoGravity(true);
            level.addFreshEntity(touchingTarget);
            spawned.add(touchingTarget);
            level.getEntityManager().tick();
            double exactMinX = touchingTarget.getBoundingBox().minX;

            bridge.setFaultMode(injectedFaultMode);
            bridge.setShadowObserver((queryBox, typeTest, nativeHits, stats) -> {
                observedQueries.incrementAndGet();
                observedHits.addAndGet(nativeHits.size());
                if (firstMismatch.get() != null) {
                    return;
                }
                List<Entity> vanillaHits = storage.anvilQueryVanillaReference(typeTest, queryBox);
                String diff = diffEntityLists(queryBox, typeTest, vanillaHits, nativeHits);
                if (diff != null) {
                    firstMismatch.compareAndSet(null, diff);
                }
            });

            level.getEntities(
                (Entity) null,
                new AABB(exactMinX - 3.0, ty - 1.0, tz - 2.0, exactMinX, ty + 3.0, tz + 2.0),
                e -> true
            );

            if (runLiveServerTicks) {
                for (int tick = 0; tick < 5; tick++) {
                    level.resetEmptyTime();
                    level.tick(() -> true);
                }
            }

            Random rng = new Random(0x515D_2604L);
            for (int step = 0; step < 10; step++) {
                for (Entity e : spawned) {
                    if (e.isRemoved()) {
                        continue;
                    }
                    double dx = (rng.nextDouble() - 0.5) * 3.5;
                    double dy = (rng.nextDouble() - 0.5) * 1.5;
                    double dz = (rng.nextDouble() - 0.5) * 3.5;
                    e.move(MoverType.SELF, new Vec3(dx, dy, dz));
                }

                if (step == 4 && spawned.size() > 10) {
                    spawned.get(3).discard();
                    spawned.get(8).discard();
                    ArmorStand replacement = new ArmorStand(
                        level,
                        anchor.getX() - 6.5,
                        -10.0,
                        anchor.getZ() - 6.5
                    );
                    replacement.setNoGravity(true);
                    level.addFreshEntity(replacement);
                    spawned.add(replacement);
                }

                for (int q = 0; q < 16; q++) {
                    double cx = anchor.getX() + (rng.nextDouble() - 0.5) * 36.0;
                    double cy = (q % 4 == 0) ? -10.0 : (anchor.getY() + (rng.nextDouble() - 0.5) * 20.0);
                    double cz = anchor.getZ() + (rng.nextDouble() - 0.5) * 36.0;
                    double r = 4.0 + rng.nextDouble() * 16.0;
                    AABB box = new AABB(cx - r, cy - r, cz - r, cx + r, cy + r, cz + r);

                    switch (q % 5) {
                        case 0 -> level.getEntities((Entity) null, box, e -> true);
                        case 1 -> level.getEntities(EntityTypeTest.forClass(LivingEntity.class), box, e -> true);
                        case 2 -> level.getEntities(EntityTypeTest.forClass(Mob.class), box, e -> true);
                        case 3 -> level.getEntities(EntityTypeTest.forClass(ItemEntity.class), box, e -> true);
                        default -> {
                            List<ArmorStand> capped = new ArrayList<>();
                            level.getEntities(EntityTypeTest.forClass(ArmorStand.class), box, e -> true, capped, 2);
                        }
                    }
                }
            }

            level.getEntities((Entity) null, new AABB(Double.NaN, 0.0, 0.0, 1.0, 1.0, 1.0), e -> true);

            String mismatch = firstMismatch.get();
            if (mismatch != null) {
                return ParityVerdict.fail(observedQueries.get(), observedHits.get(), "", "", mismatch);
            }
            return evaluateWorkloadCount(observedQueries.get(), observedHits.get(), "shadow-ok");
        } finally {
            bridge.setShadowObserver(null);
            bridge.setFaultMode(AnvilLayouts.ANVIL_FAULT_NONE);
            for (Entity e : spawned) {
                if (!e.isRemoved()) {
                    e.discard();
                }
            }
            level.getEntityManager().tick();
            restoreBlocks(level, savedBlocks);
        }
    }

    private static String runDeterministicPhysicsReplay(ServerLevel level, BlockPos center, long seed) {
        List<Entity> actors = new ArrayList<>();
        List<SavedBlock> savedBlocks = new ArrayList<>();
        Random rng = new Random(seed);
        try {
            buildWalledStonePen(level, center, 24, 6, savedBlocks);
            spawnDiverseCrossSectionScene(level, center, actors, seed, false);
            level.getEntityManager().tick();

            for (int tick = 0; tick < 15; tick++) {
                for (Entity actor : actors) {
                    if (actor.isRemoved()) {
                        continue;
                    }
                    AABB neighborBox = actor.getBoundingBox().inflate(2.5, 1.5, 2.5);
                    List<Entity> neighbors = level.getEntities(actor, neighborBox, other -> !other.isRemoved());

                    double pushX = 0.0;
                    double pushZ = 0.0;
                    for (Entity other : neighbors) {
                        double dx = actor.getX() - other.getX();
                        double dz = actor.getZ() - other.getZ();
                        double distSq = dx * dx + dz * dz + 1.0e-4;
                        double inv = 0.08 / Math.sqrt(distSq);
                        pushX += dx * inv;
                        pushZ += dz * inv;
                    }

                    double vx = pushX + (rng.nextDouble() - 0.5) * 0.6;
                    double vy = actor.getY() > center.getY() + 1.0 ? -0.18 : (rng.nextDouble() - 0.5) * 0.2;
                    double vz = pushZ + (rng.nextDouble() - 0.5) * 0.6;
                    Vec3 motion = new Vec3(vx, vy, vz);
                    actor.setDeltaMovement(motion);
                    actor.move(MoverType.SELF, motion);
                }
            }
            return WorldTickDigest.sha256Entities(actors);
        } finally {
            for (Entity e : actors) {
                if (!e.isRemoved()) {
                    e.discard();
                }
            }
            level.getEntityManager().tick();
            restoreBlocks(level, savedBlocks);
        }
    }

    private static void spawnDiverseCrossSectionScene(
        ServerLevel level,
        BlockPos origin,
        List<Entity> outEntities,
        long seed,
        boolean enableRealAiAndGravity
    ) {
        Random rng = new Random(seed);
        int[][] sectionOffsets = {
            {-1, -1, -1},
            {-1, 0, 0},
            {0, 0, -1},
            {0, 0, 0},
            {0, 1, 0},
            {1, 0, 1}
        };
        int[] countsPerSection = {5, 7, 6, 9, 5, 7};

        for (int s = 0; s < sectionOffsets.length; s++) {
            int[] off = sectionOffsets[s];
            int count = countsPerSection[s];
            double baseX = origin.getX() + off[0] * 16.0;
            double baseY = (!enableRealAiAndGravity && off[1] < 0) ? -12.0 : (origin.getY() + Math.max(0, off[1]) * 4.0);
            double baseZ = origin.getZ() + off[2] * 16.0;

            for (int i = 0; i < count; i++) {
                double x = baseX + 2.0 + rng.nextDouble() * 10.0;
                double y = baseY + 1.0 + rng.nextDouble() * 3.0;
                double z = baseZ + 2.0 + rng.nextDouble() * 10.0;
                Entity e = createDiverseEntity(level, i, x, y, z, enableRealAiAndGravity);
                if (e != null) {
                    if (!enableRealAiAndGravity) {
                        e.setNoGravity(true);
                    }
                    level.addFreshEntity(e);
                    outEntities.add(e);
                }
            }
        }
    }

    public static Entity createDiverseEntity(
        ServerLevel level,
        int kindSelector,
        double x,
        double y,
        double z,
        boolean enableRealAiAndGravity
    ) {
        Entity entity = switch (Math.floorMod(kindSelector, 6)) {
            case 0 -> new ArmorStand(level, x, y, z);
            case 1 -> {
                ItemEntity item = new ItemEntity(level, x, y, z, new ItemStack(Items.IRON_SWORD));
                item.setNeverPickUp();
                item.setUnlimitedLifetime();
                yield item;
            }
            case 2 -> {
                var cow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
                if (cow != null) {
                    cow.setNoAi(!enableRealAiAndGravity);
                    cow.setPersistenceRequired();
                    cow.setPos(x, y, z);
                }
                yield cow;
            }
            case 3 -> {
                var pig = EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND);
                if (pig != null) {
                    pig.setNoAi(!enableRealAiAndGravity);
                    pig.setPersistenceRequired();
                    pig.setPos(x, y, z);
                }
                yield pig;
            }
            case 4 -> {
                var villager = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
                if (villager != null) {
                    villager.setNoAi(!enableRealAiAndGravity);
                    villager.setPersistenceRequired();
                    villager.setPos(x, y, z);
                }
                yield villager;
            }
            default -> {
                var cart = EntityTypes.MINECART.create(level, EntitySpawnReason.COMMAND);
                if (cart != null) {
                    cart.setPos(x, y, z);
                }
                yield cart;
            }
        };
        if (entity != null) {
            entity.setNoGravity(!enableRealAiAndGravity);
        }
        return entity;
    }

    public static void buildWalledStonePen(
        ServerLevel level,
        BlockPos center,
        int halfExtent,
        int wallHeight,
        List<SavedBlock> savedOut
    ) {
        int yFloor = center.getY() - 1;
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int dx = -halfExtent; dx <= halfExtent; dx++) {
            for (int dz = -halfExtent; dz <= halfExtent; dz++) {
                boolean border = (Math.abs(dx) == halfExtent || Math.abs(dz) == halfExtent);
                cursor.set(center.getX() + dx, yFloor, center.getZ() + dz);
                savedOut.add(new SavedBlock(cursor.immutable(), level.getBlockState(cursor)));
                level.setBlock(cursor, stone, 2);

                for (int dy = 1; dy <= wallHeight; dy++) {
                    cursor.set(center.getX() + dx, yFloor + dy, center.getZ() + dz);
                    savedOut.add(new SavedBlock(cursor.immutable(), level.getBlockState(cursor)));
                    level.setBlock(cursor, border ? stone : air, 2);
                }
            }
        }
    }

    public static void restoreBlocks(ServerLevel level, List<SavedBlock> savedBlocks) {
        for (int i = savedBlocks.size() - 1; i >= 0; i--) {
            SavedBlock sb = savedBlocks.get(i);
            level.setBlock(sb.pos(), sb.state(), 2);
        }
    }

    public static LongSet acquireForcedChunks(ServerLevel level, BlockPos center, int radius) {
        int cx0 = center.getX() >> 4;
        int cz0 = center.getZ() >> 4;
        LongSet preExisting = level.getForceLoadedChunks();
        LongSet newlyForced = new LongOpenHashSet();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int cx = cx0 + dx;
                int cz = cz0 + dz;
                level.getChunk(cx, cz);
                long packed = ChunkPos.pack(cx, cz);
                if (!preExisting.contains(packed)) {
                    level.setChunkForced(cx, cz, true);
                    newlyForced.add(packed);
                }
            }
        }
        level.resetEmptyTime();
        level.getChunkSource().tick(() -> true, true);
        level.waitForEntities(new ChunkPos(cx0, cz0), radius);
        level.getEntityManager().tick();
        return newlyForced;
    }

    public static void releaseForcedChunks(ServerLevel level, LongSet newlyForced) {
        LongIterator it = newlyForced.iterator();
        while (it.hasNext()) {
            long packed = it.nextLong();
            level.setChunkForced(ChunkPos.getX(packed), ChunkPos.getZ(packed), false);
        }
        level.getEntityManager().tick();
    }

    private static String diffEntityLists(
        AABB queryBox,
        EntityTypeTest<Entity, ?> typeTest,
        List<Entity> vanilla,
        List<Entity> nativeHits
    ) {
        String filterName = typeTest == null ? "ALL" : typeTest.getBaseClass().getSimpleName();
        if (vanilla.size() != nativeHits.size()) {
            return "count mismatch on query " + queryBox + " (filter=" + filterName + "): vanilla="
                + formatIds(vanilla) + " vs native=" + formatIds(nativeHits);
        }
        for (int i = 0; i < vanilla.size(); i++) {
            if (vanilla.get(i) != nativeHits.get(i)) {
                return "order mismatch at index " + i + " on query " + queryBox + " (filter=" + filterName
                    + "): vanilla=" + formatIds(vanilla) + " vs native=" + formatIds(nativeHits);
            }
        }
        return null;
    }

    private static String formatIds(List<Entity> list) {
        StringBuilder sb = new StringBuilder("[");
        int cap = Math.min(list.size(), 12);
        for (int i = 0; i < cap; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(list.get(i).getId());
        }
        if (list.size() > cap) {
            sb.append(",...(").append(list.size()).append(")");
        }
        return sb.append(']').toString();
    }
}
