package dev.itsuki.anvil.lightredstone;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;

public final class AnvilSkyLightBridge extends AnvilLightBridgeBase {
    private final LongOpenHashSet columnTouchSet = new LongOpenHashSet(64);

    public AnvilSkyLightBridge(LightRedstoneNative nativeBindings, MemorySegment enginePtr) {
        super(nativeBindings, enginePtr, LightRedstoneLayouts.SKY_CHECK_NODE_BYTES, false);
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
        if (isClosed()) {
            return -1;
        }
        AnvilBlockLightEngineAccess engineAccess = (AnvilBlockLightEngineAccess) (Object) engine;
        if (!engineAccess.anvilGetDecreaseQueue().isEmpty() || !engineAccess.anvilGetIncreaseQueue().isEmpty()) {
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
        this.batchBuffers.ensureCheckCapacity(blockNodesToCheck.size());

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

        MemorySegment checkNodesSeg = this.batchBuffers.checkSeg;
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

        int sectionCount = expandSeedNeighborhoodAndEnsureSections(storageAccess);

        beginBatchSlotPinning();
        int secIdx = 0;
        LongIterator stagedIter = this.stagedSectionSet.iterator();
        while (stagedIter.hasNext()) {
            long secPos = stagedIter.nextLong();
            int sy = SectionPos.y(secPos);
            long belowSec = SectionPos.offset(secPos, 0, -1, 0);
            if (!storageAccess.anvilStoringLightForSection(belowSec)
                && skyStorage.anvilHasLightDataAtOrBelow(sy - 1)) {
                return -1;
            }
            if (!stageSingleSectionView(
                secIdx,
                secPos,
                sectionCount,
                engineAccess,
                storageAccess,
                updatingSectionData
            )) {
                return -1;
            }
            secIdx++;
        }

        MemorySegment statsArg = prepareBatchConfigAndStatsArg(sectionCount, validCheckCount);
        boolean recordedStats = (statsArg != MemorySegment.NULL);
        int rc = this.nativeBindings.propagateSkyBatchRaw(
            this.ctxPtr,
            this.cfgSeg,
            this.batchBuffers.sectionsViewSeg,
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

        return commitBatchOutputs(
            sectionCount,
            recordedStats,
            engineAccess,
            storageAccess,
            updatingSectionData,
            blockNodesToCheck,
            (LightEngine<?, ?>) (Object) engine
        );
    }
}
