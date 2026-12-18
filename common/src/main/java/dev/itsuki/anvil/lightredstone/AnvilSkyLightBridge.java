package dev.itsuki.anvil.lightredstone;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;

public final class AnvilSkyLightBridge implements AutoCloseable {
    private static final Cleaner CLEANER = Cleaner.create();
    private static final int INITIAL_QUEUE_CAP = 8192;
    private static final int INITIAL_SECTION_CAP = 64;
    private static final int INITIAL_CHECK_CAP = 256;
    private static final int PROPS_POOL_SLOTS = 512;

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

    private static final class BatchBuffers {
        Arena sectionArena;
        MemorySegment sectionsViewSeg;
        MemorySegment stagingLayersSeg;
        MemorySegment overflowPropsSeg;
        long[] stagedSectionPositions;
        int sectionCap;

        Arena checkArena;
        MemorySegment checkNodesSeg;
        int checkCap;

        BatchBuffers(int initialSectionCap, int initialCheckCap) {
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
            this.checkNodesSeg = this.checkArena.allocate(
                (long) initialCheckCap * LightRedstoneLayouts.SKY_CHECK_NODE_BYTES,
                8L
            );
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
                nextSeg = nextArena.allocate((long) nextCap * LightRedstoneLayouts.SKY_CHECK_NODE_BYTES, 8L);
            } catch (Throwable t) {
                nextArena.close();
                throw t;
            }
            Arena prev = this.checkArena;
            this.checkArena = nextArena;
            this.checkNodesSeg = nextSeg;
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

    private final LightRedstoneNative nativeBindings;
    private final Thread ownerThread;
    private final MemorySegment ctxPtr;
    private final Arena headerArena;
    private final MemorySegment cfgSeg;
    private final MemorySegment outWorkCountSeg;
    private final MemorySegment outStatsSeg;
    private final MemorySegment propsPoolSeg;
    private final BatchBuffers batchBuffers;
    private final AtomicBoolean closed;
    private final Cleaner.Cleanable cleanable;

    private final LongOpenHashSet seedSections = new LongOpenHashSet(64);
    private final LongOpenHashSet stagedSectionSet = new LongOpenHashSet(256);
    private final LongOpenHashSet columnTouchSet = new LongOpenHashSet(64);

    private final Long2IntOpenHashMap sectionToPoolSlot = new Long2IntOpenHashMap(PROPS_POOL_SLOTS);
    private final long[] poolSlotSectionKeys = new long[PROPS_POOL_SLOTS];
    private final LevelChunkSection[] poolSlotRefs = new LevelChunkSection[PROPS_POOL_SLOTS];
    private final int[] poolSlotEpochs = new int[PROPS_POOL_SLOTS];
    private final long[] batchPinnedSlots = new long[PROPS_POOL_SLOTS >>> 6];
    private int batchPinnedCount;
    private int batchOverflowUsed;
    private int poolClockHand;

    private int faultMode = LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE;
    private boolean accumulateStatsEnabled;
    private LightRedstoneStatsSnapshot accumulatedStats = LightRedstoneStatsSnapshot.ZERO;

