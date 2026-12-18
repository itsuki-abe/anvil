package dev.itsuki.anvil.lightredstone;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Cleaner;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LightEngine;

abstract class AnvilLightBridgeBase implements AutoCloseable {
    private static final Cleaner CLEANER = Cleaner.create();
    private static final int INITIAL_QUEUE_CAP = 8192;
    private static final int INITIAL_SECTION_CAP = 64;
    private static final int INITIAL_CHECK_CAP = 256;
    static final int PROPS_POOL_SLOTS = 512;

    private static final int[] DIR_DX = {0, 0, 0, 0, -1, 1};
    private static final int[] DIR_DY = {-1, 1, 0, 0, 0, 0};
    private static final int[] DIR_DZ = {0, 0, -1, 1, 0, 0};

    private static final int[] BIT_DX = new int[27];
    private static final int[] BIT_DY = new int[27];
    private static final int[] BIT_DZ = new int[27];

    static {
        for (int ox = 0; ox < 3; ox++) {
            for (int oy = 0; oy < 3; oy++) {
                for (int oz = 0; oz < 3; oz++) {
                    int bit = ox * 9 + oy * 3 + oz;
                    BIT_DX[bit] = ox - 1;
                    BIT_DY[bit] = oy - 1;
                    BIT_DZ[bit] = oz - 1;
                }
            }
        }
    }

    static final class BatchBuffers {
        private final long checkElemBytes;
        Arena sectionArena;
        MemorySegment sectionsViewSeg;
        MemorySegment stagingLayersSeg;
        MemorySegment overflowPropsSeg;
        long[] stagedSectionPositions;
        int sectionCap;

        Arena checkArena;
        MemorySegment checkSeg;
        long[] checkPositions;
        int checkCap;

        BatchBuffers(int initialSectionCap, int initialCheckCap, long checkElemBytes, boolean withCheckArray) {
            this.checkElemBytes = checkElemBytes;
            this.sectionCap = initialSectionCap;
            this.sectionArena = Arena.ofShared();
            this.sectionsViewSeg = this.sectionArena.allocate(
                (long) initialSectionCap * LightRedstoneLayouts.SECTION_VIEW_BYTES,
                8L
            );
            this.stagingLayersSeg = this.sectionArena.allocate(
                (long) initialSectionCap * LightRedstoneLayouts.DATA_LAYER_BYTES,
                8L
            );
            this.overflowPropsSeg = this.sectionArena.allocate(
                (long) initialSectionCap * LightRedstoneLayouts.OPACITY_EMISSION_BYTES,
                8L
            );
            this.stagedSectionPositions = new long[initialSectionCap];

            this.checkCap = initialCheckCap;
            this.checkArena = Arena.ofShared();
            this.checkSeg = this.checkArena.allocate((long) initialCheckCap * checkElemBytes, 8L);
            this.checkPositions = withCheckArray ? new long[initialCheckCap] : null;
        }

        void ensureSectionCapacity(int needed) {
            if (needed <= this.sectionCap) {
                return;
            }
            int nextCap = this.sectionCap;
            while (nextCap < needed) {
                nextCap = Math.multiplyExact(nextCap, 2);
            }
            Arena nextArena = Arena.ofShared();
            MemorySegment nextViews;
            MemorySegment nextLayers;
            MemorySegment nextOverflow;
            try {
                nextViews = nextArena.allocate((long) nextCap * LightRedstoneLayouts.SECTION_VIEW_BYTES, 8L);
                nextLayers = nextArena.allocate((long) nextCap * LightRedstoneLayouts.DATA_LAYER_BYTES, 8L);
                nextOverflow = nextArena.allocate((long) nextCap * LightRedstoneLayouts.OPACITY_EMISSION_BYTES, 8L);
            } catch (Throwable t) {
                nextArena.close();
                throw t;
            }
            long[] nextPositions = new long[nextCap];
            Arena prev = this.sectionArena;
            this.sectionArena = nextArena;
            this.sectionsViewSeg = nextViews;
            this.stagingLayersSeg = nextLayers;
            this.overflowPropsSeg = nextOverflow;
            this.stagedSectionPositions = nextPositions;
            this.sectionCap = nextCap;
            prev.close();
        }

