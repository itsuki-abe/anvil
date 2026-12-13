package dev.itsuki.anvil.spatial;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.AnvilQueryStatsSnapshot;
import dev.itsuki.anvil.nativebridge.AnvilWorldArena;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Cleaner;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;

public final class AnvilWorldBridge implements AutoCloseable {
    private static final Cleaner CLEANER = Cleaner.create();
    private static final int INITIAL_ENTITY_CAP = 256;
    private static final int INITIAL_SECTION_CAP = 64;
    private static final int INITIAL_SCRATCH_SLOTS = 256;
    private static final int OWNER_FAST_STACK_MAX = 8;

    @FunctionalInterface
    public interface ShadowQueryObserver {
        void onQueryCompleted(
            AABB queryBox,
            EntityTypeTest<Entity, ?> typeTest,
            List<Entity> nativeHits,
            AnvilQueryStatsSnapshot stats
        );
    }

    private static final class CleanupAction implements Runnable {
        private final AnvilNative nativeBindings;
        private final MemorySegment worldPtr;
        private final AnvilWorldArena worldArena;
        private final Arena scratchArena;
        private final AtomicBoolean closed;

        CleanupAction(
            AnvilNative nativeBindings,
            MemorySegment worldPtr,
            AnvilWorldArena worldArena,
            Arena scratchArena,
            AtomicBoolean closed
        ) {
            this.nativeBindings = nativeBindings;
            this.worldPtr = worldPtr;
            this.worldArena = worldArena;
            this.scratchArena = scratchArena;
            this.closed = closed;
        }

        @Override
        public void run() {
            if (closed.compareAndSet(false, true)) {
                try {
                    nativeBindings.destroyWorld(worldPtr);
                } finally {
                    try {
                        scratchArena.close();
                    } finally {
                        worldArena.close();
                    }
                }
            }
        }
    }

    private static final class QueryFrame {
        final MemorySegment queryBox;
        final MemorySegment outCount;
        final MemorySegment outStats;
        final boolean ownedByFastStack;
        MemorySegment outSlots;
        int slotCapacity;

        QueryFrame(Arena scratchArena, int initialSlotCapacity, boolean ownedByFastStack) {
            this.queryBox = scratchArena.allocate(AnvilLayouts.AABB_LAYOUT);
            this.outCount = scratchArena.allocate(ValueLayout.JAVA_INT);
            this.outStats = scratchArena.allocate(AnvilLayouts.QUERY_STATS_LAYOUT);
            this.ownedByFastStack = ownedByFastStack;
            this.slotCapacity = initialSlotCapacity;
            this.outSlots = scratchArena.allocate((long) initialSlotCapacity * Integer.BYTES, Integer.BYTES);
        }

        void growSlots(Arena scratchArena) {
            int nextCap = Math.multiplyExact(this.slotCapacity, 2);
            this.outSlots = scratchArena.allocate((long) nextCap * Integer.BYTES, Integer.BYTES);
            this.slotCapacity = nextCap;
        }
    }

    public enum QueryOutcome {
        COMPLETED,
        FALLBACK_REQUIRED
    }

    private final AnvilNative nativeBindings;
    private final MemorySegment worldPtr;
    private final AnvilWorldArena worldArena;
    private final Arena scratchArena;
    private final AtomicBoolean closed;
    private final Cleaner.Cleanable cleanable;

    private final Thread ownerThread;
    private final QueryFrame[] ownerFastFrames = new QueryFrame[OWNER_FAST_STACK_MAX];
    private int ownerDepth;
    private final ConcurrentLinkedDeque<QueryFrame> fallbackScratchPool = new ConcurrentLinkedDeque<>();

    private Entity[] entitiesBySlot;
    private int[] freeSlots;
    private int freeSlotTop;
    private int nextSlot;

    private volatile ShadowQueryObserver shadowObserver;
    private AnvilQueryStatsSnapshot accumulatedStats = AnvilQueryStatsSnapshot.ZERO;
    private boolean accumulateStatsEnabled;

