package dev.itsuki.anvil.harness;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.spatial.AnvilLevelAccess;
import dev.itsuki.anvil.spatial.AnvilTrackedStorage;
import dev.itsuki.anvil.spatial.AnvilWorldBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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

    private ParityOracle() {}

    public static ParityVerdict evaluateWorkloadCount(long queriesExecuted, long intersectionsEmitted, String detail) {
        if (queriesExecuted <= 0L) {
            return ParityVerdict.fail(0L, 0L, "", "", "refused empty workload: 0 spatial queries executed");
        }
        return ParityVerdict.ok(queriesExecuted, intersectionsEmitted, detail);
    }

    public static ParityVerdict runLiveShadowAndReplaySuite(ServerLevel level, BlockPos anchor) {
        ModuleRegistry.global().setForceFallbackOverride(false);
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

        ensureChunksLoadedReadOnly(level, anchor, 2);

        ParityVerdict shadowVerdict = runShadowQueryVerification(
            level,
            storage,
            bridge,
            anchor,
            AnvilLayouts.ANVIL_FAULT_NONE
        );
        if (!shadowVerdict.passed()) {
            return shadowVerdict;
        }

        String vanillaDigest;
        String nativeDigest;
        try {
            ModuleRegistry.global().setForceFallbackOverride(true);
            vanillaDigest = runDeterministicSimulationReplay(level, anchor, 0x2604_A471_1111L);

            ModuleRegistry.global().setForceFallbackOverride(false);
            storage.anvilEnsureBridge();
            nativeDigest = runDeterministicSimulationReplay(level, anchor, 0x2604_A471_1111L);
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
            "0 diff across SHADOW_PARITY and REPLAY_PARITY"
        );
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

        ensureChunksLoadedReadOnly(level, anchor, 2);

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
            ParityVerdict verdict = runShadowQueryVerification(level, storage, bridge, anchor, mode);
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
            AnvilLayouts.ANVIL_FAULT_NONE
        );
        if (!postRecovery.passed()) {
            throw new AssertionError("Post-fault recovery check failed: " + postRecovery.diagnostic());
        }
    }

    private static ParityVerdict runShadowQueryVerification(
        ServerLevel level,
        AnvilTrackedStorage storage,
        AnvilWorldBridge bridge,
        BlockPos anchor,
        int injectedFaultMode
    ) {
        List<Entity> spawned = new ArrayList<>();
        AtomicLong observedQueries = new AtomicLong(0L);
        AtomicLong observedHits = new AtomicLong(0L);
        AtomicReference<String> firstMismatch = new AtomicReference<>(null);

        try {
            spawnDiverseCrossSectionScene(level, anchor, spawned, 0xBEEF_2604_77L);

            double ty = anchor.getY() + 2.0;
            double tz = anchor.getZ() + 4.5;
            Entity touchingTarget = new ArmorStand(level, anchor.getX() + 4.3, ty, tz);
            touchingTarget.setNoGravity(true);
            level.addFreshEntity(touchingTarget);
            spawned.add(touchingTarget);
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

            Random rng = new Random(0x515D_2604L);
            for (int step = 0; step < 12; step++) {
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
        }
    }

    private static String runDeterministicSimulationReplay(ServerLevel level, BlockPos center, long seed) {
        List<Entity> actors = new ArrayList<>();
        Random rng = new Random(seed);
        try {
            spawnDiverseCrossSectionScene(level, center, actors, seed);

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
                    double vy = (rng.nextDouble() - 0.5) * 0.25;
                    double vz = pushZ + (rng.nextDouble() - 0.5) * 0.6;
                    actor.setDeltaMovement(vx, vy, vz);
                    actor.setPos(actor.getX() + vx, actor.getY() + vy, actor.getZ() + vz);
                }
            }
            return WorldTickDigest.sha256Entities(actors);
        } finally {
            for (Entity e : actors) {
                if (!e.isRemoved()) {
                    e.discard();
                }
            }
        }
    }

    private static void spawnDiverseCrossSectionScene(
        ServerLevel level,
        BlockPos origin,
        List<Entity> outEntities,
        long seed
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
            double baseY = (off[1] < 0) ? -12.0 : (origin.getY() + off[1] * 16.0);
            double baseZ = origin.getZ() + off[2] * 16.0;

            for (int i = 0; i < count; i++) {
                double x = baseX + 2.0 + rng.nextDouble() * 10.0;
                double y = baseY + 1.0 + rng.nextDouble() * 6.0;
                double z = baseZ + 2.0 + rng.nextDouble() * 10.0;
                Entity e = createDiverseEntity(level, i, x, y, z);
                if (e != null) {
                    e.setNoGravity(true);
                    level.addFreshEntity(e);
                    outEntities.add(e);
                }
            }
        }
    }

    static Entity createDiverseEntity(ServerLevel level, int kindSelector, double x, double y, double z) {
        return switch (Math.floorMod(kindSelector, 6)) {
            case 0 -> new ArmorStand(level, x, y, z);
            case 1 -> new ItemEntity(level, x, y, z, new ItemStack(Items.IRON_INGOT));
            case 2 -> {
                var cow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
                if (cow != null) {
                    cow.setNoAi(true);
                    cow.setPos(x, y, z);
                }
                yield cow;
            }
            case 3 -> {
                var pig = EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND);
                if (pig != null) {
                    pig.setNoAi(true);
                    pig.setPos(x, y, z);
                }
                yield pig;
            }
            case 4 -> {
                var villager = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
                if (villager != null) {
                    villager.setNoAi(true);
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
    }

    public static void ensureChunksLoadedReadOnly(ServerLevel level, BlockPos center, int radius) {
        int cx0 = center.getX() >> 4;
        int cz0 = center.getZ() >> 4;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                level.getChunk(cx0 + dx, cz0 + dz);
            }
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