        void ensureCheckCapacity(int needed) {
            if (needed <= this.checkCap) {
                return;
            }
            int nextCap = this.checkCap;
            while (nextCap < needed) {
                nextCap = Math.multiplyExact(nextCap, 2);
            }
            Arena nextArena = Arena.ofShared();
            MemorySegment nextSeg;
            try {
                nextSeg = nextArena.allocate((long) nextCap * this.checkElemBytes, 8L);
            } catch (Throwable t) {
                nextArena.close();
                throw t;
            }
            if (this.checkPositions != null) {
                long[] nextArr = new long[nextCap];
                System.arraycopy(this.checkPositions, 0, nextArr, 0, this.checkCap);
                this.checkPositions = nextArr;
            }
            Arena prev = this.checkArena;
            this.checkArena = nextArena;
            this.checkSeg = nextSeg;
            this.checkCap = nextCap;
            prev.close();
        }

        void closeQuietly() {
            try {
                this.sectionArena.close();
            } catch (Throwable ignored) {
            }
            try {
                this.checkArena.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static final class CleanupAction implements Runnable {
        private final LightRedstoneNative nativeBindings;
        private final MemorySegment ctxPtr;
        private final Arena headerArena;
        private final BatchBuffers batchBuffers;
        private final AtomicBoolean closed;

        CleanupAction(
            LightRedstoneNative nativeBindings,
            MemorySegment ctxPtr,
            Arena headerArena,
            BatchBuffers batchBuffers,
            AtomicBoolean closed
        ) {
            this.nativeBindings = nativeBindings;
            this.ctxPtr = ctxPtr;
            this.headerArena = headerArena;
            this.batchBuffers = batchBuffers;
            this.closed = closed;
        }

        @Override
        public void run() {
            if (closed.compareAndSet(false, true)) {
                try {
                    nativeBindings.destroyContext(ctxPtr);
                } finally {
                    batchBuffers.closeQuietly();
                    try {
                        headerArena.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    final LightRedstoneNative nativeBindings;
    final MemorySegment ctxPtr;
    private final Arena headerArena;
    final MemorySegment cfgSeg;
    final MemorySegment outWorkCountSeg;
    private final MemorySegment outStatsSeg;
    private final MemorySegment propsPoolSeg;
    final BatchBuffers batchBuffers;
    private final AtomicBoolean closed;
    private final Cleaner.Cleanable cleanable;

    final LongOpenHashSet seedSections = new LongOpenHashSet(64);
    final LongOpenHashSet stagedSectionSet = new LongOpenHashSet(256);

    private final Long2IntOpenHashMap sectionToPoolSlot = new Long2IntOpenHashMap(PROPS_POOL_SLOTS);
    private final long[] poolSlotSectionKeys = new long[PROPS_POOL_SLOTS];
    private final LevelChunkSection[] poolSlotRefs = new LevelChunkSection[PROPS_POOL_SLOTS];
    private final int[] poolSlotEpochs = new int[PROPS_POOL_SLOTS];
    private final long[] batchPinnedSlots = new long[PROPS_POOL_SLOTS >>> 6];
    private int batchPinnedCount;
    private int batchOverflowUsed;
    private int poolClockHand;

    private volatile int faultMode = LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE;
    private volatile boolean accumulateStatsEnabled;
    private volatile LightRedstoneStatsSnapshot accumulatedStats = LightRedstoneStatsSnapshot.ZERO;

    AnvilLightBridgeBase(
        LightRedstoneNative nativeBindings,
        MemorySegment enginePtr,
        long checkElemBytes,
        boolean withCheckArray
    ) {
        this.nativeBindings = Objects.requireNonNull(nativeBindings, "nativeBindings");
        this.headerArena = Arena.ofShared();
        BatchBuffers createdBatch = null;
        MemorySegment createdCtx;
        try {
            this.cfgSeg = this.headerArena.allocate(LightRedstoneLayouts.BATCH_CONFIG_LAYOUT);
            this.outWorkCountSeg = this.headerArena.allocate(ValueLayout.JAVA_INT);
            this.outStatsSeg = this.headerArena.allocate(LightRedstoneLayouts.LIGHT_STATS_LAYOUT);
            this.propsPoolSeg = this.headerArena.allocate(
                (long) PROPS_POOL_SLOTS * LightRedstoneLayouts.OPACITY_EMISSION_BYTES,
                64L
            );
            createdBatch = new BatchBuffers(INITIAL_SECTION_CAP, INITIAL_CHECK_CAP, checkElemBytes, withCheckArray);
            createdCtx = nativeBindings.createContext(enginePtr, INITIAL_QUEUE_CAP);
        } catch (Throwable t) {
            if (createdBatch != null) {
                createdBatch.closeQuietly();
            }
            this.headerArena.close();
            throw t;
        }
        this.batchBuffers = createdBatch;
        this.ctxPtr = createdCtx;
        this.sectionToPoolSlot.defaultReturnValue(-1);
        Arrays.fill(this.poolSlotSectionKeys, Long.MIN_VALUE);
        this.closed = new AtomicBoolean(false);
        this.cleanable = CLEANER.register(
            this,
            new CleanupAction(nativeBindings, ctxPtr, headerArena, batchBuffers, closed)
        );
    }

    public final boolean isClosed() {
        return closed.get();
    }

    public final void setFaultMode(int faultMode) {
        if (faultMode < LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE
            || faultMode > LightRedstoneLayouts.ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE) {
            throw new IllegalArgumentException("Invalid AnvilLightFaultMode: " + faultMode);
        }
        this.faultMode = faultMode;
    }

    public final int faultMode() {
        return faultMode;
    }

    public final void setAccumulateStatsEnabled(boolean enabled) {
        this.accumulateStatsEnabled = enabled;
        if (enabled) {
            this.accumulatedStats = LightRedstoneStatsSnapshot.ZERO;
        }
    }

    public final LightRedstoneStatsSnapshot accumulatedStats() {
        return accumulatedStats;
    }

    final int expandSeedNeighborhoodAndEnsureSections(AnvilLightSectionStorageAccess storageAccess) {
        LongIterator seedIter = this.seedSections.iterator();
        while (seedIter.hasNext()) {
            long seedSec = seedIter.nextLong();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        long candSec = SectionPos.offset(seedSec, dx, dy, dz);
                        if (storageAccess.anvilStoringLightForSection(candSec)) {
                            this.stagedSectionSet.add(candSec);
                        }
                    }
                }
            }
        }
        int sectionCount = this.stagedSectionSet.size();
        this.batchBuffers.ensureSectionCapacity(sectionCount);
        return sectionCount;
    }

    final boolean stageSingleSectionView(
        int secIdx,
        long secPos,
        int sectionCount,
        AnvilBlockLightEngineAccess engineAccess,
        AnvilLightSectionStorageAccess storageAccess,
        DataLayerStorageMap<?> updatingSectionData
    ) {
        int cx = SectionPos.x(secPos);
        int sy = SectionPos.y(secPos);
        int cz = SectionPos.z(secPos);

        LightChunk lightChunk = engineAccess.anvilGetChunkForLight(cx, cz);
        if (!(lightChunk instanceof ChunkAccess chunkAccess)) {
            return false;
        }

        MemorySegment propsPtr = MemorySegment.NULL;
        LevelChunkSection[] chunkSections = chunkAccess.getSections();
        int chunkSecIdx = chunkAccess.getSectionIndexFromSectionY(sy);
        if (chunkSecIdx >= 0 && chunkSecIdx < chunkSections.length) {
            LevelChunkSection lcs = chunkSections[chunkSecIdx];
            if (lcs != null && !lcs.hasOnlyAir()) {
                AnvilTrackedLightSection trackedSec = (AnvilTrackedLightSection) lcs;
                int kind = trackedSec.anvilClassifyAndPrepareProps();
                if (kind == AnvilTrackedLightSection.CLASSIFY_PARTIAL_OCCLUDER) {
                    return false;
                }
                if (kind == AnvilTrackedLightSection.CLASSIFY_READY_PROPS) {
                    byte[] propsBytes = trackedSec.anvilLightPropsArray();
                    int epoch = trackedSec.anvilLightMutationEpoch();
                    propsPtr = resolveOrStagePropsSegment(
                        secPos,
                        lcs,
                        propsBytes,
                        epoch,
                        sectionCount <= PROPS_POOL_SLOTS,
                        this.batchBuffers.overflowPropsSeg,
                        this.batchOverflowUsed
                    );
                }
            }
        }

        DataLayer srcLayer = updatingSectionData.getLayer(secPos);
        if (srcLayer == null) {
            return false;
        }
        MemorySegment layersSeg = this.batchBuffers.stagingLayersSeg;
        long layerByteOffset = (long) secIdx * LightRedstoneLayouts.DATA_LAYER_BYTES;
        MemorySegment layerSlice = layersSeg.asSlice(layerByteOffset, LightRedstoneLayouts.DATA_LAYER_BYTES);
        AnvilDataLayerAccess layerAccess = (AnvilDataLayerAccess) srcLayer;
        byte[] rawBytes = layerAccess.anvilGetRawData();
        if (rawBytes != null) {
            MemorySegment.copy(rawBytes, 0, layersSeg, ValueLayout.JAVA_BYTE, layerByteOffset, 2048);
        } else {
            int def = layerAccess.anvilGetDefaultValue() & 0xF;
            layerSlice.fill((byte) (def | (def << 4)));
        }

        int lightBits = storageAccess.anvilLightOnInSection(secPos) ? 1 : 0;
        for (int dir = 0; dir < 6; dir++) {
            long adjSec = SectionPos.offset(secPos, DIR_DX[dir], DIR_DY[dir], DIR_DZ[dir]);
            if (!this.stagedSectionSet.contains(adjSec) && storageAccess.anvilStoringLightForSection(adjSec)) {
                lightBits |= (1 << (1 + dir));
            }
        }

        MemorySegment viewsSeg = this.batchBuffers.sectionsViewSeg;
        long viewOffset = (long) secIdx * LightRedstoneLayouts.SECTION_VIEW_BYTES;
        viewsSeg.set(ValueLayout.JAVA_LONG, viewOffset, secPos);
        viewsSeg.set(ValueLayout.ADDRESS, viewOffset + 8L, layerSlice);
        viewsSeg.set(ValueLayout.ADDRESS, viewOffset + 16L, propsPtr);
        viewsSeg.set(ValueLayout.JAVA_INT, viewOffset + 24L, lightBits);
        viewsSeg.set(ValueLayout.JAVA_INT, viewOffset + 28L, 0);

        this.batchBuffers.stagedSectionPositions[secIdx] = secPos;
        return true;
    }

    final MemorySegment prepareBatchConfigAndStatsArg(int sectionCount, int validCheckCount) {
        this.cfgSeg.set(ValueLayout.JAVA_INT, 0L, sectionCount);
        this.cfgSeg.set(ValueLayout.JAVA_INT, 4L, validCheckCount);
        this.cfgSeg.set(ValueLayout.JAVA_INT, 8L, this.faultMode);
        this.cfgSeg.set(ValueLayout.JAVA_INT, 12L, 0);
        this.cfgSeg.set(ValueLayout.JAVA_LONG, 16L, 0L);
        this.cfgSeg.set(ValueLayout.JAVA_LONG, 24L, 0L);
        return this.accumulateStatsEnabled ? this.outStatsSeg : MemorySegment.NULL;
    }

    final int commitBatchOutputs(
        int sectionCount,
        boolean recordedStats,
        AnvilBlockLightEngineAccess engineAccess,
        AnvilLightSectionStorageAccess storageAccess,
        DataLayerStorageMap<?> updatingSectionData,
        LongOpenHashSet blockNodesToCheck,
        LightEngine<?, ?> engine
    ) {
        if (recordedStats) {
            this.accumulatedStats = this.accumulatedStats.add(LightRedstoneNative.readStats(this.outStatsSeg));
        }

        MemorySegment viewsSeg = this.batchBuffers.sectionsViewSeg;
        MemorySegment layersSeg = this.batchBuffers.stagingLayersSeg;
        long[] secPositions = this.batchBuffers.stagedSectionPositions;
        LongSet changedSections = storageAccess.anvilChangedSections();
        LongSet affectedSections = storageAccess.anvilSectionsAffectedByLightUpdates();

        for (int i = 0; i < sectionCount; i++) {
            int dirtyMask = viewsSeg.get(
                ValueLayout.JAVA_INT,
                (long) i * LightRedstoneLayouts.SECTION_VIEW_BYTES + 28L
            );
            if (dirtyMask != 0) {
                long secPos = secPositions[i];
                DataLayer dstLayer = changedSections.add(secPos)
                    ? updatingSectionData.copyDataLayer(secPos)
                    : updatingSectionData.getLayer(secPos);
                MemorySegment.copy(
                    layersSeg,
                    ValueLayout.JAVA_BYTE,
                    (long) i * LightRedstoneLayouts.DATA_LAYER_BYTES,
                    dstLayer.getData(),
                    0,
                    2048
                );

                int m = dirtyMask & 0x07FF_FFFF;
                while (m != 0) {
                    int bit = Integer.numberOfTrailingZeros(m);
                    m &= (m - 1);
                    affectedSections.add(SectionPos.offset(secPos, BIT_DX[bit], BIT_DY[bit], BIT_DZ[bit]));
                }
            }
        }

        blockNodesToCheck.clear();
        blockNodesToCheck.trim(512);
        engineAccess.anvilClearLightChunkCache();
        storageAccess.anvilMarkNewInconsistencies(engine);
        storageAccess.anvilSwapSectionMap();

        return this.outWorkCountSeg.get(ValueLayout.JAVA_INT, 0L);
    }

    final void beginBatchSlotPinning() {
        Arrays.fill(this.batchPinnedSlots, 0L);
        this.batchPinnedCount = 0;
        this.batchOverflowUsed = 0;
    }

    private boolean isSlotPinned(int slot) {
        return (this.batchPinnedSlots[slot >>> 6] & (1L << (slot & 63))) != 0L;
    }

    private void pinSlot(int slot) {
        int wordIdx = slot >>> 6;
        long bit = 1L << (slot & 63);
        if ((this.batchPinnedSlots[wordIdx] & bit) == 0L) {
            this.batchPinnedSlots[wordIdx] |= bit;
            this.batchPinnedCount++;
        }
    }

    private MemorySegment stageOverflowProps(byte[] propsBytes, MemorySegment overflowSeg, int overflowSlot) {
        int slotIdx = Math.max(overflowSlot, this.batchOverflowUsed);
        this.batchOverflowUsed = slotIdx + 1;
        long off = (long) slotIdx * LightRedstoneLayouts.OPACITY_EMISSION_BYTES;
        MemorySegment.copy(propsBytes, 0, overflowSeg, ValueLayout.JAVA_BYTE, off, 4096);
        return overflowSeg.asSlice(off, LightRedstoneLayouts.OPACITY_EMISSION_BYTES);
    }

    final MemorySegment resolveOrStagePropsSegment(
        long secPos,
        LevelChunkSection lcs,
        byte[] propsBytes,
        int epoch,
        boolean allowPool,
        MemorySegment overflowSeg,
        int overflowSlot
    ) {
        if (!allowPool) {
            return stageOverflowProps(propsBytes, overflowSeg, overflowSlot);
        }

        int slot = this.sectionToPoolSlot.get(secPos);
        if (slot >= 0) {
            pinSlot(slot);
            long off = (long) slot * LightRedstoneLayouts.OPACITY_EMISSION_BYTES;
            if (this.poolSlotRefs[slot] != lcs || this.poolSlotEpochs[slot] != epoch) {
                MemorySegment.copy(propsBytes, 0, this.propsPoolSeg, ValueLayout.JAVA_BYTE, off, 4096);
                this.poolSlotRefs[slot] = lcs;
                this.poolSlotEpochs[slot] = epoch;
            }
            return this.propsPoolSeg.asSlice(off, LightRedstoneLayouts.OPACITY_EMISSION_BYTES);
        }

        int victim = -1;
        if (this.batchPinnedCount < PROPS_POOL_SLOTS) {
            int hand = this.poolClockHand;
            for (int scanned = 0; scanned < PROPS_POOL_SLOTS; scanned++) {
                int cand = (hand + scanned) & (PROPS_POOL_SLOTS - 1);
                if (!isSlotPinned(cand)) {
                    victim = cand;
                    this.poolClockHand = (cand + 1) & (PROPS_POOL_SLOTS - 1);
                    break;
                }
            }
        }
        if (victim < 0) {
            return stageOverflowProps(propsBytes, overflowSeg, overflowSlot);
        }

        pinSlot(victim);
        long prevKey = this.poolSlotSectionKeys[victim];
        if (prevKey != Long.MIN_VALUE || this.poolSlotRefs[victim] != null) {
            this.sectionToPoolSlot.remove(prevKey);
        }
        this.poolSlotSectionKeys[victim] = secPos;
        this.poolSlotRefs[victim] = lcs;
        this.poolSlotEpochs[victim] = epoch;
        this.sectionToPoolSlot.put(secPos, victim);

        long off = (long) victim * LightRedstoneLayouts.OPACITY_EMISSION_BYTES;
        MemorySegment.copy(propsBytes, 0, this.propsPoolSeg, ValueLayout.JAVA_BYTE, off, 4096);
        return this.propsPoolSeg.asSlice(off, LightRedstoneLayouts.OPACITY_EMISSION_BYTES);
    }

    @Override
    public final void close() {
        cleanable.clean();
    }
}