    public AnvilWorldBridge(AnvilNative nativeBindings, MemorySegment enginePtr) {
        this.nativeBindings = nativeBindings;
        this.worldArena = new AnvilWorldArena(INITIAL_ENTITY_CAP);
        this.scratchArena = Arena.ofShared();
        this.worldPtr = nativeBindings.createWorld(enginePtr, INITIAL_ENTITY_CAP, INITIAL_SECTION_CAP);
        this.nativeBindings.bindSoa(this.worldPtr, this.worldArena.soaViewSegment());

        this.ownerThread = Thread.currentThread();
        this.ownerFastFrames[0] = new QueryFrame(this.scratchArena, INITIAL_SCRATCH_SLOTS, true);

        this.entitiesBySlot = new Entity[this.worldArena.capacity()];
        this.freeSlots = new int[this.worldArena.capacity()];
        this.freeSlotTop = 0;
        this.nextSlot = 0;

        this.closed = new AtomicBoolean(false);
        this.cleanable = CLEANER.register(
            this,
            new CleanupAction(nativeBindings, worldPtr, worldArena, scratchArena, closed)
        );
    }

    public boolean isClosed() {
        return closed.get();
    }

    public void setShadowObserver(ShadowQueryObserver observer) {
        this.shadowObserver = observer;
    }

    public ShadowQueryObserver shadowObserver() {
        return this.shadowObserver;
    }

    public void setAccumulateStatsEnabled(boolean enabled) {
        this.accumulateStatsEnabled = enabled;
        if (enabled) {
            this.accumulatedStats = AnvilQueryStatsSnapshot.ZERO;
        }
    }

    public AnvilQueryStatsSnapshot accumulatedStats() {
        return accumulatedStats;
    }

    public void setFaultMode(int faultMode) {
        if (!closed.get()) {
            worldArena.setFaultMode(faultMode);
        }
    }

    public int faultMode() {
        return worldArena.faultMode();
    }

    public void onSectionCreatedOrStatusChanged(long sectionKey, boolean accessible) {
        if (closed.get()) {
            return;
        }
        nativeBindings.sectionSetStatus(worldPtr, sectionKey, accessible);
    }

    public void onSectionRemoved(long sectionKey) {
        if (closed.get()) {
            return;
        }
        nativeBindings.sectionRemoveKey(worldPtr, sectionKey);
    }

    public void onEntityAddedToSection(Entity entity, long sectionKey, boolean accessible) {
        if (closed.get()) {
            return;
        }
        AnvilTrackedEntity tracked = (AnvilTrackedEntity) entity;
        int slotId;
        if (tracked.anvilGetBridge() == this && tracked.anvilGetSlotId() >= 0) {
            slotId = tracked.anvilGetSlotId();
        } else {
            slotId = allocateSlot(entity);
            tracked.anvilAttach(this, slotId);
        }

        AABB bb = entity.getBoundingBox();
        long typeMask = EntityTypeClassifier.classify(entity);
        worldArena.writeSlotInitial(slotId, bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ, typeMask);
        nativeBindings.sectionAddEntity(worldPtr, sectionKey, accessible, slotId);
    }

    public void onEntityRemovedFromSection(Entity entity, long sectionKey) {
        if (closed.get()) {
            return;
        }
        AnvilTrackedEntity tracked = (AnvilTrackedEntity) entity;
        if (tracked.anvilGetBridge() != this) {
            return;
        }
        int slotId = tracked.anvilGetSlotId();
        if (slotId < 0) {
            return;
        }
        nativeBindings.sectionRemoveEntity(worldPtr, sectionKey, slotId);
        tracked.anvilDetach(this);
        releaseSlot(slotId);
    }

    public void onEntityBoundingBoxChanged(int slotId, AABB bb) {
        if (closed.get() || slotId < 0 || slotId >= entitiesBySlot.length) {
            return;
        }
        worldArena.writeAabbDirty(slotId, bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ);
    }