    public AnvilSkyLightBridge(
        LightRedstoneNative nativeBindings,
        MemorySegment enginePtr,
        Thread ownerThread
    ) {
        this.nativeBindings = Objects.requireNonNull(nativeBindings, "nativeBindings");
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        this.headerArena = Arena.ofShared();
        BatchBuffers createdBatch = null;
        MemorySegment createdCtx = MemorySegment.NULL;
        try {
            this.cfgSeg = this.headerArena.allocate(LightRedstoneLayouts.BATCH_CONFIG_LAYOUT);
            this.outWorkCountSeg = this.headerArena.allocate(ValueLayout.JAVA_INT);
            this.outStatsSeg = this.headerArena.allocate(LightRedstoneLayouts.LIGHT_STATS_LAYOUT);
            this.propsPoolSeg = this.headerArena.allocate(
                (long) PROPS_POOL_SLOTS * LightRedstoneLayouts.OPACITY_EMISSION_BYTES,
                64L
            );
            createdBatch = new BatchBuffers(INITIAL_SECTION_CAP, INITIAL_CHECK_CAP);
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

    public boolean isClosed() {
        return closed.get();
    }

    public void setFaultMode(int faultMode) {
        if (faultMode < LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE
            || faultMode > LightRedstoneLayouts.ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE) {
            throw new IllegalArgumentException("Invalid AnvilLightFaultMode: " + faultMode);
        }
        this.faultMode = faultMode;
    }

    public int faultMode() {
        return faultMode;
    }

    public void setAccumulateStatsEnabled(boolean enabled) {
        this.accumulateStatsEnabled = enabled;
        if (enabled) {
            this.accumulatedStats = LightRedstoneStatsSnapshot.ZERO;
        }
    }

    public LightRedstoneStatsSnapshot accumulatedStats() {
        return accumulatedStats;
    }

    private static int getLowestSourceY(
        AnvilBlockLightEngineAccess engineAccess,
        int bx,
        int bz,
        int defaultVal
    ) {
        LightChunk chunk = engineAccess.anvilGetChunkForLight(
            SectionPos.blockToSectionCoord(bx),
            SectionPos.blockToSectionCoord(bz)
        );
        if (chunk == null) {
            return defaultVal;
        }
        ChunkSkyLightSources sources = chunk.getSkyLightSources();
        if (sources == null) {
            return defaultVal;
        }
        return sources.getLowestSourceY(SectionPos.sectionRelative(bx), SectionPos.sectionRelative(bz));
    }

    public int tryRunLightUpdates(SkyLightEngine engine) {
        if (closed.get() || Thread.currentThread() != this.ownerThread) {
            return -1;
        }
        AnvilBlockLightEngineAccess engineAccess = (AnvilBlockLightEngineAccess) (Object) engine;
        LongArrayFIFOQueue decreaseQueue = engineAccess.anvilGetDecreaseQueue();
        LongArrayFIFOQueue increaseQueue = engineAccess.anvilGetIncreaseQueue();
        if (!decreaseQueue.isEmpty() || !increaseQueue.isEmpty()) {
            return -1;
        }
        LongOpenHashSet blockNodesToCheck = engineAccess.anvilGetBlockNodesToCheck();
        if (blockNodesToCheck.isEmpty()) {
            return -1;
        }

        Object rawStorage = engineAccess.anvilGetLightStorage();
        if (!(rawStorage instanceof AnvilLightSectionStorageAccess storageAccess)
            || !(rawStorage instanceof AnvilSkyLightSectionStorageAccess skyStorage)) {
            return -1;
        }
        if (storageAccess.anvilHasInconsistencies()) {
            return -1;
        }
        DataLayerStorageMap<?> updatingSectionData = storageAccess.anvilUpdatingSectionData();

        this.seedSections.clear();
        this.stagedSectionSet.clear();
        this.columnTouchSet.clear();
        int rawCheckSize = blockNodesToCheck.size();
        this.batchBuffers.ensureCheckCapacity(rawCheckSize);

        boolean multiNodeInSameColumn = false;
        LongIterator preIter = blockNodesToCheck.iterator();
        while (preIter.hasNext()) {
            long bp = preIter.nextLong();
            long colKey = BlockPos.asLong(BlockPos.getX(bp), 0, BlockPos.getZ(bp));
            if (!this.columnTouchSet.add(colKey)) {
                multiNodeInSameColumn = true;
                break;
            }
        }

        MemorySegment checkNodesSeg = this.batchBuffers.checkNodesSeg;
        int bottomSecY = skyStorage.anvilGetBottomSectionY();
        long bottomBlockY = (long) bottomSecY * 16L;
        int validCheckCount = 0;

        LongIterator checkIter = blockNodesToCheck.iterator();
        while (checkIter.hasNext()) {
            long blockPos = checkIter.nextLong();
            int bx = BlockPos.getX(blockPos);
            int by = BlockPos.getY(blockPos);
            int bz = BlockPos.getZ(blockPos);
            int cx = SectionPos.blockToSectionCoord(bx);
            int sySeed = SectionPos.blockToSectionCoord(by);
            int cz = SectionPos.blockToSectionCoord(bz);
            long seedSec = SectionPos.asLong(cx, sySeed, cz);
            if (!storageAccess.anvilStoringLightForSection(seedSec)) {
                return -1;
            }

            long zeroNode = SectionPos.getZeroNode(cx, cz);
            int topSecY = skyStorage.anvilGetTopSectionY(zeroNode);
            boolean lightOn = storageAccess.anvilLightOnInSection(seedSec);
            int lowestSourceY = lightOn
                ? getLowestSourceY(engineAccess, bx, bz, Integer.MAX_VALUE)
                : Integer.MAX_VALUE;
            int maxNeighborLowestY = Math.max(
                Math.max(
                    getLowestSourceY(engineAccess, bx - 1, bz, Integer.MIN_VALUE),
                    getLowestSourceY(engineAccess, bx + 1, bz, Integer.MIN_VALUE)
                ),
                Math.max(
                    getLowestSourceY(engineAccess, bx, bz - 1, Integer.MIN_VALUE),
                    getLowestSourceY(engineAccess, bx, bz + 1, Integer.MIN_VALUE)
                )
            );

            this.seedSections.add(seedSec);

            if (lowestSourceY != Integer.MAX_VALUE) {
                int lx = bx & 15;
                int lz = bz & 15;

                if ((long) lowestSourceY > bottomBlockY) {
                    int topRemoveY = lowestSourceY - 1;
                    int sy = SectionPos.blockToSectionCoord(topRemoveY);
                    while (sy >= bottomSecY) {
                        long colSec = SectionPos.asLong(cx, sy, cz);
                        if (!storageAccess.anvilStoringLightForSection(colSec)) {
                            return -1;
                        }
                        this.seedSections.add(colSec);
                        if (!multiNodeInSameColumn) {
                            DataLayer dl = updatingSectionData.getLayer(colSec);
                            if (dl == null) {
                                return -1;
                            }
                            int secBaseY = sy << 4;
                            int cy = Math.min(secBaseY + 15, topRemoveY);
                            boolean hitNonSource = false;
                            for (; cy >= secBaseY; cy--) {
                                if (dl.get(lx, cy & 15, lz) != 15) {
                                    hitNonSource = true;
                                    break;
                                }
                            }
                            if (hitNonSource) {
                                break;
                            }
                        }
                        sy--;
                    }
                }

                long startYLong = Math.max((long) lowestSourceY, bottomBlockY);
                if (startYLong > Integer.MAX_VALUE || startYLong < Integer.MIN_VALUE) {
                    return -1;
                }
                int startY = (int) startYLong;
                int addSy = SectionPos.blockToSectionCoord(startY);
                while (addSy < topSecY) {
                    long colSec = SectionPos.asLong(cx, addSy, cz);
                    if (!storageAccess.anvilStoringLightForSection(colSec)) {
                        return -1;
                    }
                    this.seedSections.add(colSec);
                    if (!multiNodeInSameColumn) {
                        DataLayer dl = updatingSectionData.getLayer(colSec);
                        if (dl == null) {
                            return -1;
                        }
                        int secBaseY = addSy << 4;
                        int cy = Math.max(secBaseY, startY);
                        boolean hitSource = false;
                        for (; cy <= secBaseY + 15; cy++) {
                            if (dl.get(lx, cy & 15, lz) == 15) {
                                hitSource = true;
                                break;
                            }
                        }
                        if (hitSource) {
                            break;
                        }
                    }
                    addSy++;
                }
            }

            long nodeOff = (long) validCheckCount * LightRedstoneLayouts.SKY_CHECK_NODE_BYTES;
            checkNodesSeg.set(ValueLayout.JAVA_LONG, nodeOff, blockPos);
            checkNodesSeg.set(ValueLayout.JAVA_INT, nodeOff + 8L, lowestSourceY);
            checkNodesSeg.set(ValueLayout.JAVA_INT, nodeOff + 12L, maxNeighborLowestY);
            checkNodesSeg.set(ValueLayout.JAVA_INT, nodeOff + 16L, topSecY);
            checkNodesSeg.set(ValueLayout.JAVA_INT, nodeOff + 20L, bottomSecY);
            validCheckCount++;
        }

        if (validCheckCount == 0) {
            return -1;
        }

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

        MemorySegment viewsSeg = this.batchBuffers.sectionsViewSeg;
        MemorySegment layersSeg = this.batchBuffers.stagingLayersSeg;
        MemorySegment overflowSeg = this.batchBuffers.overflowPropsSeg;
        long[] secPositions = this.batchBuffers.stagedSectionPositions;

        beginBatchSlotPinning();
        int secIdx = 0;
        LongIterator stagedIter = this.stagedSectionSet.iterator();
        while (stagedIter.hasNext()) {
            long secPos = stagedIter.nextLong();
            int cx = SectionPos.x(secPos);
            int sy = SectionPos.y(secPos);
            int cz = SectionPos.z(secPos);

            long belowSec = SectionPos.offset(secPos, 0, -1, 0);
            if (!storageAccess.anvilStoringLightForSection(belowSec)
                && skyStorage.anvilHasLightDataAtOrBelow(sy - 1)) {
                return -1;
            }

            LightChunk lightChunk = engineAccess.anvilGetChunkForLight(cx, cz);
            if (!(lightChunk instanceof ChunkAccess chunkAccess)) {
                return -1;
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
                        return -1;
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
                            overflowSeg,
                            this.batchOverflowUsed
                        );
                    }
                }
            }

            DataLayer srcLayer = updatingSectionData.getLayer(secPos);
            if (srcLayer == null) {
                return -1;
            }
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

            long viewOffset = (long) secIdx * LightRedstoneLayouts.SECTION_VIEW_BYTES;
            viewsSeg.set(ValueLayout.JAVA_LONG, viewOffset, secPos);
            viewsSeg.set(ValueLayout.ADDRESS, viewOffset + 8L, layerSlice);
            viewsSeg.set(ValueLayout.ADDRESS, viewOffset + 16L, propsPtr);
            viewsSeg.set(ValueLayout.JAVA_INT, viewOffset + 24L, lightBits);
            viewsSeg.set(ValueLayout.JAVA_INT, viewOffset + 28L, 0);

            secPositions[secIdx] = secPos;
            secIdx++;
        }

