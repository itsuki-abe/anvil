package dev.itsuki.anvil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.harness.ParityOracle;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.AnvilQueryStatsSnapshot;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import dev.itsuki.anvil.spatial.AnvilTrackedEntity;
import dev.itsuki.anvil.spatial.AnvilTrackedSection;
import dev.itsuki.anvil.spatial.AnvilWorldBridge;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.core.SectionPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Continuation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldBridgeAndOracleUnitTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }
    private static final Object UNSAFE;
    private static final Method ALLOCATE_INSTANCE;

    static {
        try {
            Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
            Field f = unsafeClass.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            UNSAFE = f.get(null);
            ALLOCATE_INSTANCE = unsafeClass.getMethod("allocateInstance", Class.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static <T> T allocateWithoutConstructor(Class<T> cls) {
        try {
            return cls.cast(ALLOCATE_INSTANCE.invoke(UNSAFE, cls));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class StubEntity extends Entity implements AnvilTrackedEntity {
        int testId;
        AnvilWorldBridge bridge;
        int slotId = -1;

        private StubEntity() {
            super(null, null);
        }

        static StubEntity create(int id, AABB box) {
            StubEntity e = allocateWithoutConstructor(StubEntity.class);
            e.testId = id;
            e.setBoundingBox(box);
            e.slotId = -1;
            return e;
        }

        @Override
        public AnvilWorldBridge anvilGetBridge() {
            return bridge;
        }

        @Override
        public int anvilGetSlotId() {
            return slotId;
        }

        @Override
        public void anvilAttach(AnvilWorldBridge bridge, int slotId) {
            this.bridge = bridge;
            this.slotId = slotId;
        }

        @Override
        public void anvilDetach(AnvilWorldBridge expectedBridge) {
            if (this.bridge == expectedBridge) {
                this.bridge = null;
                this.slotId = -1;
            }
        }

        @Override
        protected void defineSynchedData(SynchedEntityData.Builder builder) {}

        @Override
        public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
            return false;
        }

        @Override
        protected void readAdditionalSaveData(ValueInput input) {}

        @Override
        protected void addAdditionalSaveData(ValueOutput output) {}
    }

    private static final class StubEnemyEntity extends Entity implements AnvilTrackedEntity, Enemy {
        AnvilWorldBridge bridge;
        int slotId = -1;

        private StubEnemyEntity() {
            super(null, null);
        }

        static StubEnemyEntity create(AABB box) {
            StubEnemyEntity e = allocateWithoutConstructor(StubEnemyEntity.class);
            e.setBoundingBox(box);
            e.slotId = -1;
            return e;
        }

        @Override
        public AnvilWorldBridge anvilGetBridge() {
            return bridge;
        }

        @Override
        public int anvilGetSlotId() {
            return slotId;
        }

        @Override
        public void anvilAttach(AnvilWorldBridge bridge, int slotId) {
            this.bridge = bridge;
            this.slotId = slotId;
        }

        @Override
        public void anvilDetach(AnvilWorldBridge expectedBridge) {
            if (this.bridge == expectedBridge) {
                this.bridge = null;
                this.slotId = -1;
            }
        }

        @Override
        protected void defineSynchedData(SynchedEntityData.Builder builder) {}

        @Override
        public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
            return false;
        }

        @Override
        protected void readAdditionalSaveData(ValueInput input) {}

        @Override
        protected void addAdditionalSaveData(ValueOutput output) {}
    }

    private static final class StubSection extends EntitySection<Entity> implements AnvilTrackedSection {
        AnvilWorldBridge bridge;
        long sectionKey;

        StubSection(Visibility status) {
            super(Entity.class, status);
        }

        @Override
        public void anvilBindStorage(AnvilWorldBridge bridge, long sectionKey) {
            this.bridge = bridge;
            this.sectionKey = sectionKey;
        }
    }

    @Test
    void parityOracleRefusesEmptyWorkloadAndBridgeSignalsFallbackOnInfiniteBounds(@TempDir Path tempDir) {
        ParityOracle.ParityVerdict empty = ParityOracle.evaluateWorkloadCount(0L, 0L, "none");
        assertFalse(empty.passed());
        assertTrue(empty.diagnostic().contains("0 spatial queries"));

        NativeLoadResult loaded = NativeLoader.load(tempDir, WorldBridgeAndOracleUnitTest.class.getClassLoader());
        assertTrue(loaded.available());
        AnvilNative api = AnvilNative.bind(loaded.lookup());
        MemorySegment engine = api.createEngine(0L);
        long engineBaselineBytes = api.allocatedBytes(engine);
        try {
            AnvilWorldBridge bridge = new AnvilWorldBridge(api, engine);
            assertTrue(api.allocatedBytes(engine) > engineBaselineBytes);
            try {
                AABB infinite = new AABB(
                    Double.NEGATIVE_INFINITY,
                    Double.NEGATIVE_INFINITY,
                    Double.NEGATIVE_INFINITY,
                    Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY
                );
                assertEquals(
                    AnvilWorldBridge.QueryOutcome.FALLBACK_REQUIRED,
                    bridge.queryUntyped(infinite, e -> Continuation.CONTINUE)
                );

                AABB huge = new AABB(-1.0e20, 0.0, 0.0, 1.0e20, 16.0, 16.0);
                assertEquals(
                    AnvilWorldBridge.QueryOutcome.FALLBACK_REQUIRED,
                    bridge.queryUntyped(huge, e -> Continuation.CONTINUE)
                );

                AABB nanBox = new AABB(Double.NaN, 0.0, 0.0, 1.0, 1.0, 1.0);
                assertEquals(
                    AnvilWorldBridge.QueryOutcome.COMPLETED,
                    bridge.queryUntyped(nanBox, e -> Continuation.CONTINUE)
                );
            } finally {
                bridge.close();
                bridge.close();
                assertTrue(bridge.isClosed());
            }
            assertEquals(engineBaselineBytes, api.allocatedBytes(engine));
        } finally {
            api.destroyEngine(engine);
        }
    }

    @Test
    void resyncFromVanillaSectionsClearsGhostBucketsStaleDirtyBitsAndLeakedNativeBytes(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, WorldBridgeAndOracleUnitTest.class.getClassLoader());
        assertTrue(loaded.available());
        AnvilNative api = AnvilNative.bind(loaded.lookup());
        MemorySegment engine = api.createEngine(0L);
        try (AnvilWorldBridge bridge = new AnvilWorldBridge(api, engine)) {
            long emptyWorldBytes = api.allocatedBytes(engine);

            long ghostKey = SectionPos.asLong(10, 4, 10);
            long keptKey = SectionPos.asLong(0, 4, 0);
            StubSection ghostSec = new StubSection(Visibility.TICKING);
            StubSection keptSec = new StubSection(Visibility.TICKING);

            for (int i = 0; i < 5; i++) {
                StubEntity e = StubEntity.create(100 + i, new AABB(162.0 + i, 64.0, 162.0, 163.0 + i, 66.0, 163.0));
                ghostSec.add(e);
                bridge.onEntityAddedToSection(e, ghostKey, true);
                if (i == 2) {
                    bridge.onEntityBoundingBoxChanged(e.anvilGetSlotId(), new AABB(162.5, 64.0, 162.5, 163.5, 66.0, 163.5));
                }
            }
            StubEntity keptEntity = StubEntity.create(1, new AABB(2.0, 64.0, 2.0, 3.0, 66.0, 3.0));
            keptSec.add(keptEntity);
            bridge.onEntityAddedToSection(keptEntity, keptKey, true);

            Long2ObjectMap<EntitySection<Entity>> remainingSections = new Long2ObjectOpenHashMap<>();
            remainingSections.put(keptKey, keptSec);
            bridge.resyncFromVanillaSections(remainingSections);

            bridge.setAccumulateStatsEnabled(true);
            List<Entity> ghostHits = new ArrayList<>();
            bridge.queryUntyped(new AABB(160.0, 60.0, 160.0, 175.0, 72.0, 175.0), e -> {
                ghostHits.add(e);
                return Continuation.CONTINUE;
            });
            AnvilQueryStatsSnapshot stats = bridge.accumulatedStats();
            assertEquals(0, ghostHits.size());
            assertEquals(0L, stats.dirtySlotsFlushed());
            assertEquals(0L, stats.sectionsVisited());
            assertEquals(0L, stats.entitiesTested());
            assertEquals(0L, stats.intersectionsEmitted());

            bridge.onSectionRemoved(keptKey);
            assertEquals(emptyWorldBytes, api.allocatedBytes(engine));
        } finally {
            api.destroyEngine(engine);
        }
    }

    @Test
    void denseQueryRetryOver256HitsPreservesDirtySlotsFlushedInBridgeStats(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, WorldBridgeAndOracleUnitTest.class.getClassLoader());
        assertTrue(loaded.available());
        AnvilNative api = AnvilNative.bind(loaded.lookup());
        MemorySegment engine = api.createEngine(0L);
        try (AnvilWorldBridge bridge = new AnvilWorldBridge(api, engine)) {
            long secKey = SectionPos.asLong(0, 4, 0);
            StubEntity[] entities = new StubEntity[300];
            for (int i = 0; i < 300; i++) {
                entities[i] = StubEntity.create(i, new AABB(2.0, 64.0, 2.0, 3.0, 66.0, 3.0));
                bridge.onEntityAddedToSection(entities[i], secKey, true);
            }
            for (int i = 0; i < 64; i++) {
                AABB moved = new AABB(2.25, 64.0, 2.25, 3.25, 66.0, 3.25);
                entities[i].setBoundingBox(moved);
                bridge.onEntityBoundingBoxChanged(entities[i].anvilGetSlotId(), moved);
            }

            bridge.setAccumulateStatsEnabled(true);
            List<Entity> hits = new ArrayList<>();
            bridge.queryUntyped(new AABB(0.0, 60.0, 0.0, 10.0, 70.0, 10.0), e -> {
                hits.add(e);
                return Continuation.CONTINUE;
            });
            assertEquals(300, hits.size());
            assertEquals(64L, bridge.accumulatedStats().dirtySlotsFlushed());
        } finally {
            api.destroyEngine(engine);
        }
    }

    @Test
    void midIterationCallbackSlotReuseAndOutOfBoxMoveMatchVanillaLazyEvaluation(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, WorldBridgeAndOracleUnitTest.class.getClassLoader());
        assertTrue(loaded.available());
        AnvilNative api = AnvilNative.bind(loaded.lookup());
        MemorySegment engine = api.createEngine(0L);
        try (AnvilWorldBridge bridge = new AnvilWorldBridge(api, engine)) {
            long sec1 = SectionPos.asLong(0, 4, 0);
            long sec2 = SectionPos.asLong(1, 4, 0);
            long secFar = SectionPos.asLong(312, 4, 312);

            StubEntity entityA = StubEntity.create(101, new AABB(2.0, 64.0, 2.0, 3.0, 66.0, 3.0));
            StubEntity entityB = StubEntity.create(102, new AABB(18.0, 64.0, 2.0, 19.0, 66.0, 3.0));
            StubEntity entityC = StubEntity.create(103, new AABB(5000.0, 64.0, 5000.0, 5001.0, 66.0, 5001.0));

            bridge.onEntityAddedToSection(entityA, sec1, true);
            bridge.onEntityAddedToSection(entityB, sec2, true);

            List<Integer> visited1A = new ArrayList<>();
            bridge.queryUntyped(new AABB(0.0, 60.0, 0.0, 24.0, 70.0, 10.0), e -> {
                StubEntity se = (StubEntity) e;
                visited1A.add(se.testId);
                if (se == entityA) {
                    bridge.onEntityRemovedFromSection(entityB, sec2);
                    bridge.onEntityAddedToSection(entityC, secFar, true);
                }
                return Continuation.CONTINUE;
            });
            assertEquals(List.of(101), visited1A);

            bridge.onEntityRemovedFromSection(entityA, sec1);
            bridge.onEntityRemovedFromSection(entityC, secFar);

            StubEntity moveA = StubEntity.create(201, new AABB(2.0, 64.0, 2.0, 3.0, 66.0, 3.0));
            StubEntity moveB = StubEntity.create(202, new AABB(18.0, 64.0, 2.0, 19.0, 66.0, 3.0));
            bridge.onEntityAddedToSection(moveA, sec1, true);
            bridge.onEntityAddedToSection(moveB, sec2, true);

            List<Integer> visited1B = new ArrayList<>();
            bridge.queryUntyped(new AABB(0.0, 60.0, 0.0, 24.0, 70.0, 10.0), e -> {
                StubEntity se = (StubEntity) e;
                visited1B.add(se.testId);
                if (se == moveA) {
                    AABB outside = new AABB(29.0, 64.0, 2.0, 30.0, 66.0, 3.0);
                    moveB.setBoundingBox(outside);
                    bridge.onEntityBoundingBoxChanged(moveB.anvilGetSlotId(), outside);
                }
                return Continuation.CONTINUE;
            });
            assertEquals(List.of(201), visited1B);

            StubEntity touchTarget = StubEntity.create(301, new AABB(5.0, 64.0, 2.0, 6.0, 66.0, 3.0));
            bridge.onEntityAddedToSection(touchTarget, sec1, true);
            bridge.setFaultMode(AnvilLayouts.ANVIL_FAULT_INCLUSIVE_MAX_X);
            List<Integer> faultHits = new ArrayList<>();
            bridge.queryUntyped(new AABB(4.0, 60.0, 0.0, 5.0, 70.0, 10.0), e -> {
                faultHits.add(((StubEntity) e).testId);
                return Continuation.CONTINUE;
            });
            bridge.setFaultMode(AnvilLayouts.ANVIL_FAULT_NONE);
            assertTrue(faultHits.contains(301), "INCLUSIVE_MAX_X fault must still reach consumer on unmutated query");
        } finally {
            api.destroyEngine(engine);
        }
    }

    @Test
    void nonEntityInterfaceTypeTestSignalsVanillaFallback(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, WorldBridgeAndOracleUnitTest.class.getClassLoader());
        assertTrue(loaded.available());
        AnvilNative api = AnvilNative.bind(loaded.lookup());
        MemorySegment engine = api.createEngine(0L);
        try (AnvilWorldBridge bridge = new AnvilWorldBridge(api, engine)) {
            long sec = SectionPos.asLong(0, 4, 0);
            StubEnemyEntity enemy = StubEnemyEntity.create(new AABB(2.0, 64.0, 2.0, 3.0, 66.0, 3.0));
            bridge.onEntityAddedToSection(enemy, sec, true);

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

            AnvilWorldBridge.QueryOutcome outcome = bridge.queryTyped(
                enemyTest,
                new AABB(0.0, 60.0, 0.0, 10.0, 70.0, 10.0),
                e -> Continuation.CONTINUE
            );
            assertEquals(AnvilWorldBridge.QueryOutcome.FALLBACK_REQUIRED, outcome);
        } finally {
            api.destroyEngine(engine);
        }
    }

    @Test
    void offThreadQueryFallsBackAndOffThreadBoxUpdatesDoNotRaceWithSlabResize(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, WorldBridgeAndOracleUnitTest.class.getClassLoader());
        assertTrue(loaded.available());
        AnvilNative api = AnvilNative.bind(loaded.lookup());
        MemorySegment engine = api.createEngine(0L);
        try (AnvilWorldBridge bridge = new AnvilWorldBridge(api, engine)) {
            long sec = SectionPos.asLong(0, 4, 0);
            StubEntity target = StubEntity.create(1000, new AABB(1.0, 64.0, 1.0, 2.0, 66.0, 2.0));
            bridge.onEntityAddedToSection(target, sec, true);

            AtomicReference<AnvilWorldBridge.QueryOutcome> workerOutcome = new AtomicReference<>();
            AtomicReference<Throwable> workerError = new AtomicReference<>();
            Thread queryWorker = new Thread(() -> {
                try {
                    workerOutcome.set(
                        bridge.queryUntyped(new AABB(0.0, 60.0, 0.0, 10.0, 70.0, 10.0), e -> Continuation.CONTINUE)
                    );
                } catch (Throwable t) {
                    workerError.set(t);
                }
            }, "anvil-test-offthread-query");
            queryWorker.start();
            queryWorker.join();

            assertNull(workerError.get());
            assertEquals(AnvilWorldBridge.QueryOutcome.FALLBACK_REQUIRED, workerOutcome.get());

            AABB finalTargetBox = new AABB(12.0, 64.0, 12.0, 13.0, 66.0, 13.0);
            AtomicBoolean running = new AtomicBoolean(true);
            Thread boxMutator = new Thread(() -> {
                try {
                    int iter = 0;
                    while (running.get()) {
                        double x = ((iter++ & 1) == 0) ? 1.0 : 12.0;
                        AABB box = new AABB(x, 64.0, x, x + 1.0, 66.0, x + 1.0);
                        target.setBoundingBox(box);
                        bridge.onEntityBoundingBoxChanged(target.anvilGetSlotId(), box);
                    }
                    target.setBoundingBox(finalTargetBox);
                    bridge.onEntityBoundingBoxChanged(target.anvilGetSlotId(), finalTargetBox);
                } catch (Throwable t) {
                    workerError.compareAndSet(null, t);
                }
            }, "anvil-test-offthread-setbb");
            boxMutator.start();

            for (int i = 0; i < 650; i++) {
                StubEntity extra = StubEntity.create(2000 + i, new AABB(3.0, 64.0, 3.0, 4.0, 66.0, 4.0));
                bridge.onEntityAddedToSection(extra, sec, true);
                if ((i & 7) == 0) {
                    bridge.queryUntyped(new AABB(0.0, 60.0, 0.0, 16.0, 70.0, 16.0), e -> Continuation.CONTINUE);
                }
            }

            running.set(false);
            boxMutator.join();
            assertNull(workerError.get(), () -> "Concurrent off-thread setBoundingBox threw: " + workerError.get());

            List<Entity> finalHits = new ArrayList<>();
            bridge.queryUntyped(new AABB(11.5, 63.0, 11.5, 13.5, 67.0, 13.5), e -> {
                finalHits.add(e);
                return Continuation.CONTINUE;
            });
            assertEquals(List.of(target), finalHits);
        } finally {
            api.destroyEngine(engine);
        }
    }
}