    public void resyncFromVanillaSections(Long2ObjectMap<EntitySection<Entity>> vanillaSections) {
        if (closed.get()) {
            return;
        }
        for (int i = 0; i < nextSlot; i++) {
            Entity existing = entitiesBySlot[i];
            if (existing != null) {
                ((AnvilTrackedEntity) existing).anvilDetach(this);
                entitiesBySlot[i] = null;
            }
        }
        for (Long2ObjectMap.Entry<EntitySection<Entity>> entry : vanillaSections.long2ObjectEntrySet()) {
            nativeBindings.sectionRemoveKey(worldPtr, entry.getLongKey());
        }
        freeSlotTop = 0;
        nextSlot = 0;

        for (Long2ObjectMap.Entry<EntitySection<Entity>> entry : vanillaSections.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            EntitySection<Entity> section = entry.getValue();
            boolean accessible = section.getStatus().isAccessible();
            ((AnvilTrackedSection) section).anvilBindStorage(this, key);
            nativeBindings.sectionSetStatus(worldPtr, key, accessible);
            section.getEntities().forEach(entity -> onEntityAddedToSection(entity, key, accessible));
        }
    }

    public QueryOutcome queryUntyped(
        AABB box,
        AbortableIterationConsumer<Entity> consumer
    ) {
        if (closed.get()) {
            return QueryOutcome.FALLBACK_REQUIRED;
        }
        ShadowQueryObserver observer = this.shadowObserver;
        boolean collectStats = this.accumulateStatsEnabled || observer != null;
        QueryFrame frame = acquireFrame();
        try {
            int hitCount = executeNativeQuery(frame, box, 0L, collectStats);
            if (hitCount < 0) {
                return QueryOutcome.FALLBACK_REQUIRED;
            }

            Entity[] slotsTable = this.entitiesBySlot;
            MemorySegment outSlots = frame.outSlots;

            if (observer != null) {
                List<Entity> shadowHits = new ArrayList<>(hitCount);
                for (int i = 0; i < hitCount; i++) {
                    Entity e = slotsTable[outSlots.getAtIndex(ValueLayout.JAVA_INT, i)];
                    if (e != null) {
                        shadowHits.add(e);
                    }
                }
                observer.onQueryCompleted(box, null, shadowHits, AnvilNative.readStats(frame.outStats));
            }

            if (this.accumulateStatsEnabled) {
                accumulatedStats = accumulatedStats.add(AnvilNative.readStats(frame.outStats));
            }

            for (int i = 0; i < hitCount; i++) {
                Entity entity = slotsTable[outSlots.getAtIndex(ValueLayout.JAVA_INT, i)];
                if (entity != null && consumer.accept(entity).shouldAbort()) {
                    return QueryOutcome.COMPLETED;
                }
            }
            return QueryOutcome.COMPLETED;
        } finally {
            releaseFrame(frame);
        }
    }

    public <U extends Entity> QueryOutcome queryTyped(
        EntityTypeTest<Entity, U> typeTest,
        AABB box,
        AbortableIterationConsumer<U> consumer
    ) {
        if (closed.get()) {
            return QueryOutcome.FALLBACK_REQUIRED;
        }
        long reqMask = EntityTypeClassifier.requiredMaskForBaseClass(typeTest.getBaseClass());
        ShadowQueryObserver observer = this.shadowObserver;
        boolean collectStats = this.accumulateStatsEnabled || observer != null;
        QueryFrame frame = acquireFrame();
        try {
            int hitCount = executeNativeQuery(frame, box, reqMask, collectStats);
            if (hitCount < 0) {
                return QueryOutcome.FALLBACK_REQUIRED;
            }

            Entity[] slotsTable = this.entitiesBySlot;
            MemorySegment outSlots = frame.outSlots;

            if (observer != null) {
                List<Entity> shadowHits = new ArrayList<>(hitCount);
                for (int i = 0; i < hitCount; i++) {
                    Entity e = slotsTable[outSlots.getAtIndex(ValueLayout.JAVA_INT, i)];
                    if (e != null && typeTest.tryCast(e) != null) {
                        shadowHits.add(e);
                    }
                }
                observer.onQueryCompleted(box, typeTest, shadowHits, AnvilNative.readStats(frame.outStats));
            }

            if (this.accumulateStatsEnabled) {
                accumulatedStats = accumulatedStats.add(AnvilNative.readStats(frame.outStats));
            }

            for (int i = 0; i < hitCount; i++) {
                Entity entity = slotsTable[outSlots.getAtIndex(ValueLayout.JAVA_INT, i)];
                if (entity == null) {
                    continue;
                }
                U cast = typeTest.tryCast(entity);
                if (cast != null && consumer.accept(cast).shouldAbort()) {
                    return QueryOutcome.COMPLETED;
                }
            }
            return QueryOutcome.COMPLETED;
        } finally {
            releaseFrame(frame);
        }
    }

