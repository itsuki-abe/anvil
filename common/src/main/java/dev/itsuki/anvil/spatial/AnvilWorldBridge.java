package dev.itsuki.anvil.spatial;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.AnvilQueryStatsSnapshot;
import dev.itsuki.anvil.nativebridge.AnvilWorldArena;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Cleaner;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.SectionPos;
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
        private final QueryFrame[] ownerFastFrames;
        private final AtomicBoolean closed;

        CleanupAction(
            AnvilNative nativeBindings,
            MemorySegment worldPtr,
            AnvilWorldArena worldArena,
            Arena scratchArena,
            QueryFrame[] ownerFastFrames,
            AtomicBoolean closed
        ) {
            this.nativeBindings = nativeBindings;
            this.worldPtr = worldPtr;
            this.worldArena = worldArena;
            this.scratchArena = scratchArena;
            this.ownerFastFrames = ownerFastFrames;
            this.closed = closed;
        }

        @Override
        public void run() {
            if (closed.compareAndSet(false, true)) {
                try {
                    nativeBindings.destroyWorld(worldPtr);
                } finally {
                    for (QueryFrame frame : ownerFastFrames) {
                        if (frame != null) {
                            frame.closeArenasQuietly();
                        }
                    }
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
        final Arena ephemeralFrameArena;
        final MemorySegment queryBox;
        final MemorySegment outCount;
        final MemorySegment outStats;
        final boolean ownedByFastStack;
        Arena slotsArena;
        MemorySegment outSlots;
        Entity[] capturedEntities;
        int slotCapacity;

        QueryFrame(Arena headerArena, int initialSlotCapacity, boolean ownedByFastStack, Arena ephemeralFrameArena) {
            this.ephemeralFrameArena = ephemeralFrameArena;
            this.queryBox = headerArena.allocate(AnvilLayouts.AABB_LAYOUT);
            this.outCount = headerArena.allocate(ValueLayout.JAVA_INT);
            this.outStats = headerArena.allocate(AnvilLayouts.QUERY_STATS_LAYOUT);
            this.ownedByFastStack = ownedByFastStack;
            this.slotCapacity = initialSlotCapacity;
            this.slotsArena = ownedByFastStack ? Arena.ofShared() : Arena.ofConfined();
            this.outSlots = this.slotsArena.allocate((long) initialSlotCapacity * Integer.BYTES, Integer.BYTES);
            this.capturedEntities = new Entity[initialSlotCapacity];
        }

        void growSlots() {
            int nextCap = Math.multiplyExact(this.slotCapacity, 2);
            Arena nextArena = this.ownedByFastStack ? Arena.ofShared() : Arena.ofConfined();
            MemorySegment nextSlots;
            try {
                nextSlots = nextArena.allocate((long) nextCap * Integer.BYTES, Integer.BYTES);
            } catch (Throwable t) {
                nextArena.close();
                throw t;
            }
            Entity[] nextCaptured = new Entity[nextCap];
            Arena prevArena = this.slotsArena;
            this.slotsArena = nextArena;
            this.outSlots = nextSlots;
            this.capturedEntities = nextCaptured;
            this.slotCapacity = nextCap;
            prevArena.close();
        }

        void closeArenasQuietly() {
            try {
                this.slotsArena.close();
            } catch (Throwable ignored) {
            }
            if (this.ephemeralFrameArena != null) {
                try {
                    this.ephemeralFrameArena.close();
                } catch (Throwable ignored) {
                }
            }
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

    private final Object offThreadLock = new Object();
    private final Int2ObjectOpenHashMap<AABB> pendingOffThreadBoxes = new Int2ObjectOpenHashMap<>();
    private volatile boolean offThreadBoxesPending;
    private volatile boolean offThreadStructuralDirty;

    private Entity[] entitiesBySlot;
    private long[] slotSectionKeys;
    private int[] freeSlots;
    private int freeSlotTop;
    private int nextSlot;
    private long mutationEpoch;
    private final Long2BooleanOpenHashMap sectionAccessibility = new Long2BooleanOpenHashMap();

    private volatile ShadowQueryObserver shadowObserver;
    private AnvilQueryStatsSnapshot accumulatedStats = AnvilQueryStatsSnapshot.ZERO;
    private boolean accumulateStatsEnabled;

    public AnvilWorldBridge(AnvilNative nativeBindings, MemorySegment enginePtr) {
        this(nativeBindings, enginePtr, Thread.currentThread());
    }

    public AnvilWorldBridge(AnvilNative nativeBindings, MemorySegment enginePtr, Thread ownerThread) {
        this.nativeBindings = Objects.requireNonNull(nativeBindings, "nativeBindings");
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        this.worldArena = new AnvilWorldArena(INITIAL_ENTITY_CAP);
        this.scratchArena = Arena.ofShared();
        this.worldPtr = nativeBindings.createWorld(enginePtr, INITIAL_ENTITY_CAP, INITIAL_SECTION_CAP);
        this.nativeBindings.bindSoa(this.worldPtr, this.worldArena.soaViewSegment());

        this.ownerFastFrames[0] = new QueryFrame(this.scratchArena, INITIAL_SCRATCH_SLOTS, true, null);

        int cap = this.worldArena.capacity();
        this.entitiesBySlot = new Entity[cap];
        this.slotSectionKeys = new long[cap];
        this.freeSlots = new int[cap];
        this.freeSlotTop = 0;
        this.nextSlot = 0;

        this.closed = new AtomicBoolean(false);
        this.cleanable = CLEANER.register(
            this,
            new CleanupAction(nativeBindings, worldPtr, worldArena, scratchArena, ownerFastFrames, closed)
        );
    }

    public Thread ownerThread() {
        return ownerThread;
    }

    public boolean isClosed() {
        return closed.get();
    }

    public void markOffThreadStructuralDirty() {
        this.offThreadStructuralDirty = true;
    }

    public boolean consumeOffThreadStructuralDirty() {
        if (!this.offThreadStructuralDirty) {
            return false;
        }
        this.offThreadStructuralDirty = false;
        return true;
    }

    public void setShadowObserver(ShadowQueryObserver observer) {
        this.shadowObserver = observer;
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
        if (!closed.get() && Thread.currentThread() == this.ownerThread) {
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
        if (Thread.currentThread() != this.ownerThread) {
            this.offThreadStructuralDirty = true;
            return;
        }
        this.mutationEpoch++;
        this.sectionAccessibility.put(sectionKey, accessible);
        nativeBindings.sectionSetStatus(worldPtr, sectionKey, accessible);
    }

    public void onSectionRemoved(long sectionKey) {
        if (closed.get()) {
            return;
        }
        if (Thread.currentThread() != this.ownerThread) {
            this.offThreadStructuralDirty = true;
            return;
        }
        this.mutationEpoch++;
        this.sectionAccessibility.remove(sectionKey);
        nativeBindings.sectionRemoveKey(worldPtr, sectionKey);
    }

    public void onEntityAddedToSection(Entity entity, long sectionKey, boolean accessible) {
        if (closed.get()) {
            return;
        }
        if (Thread.currentThread() != this.ownerThread) {
            this.offThreadStructuralDirty = true;
            return;
        }
        this.mutationEpoch++;
        this.sectionAccessibility.put(sectionKey, accessible);
        AnvilTrackedEntity tracked = (AnvilTrackedEntity) entity;
        int slotId;
        if (tracked.anvilGetBridge() == this && tracked.anvilGetSlotId() >= 0) {
            slotId = tracked.anvilGetSlotId();
        } else {
            slotId = allocateSlot(entity);
            tracked.anvilAttach(this, slotId);
        }
        this.slotSectionKeys[slotId] = sectionKey;

        AABB bb = entity.getBoundingBox();
        long typeMask = EntityTypeClassifier.classify(entity);
        worldArena.writeSlotInitial(slotId, bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ, typeMask);
        nativeBindings.sectionAddEntity(worldPtr, sectionKey, accessible, slotId);
    }

    public void onEntityRemovedFromSection(Entity entity, long sectionKey) {
        if (closed.get()) {
            return;
        }
        if (Thread.currentThread() != this.ownerThread) {
            this.offThreadStructuralDirty = true;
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
        this.mutationEpoch++;
        nativeBindings.sectionRemoveEntity(worldPtr, sectionKey, slotId);
        tracked.anvilDetach(this);
        releaseSlot(slotId);
    }

    public void onEntityBoundingBoxChanged(int slotId, AABB bb) {
        if (closed.get() || slotId < 0) {
            return;
        }
        if (Thread.currentThread() != this.ownerThread) {
            synchronized (this.offThreadLock) {
                this.pendingOffThreadBoxes.put(slotId, bb);
                this.offThreadBoxesPending = true;
            }
            return;
        }
        if (slotId >= this.nextSlot || this.entitiesBySlot[slotId] == null) {
            return;
        }
        this.mutationEpoch++;
        worldArena.writeAabbDirty(slotId, bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ);
    }

    public void resyncFromVanillaSections(Long2ObjectMap<EntitySection<Entity>> vanillaSections) {
        if (closed.get() || Thread.currentThread() != this.ownerThread) {
            return;
        }
        this.mutationEpoch++;
        this.offThreadStructuralDirty = false;
        synchronized (this.offThreadLock) {
            this.pendingOffThreadBoxes.clear();
            this.offThreadBoxesPending = false;
        }

        for (int i = 0; i < nextSlot; i++) {
            Entity existing = entitiesBySlot[i];
            if (existing != null) {
                ((AnvilTrackedEntity) existing).anvilDetach(this);
                entitiesBySlot[i] = null;
            }
            slotSectionKeys[i] = 0L;
        }
        this.sectionAccessibility.clear();
        this.freeSlotTop = 0;
        this.nextSlot = 0;

        worldArena.clearDirty();
        nativeBindings.clearWorld(worldPtr);

        for (Long2ObjectMap.Entry<EntitySection<Entity>> entry : vanillaSections.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            EntitySection<Entity> section = entry.getValue();
            boolean accessible = section.getStatus().isAccessible();
            ((AnvilTrackedSection) section).anvilBindStorage(this, key);
            this.sectionAccessibility.put(key, accessible);
            nativeBindings.sectionSetStatus(worldPtr, key, accessible);
            section.getEntities().forEach(entity -> onEntityAddedToSection(entity, key, accessible));
        }
    }

    public QueryOutcome queryUntyped(
        AABB box,
        AbortableIterationConsumer<Entity> consumer
    ) {
        if (closed.get() || Thread.currentThread() != this.ownerThread) {
            return QueryOutcome.FALLBACK_REQUIRED;
        }
        if (this.offThreadBoxesPending) {
            drainOffThreadBoxes();
        }

        ShadowQueryObserver observer = this.shadowObserver;
        boolean collectStats = this.accumulateStatsEnabled || observer != null;
        QueryFrame frame = acquireFrame();
        int capturedCount = 0;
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

            if (hitCount == 0) {
                return QueryOutcome.COMPLETED;
            }
            if (hitCount == 1) {
                Entity single = this.entitiesBySlot[outSlots.getAtIndex(ValueLayout.JAVA_INT, 0)];
                if (single != null) {
                    consumer.accept(single);
                }
                return QueryOutcome.COMPLETED;
            }

            Entity[] captured = frame.capturedEntities;
            for (int i = 0; i < hitCount; i++) {
                captured[i] = slotsTable[outSlots.getAtIndex(ValueLayout.JAVA_INT, i)];
            }
            capturedCount = hitCount;

            long snapshotEpoch = this.mutationEpoch;
            for (int i = 0; i < hitCount; i++) {
                Entity entity = captured[i];
                if (entity == null) {
                    continue;
                }
                if (this.mutationEpoch != snapshotEpoch && !isStillMatchingAfterMutation(entity, box)) {
                    continue;
                }
                if (consumer.accept(entity).shouldAbort()) {
                    return QueryOutcome.COMPLETED;
                }
            }
            return QueryOutcome.COMPLETED;
        } finally {
            if (capturedCount > 0) {
                Arrays.fill(frame.capturedEntities, 0, capturedCount, null);
            }
            releaseFrame(frame);
        }
    }

    public <U extends Entity> QueryOutcome queryTyped(
        EntityTypeTest<Entity, U> typeTest,
        AABB box,
        AbortableIterationConsumer<U> consumer
    ) {
        if (closed.get() || Thread.currentThread() != this.ownerThread) {
            return QueryOutcome.FALLBACK_REQUIRED;
        }
        Class<?> baseClass = typeTest.getBaseClass();
        if (baseClass == null || !Entity.class.isAssignableFrom(baseClass)) {
            return QueryOutcome.FALLBACK_REQUIRED;
        }
        if (this.offThreadBoxesPending) {
            drainOffThreadBoxes();
        }

        long reqMask = EntityTypeClassifier.requiredMaskForBaseClass(baseClass);
        ShadowQueryObserver observer = this.shadowObserver;
        boolean collectStats = this.accumulateStatsEnabled || observer != null;
        QueryFrame frame = acquireFrame();
        int capturedCount = 0;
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

            if (hitCount == 0) {
                return QueryOutcome.COMPLETED;
            }
            if (hitCount == 1) {
                Entity single = this.entitiesBySlot[outSlots.getAtIndex(ValueLayout.JAVA_INT, 0)];
                if (single != null) {
                    U cast = typeTest.tryCast(single);
                    if (cast != null) {
                        consumer.accept(cast);
                    }
                }
                return QueryOutcome.COMPLETED;
            }

            Entity[] captured = frame.capturedEntities;
            for (int i = 0; i < hitCount; i++) {
                captured[i] = slotsTable[outSlots.getAtIndex(ValueLayout.JAVA_INT, i)];
            }
            capturedCount = hitCount;

            long snapshotEpoch = this.mutationEpoch;
            for (int i = 0; i < hitCount; i++) {
                Entity entity = captured[i];
                if (entity == null) {
                    continue;
                }
                if (this.mutationEpoch != snapshotEpoch && !isStillMatchingAfterMutation(entity, box)) {
                    continue;
                }
                U cast = typeTest.tryCast(entity);
                if (cast != null && consumer.accept(cast).shouldAbort()) {
                    return QueryOutcome.COMPLETED;
                }
            }
            return QueryOutcome.COMPLETED;
        } finally {
            if (capturedCount > 0) {
                Arrays.fill(frame.capturedEntities, 0, capturedCount, null);
            }
            releaseFrame(frame);
        }
    }

    private boolean isStillMatchingAfterMutation(Entity entity, AABB box) {
        AnvilTrackedEntity tracked = (AnvilTrackedEntity) entity;
        if (tracked.anvilGetBridge() != this) {
            return false;
        }
        int curSlot = tracked.anvilGetSlotId();
        if (curSlot < 0 || curSlot >= this.nextSlot || this.entitiesBySlot[curSlot] != entity) {
            return false;
        }
        long secKey = this.slotSectionKeys[curSlot];
        if (!this.sectionAccessibility.get(secKey)) {
            return false;
        }
        int sx = SectionPos.x(secKey);
        int sy = SectionPos.y(secKey);
        int sz = SectionPos.z(secKey);
        if (sx < SectionPos.posToSectionCoord(box.minX - 2.0) || sx > SectionPos.posToSectionCoord(box.maxX + 2.0)
            || sy < SectionPos.posToSectionCoord(box.minY - 4.0) || sy > SectionPos.posToSectionCoord(box.maxY)
            || sz < SectionPos.posToSectionCoord(box.minZ - 2.0) || sz > SectionPos.posToSectionCoord(box.maxZ + 2.0)) {
            return false;
        }
        return entity.getBoundingBox().intersects(box);
    }

    private void drainOffThreadBoxes() {
        Int2ObjectOpenHashMap<AABB> drained;
        synchronized (this.offThreadLock) {
            if (this.pendingOffThreadBoxes.isEmpty()) {
                this.offThreadBoxesPending = false;
                return;
            }
            drained = this.pendingOffThreadBoxes.clone();
            this.pendingOffThreadBoxes.clear();
            this.offThreadBoxesPending = false;
        }
        for (Int2ObjectMap.Entry<AABB> entry : drained.int2ObjectEntrySet()) {
            int slotId = entry.getIntKey();
            if (slotId >= 0 && slotId < this.nextSlot && this.entitiesBySlot[slotId] != null) {
                AABB bb = entry.getValue();
                this.mutationEpoch++;
                worldArena.writeAabbDirty(slotId, bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ);
            }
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
                frame.growSlots();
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
            if (worldArena.ensureCapacity(slot + 1, nextSoaView -> nativeBindings.bindSoa(worldPtr, nextSoaView))) {
                int newCap = worldArena.capacity();
                entitiesBySlot = Arrays.copyOf(entitiesBySlot, newCap);
                slotSectionKeys = Arrays.copyOf(slotSectionKeys, newCap);
                freeSlots = Arrays.copyOf(freeSlots, newCap);
            }
        }
        entitiesBySlot[slot] = entity;
        return slot;
    }

    private void releaseSlot(int slotId) {
        entitiesBySlot[slotId] = null;
        slotSectionKeys[slotId] = 0L;
        if (freeSlotTop == freeSlots.length) {
            freeSlots = Arrays.copyOf(freeSlots, freeSlots.length * 2);
        }
        freeSlots[freeSlotTop++] = slotId;
    }

    private QueryFrame acquireFrame() {
        if (this.ownerDepth < OWNER_FAST_STACK_MAX) {
            int d = this.ownerDepth++;
            QueryFrame f = this.ownerFastFrames[d];
            if (f == null) {
                f = new QueryFrame(this.scratchArena, INITIAL_SCRATCH_SLOTS, true, null);
                this.ownerFastFrames[d] = f;
            }
            return f;
        }
        Arena ephemeral = Arena.ofConfined();
        return new QueryFrame(ephemeral, INITIAL_SCRATCH_SLOTS, false, ephemeral);
    }

    private void releaseFrame(QueryFrame frame) {
        if (frame.ownedByFastStack) {
            this.ownerDepth--;
        } else {
            frame.closeArenasQuietly();
        }
    }

    @Override
    public void close() {
        cleanable.clean();
    }
}