        this.cfgSeg.set(ValueLayout.JAVA_INT, 0L, sectionCount);
        this.cfgSeg.set(ValueLayout.JAVA_INT, 4L, validCheckCount);
        this.cfgSeg.set(ValueLayout.JAVA_INT, 8L, this.faultMode);
        this.cfgSeg.set(ValueLayout.JAVA_INT, 12L, 0);
        this.cfgSeg.set(ValueLayout.JAVA_LONG, 16L, 0L);
        this.cfgSeg.set(ValueLayout.JAVA_LONG, 24L, 0L);

        MemorySegment statsArg = this.accumulateStatsEnabled ? this.outStatsSeg : MemorySegment.NULL;
        int rc = this.nativeBindings.propagateSkyBatchRaw(
            this.ctxPtr,
            this.cfgSeg,
            viewsSeg,
            checkNodesSeg,
            this.outWorkCountSeg,
            statsArg
        );

        if (rc == LightRedstoneLayouts.ANVIL_ERR_FALLBACK_REQUIRED) {
            return -1;
        }
        if (rc != LightRedstoneLayouts.ANVIL_OK) {
            throw new LightRedstoneNative.LightRedstoneNativeException("anvil_light_propagate_sky_batch", rc);
        }

        if (this.accumulateStatsEnabled) {
            this.accumulatedStats = this.accumulatedStats.add(LightRedstoneNative.readStats(this.outStatsSeg));
        }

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
        storageAccess.anvilMarkNewInconsistencies((LightEngine<?, ?>) (Object) engine);
        storageAccess.anvilSwapSectionMap();

        return this.outWorkCountSeg.get(ValueLayout.JAVA_INT, 0L);
    }

    private void beginBatchSlotPinning() {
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

    private MemorySegment resolveOrStagePropsSegment(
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
    public void close() {
        cleanable.clean();
    }
}