    private int executeNativeQuery(QueryFrame frame, AABB box, long requiredMask, boolean collectStats) {
        MemorySegment qSeg = frame.queryBox;
        qSeg.set(ValueLayout.JAVA_DOUBLE, 0L, box.minX);
        qSeg.set(ValueLayout.JAVA_DOUBLE, 8L, box.minY);
        qSeg.set(ValueLayout.JAVA_DOUBLE, 16L, box.minZ);
        qSeg.set(ValueLayout.JAVA_DOUBLE, 24L, box.maxX);
        qSeg.set(ValueLayout.JAVA_DOUBLE, 32L, box.maxY);
        qSeg.set(ValueLayout.JAVA_DOUBLE, 40L, box.maxZ);

        MemorySegment statsSeg = collectStats ? frame.outStats : MemorySegment.NULL;

        while (true) {
            int rc = nativeBindings.queryAabbRaw(
                worldPtr,
                qSeg,
                requiredMask,
                frame.outSlots,
                frame.slotCapacity,
                frame.outCount,
                statsSeg
            );
            if (rc == AnvilLayouts.ANVIL_OK) {
                return frame.outCount.get(ValueLayout.JAVA_INT, 0L);
            }
            if (rc == AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL) {
                frame.growSlots(scratchArena);
                continue;
            }
            if (rc == AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED) {
                return -1;
            }
            throw new AnvilNative.AnvilNativeException("anvil_world_query_aabb", rc);
        }
    }

    private int allocateSlot(Entity entity) {
        int slot;
        if (freeSlotTop > 0) {
            slot = freeSlots[--freeSlotTop];
        } else {
            slot = nextSlot++;
            if (worldArena.ensureCapacity(slot + 1)) {
                int newCap = worldArena.capacity();
                entitiesBySlot = Arrays.copyOf(entitiesBySlot, newCap);
                freeSlots = Arrays.copyOf(freeSlots, newCap);
                nativeBindings.bindSoa(worldPtr, worldArena.soaViewSegment());
            }
        }
        entitiesBySlot[slot] = entity;
        return slot;
    }

    private void releaseSlot(int slotId) {
        entitiesBySlot[slotId] = null;
        if (freeSlotTop == freeSlots.length) {
            freeSlots = Arrays.copyOf(freeSlots, freeSlots.length * 2);
        }
        freeSlots[freeSlotTop++] = slotId;
    }

    private QueryFrame acquireFrame() {
        if (Thread.currentThread() == this.ownerThread && this.ownerDepth < OWNER_FAST_STACK_MAX) {
            int d = this.ownerDepth++;
            QueryFrame f = this.ownerFastFrames[d];
            if (f == null) {
                f = new QueryFrame(this.scratchArena, INITIAL_SCRATCH_SLOTS, true);
                this.ownerFastFrames[d] = f;
            }
            return f;
        }
        QueryFrame pooled = fallbackScratchPool.pollFirst();
        return pooled != null ? pooled : new QueryFrame(scratchArena, INITIAL_SCRATCH_SLOTS, false);
    }

    private void releaseFrame(QueryFrame frame) {
        if (frame.ownedByFastStack) {
            this.ownerDepth--;
        } else {
            fallbackScratchPool.offerFirst(frame);
        }
    }

    @Override
    public void close() {
        cleanable.clean();
    }
}
