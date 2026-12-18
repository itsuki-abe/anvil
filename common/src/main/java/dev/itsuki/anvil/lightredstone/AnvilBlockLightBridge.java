package dev.itsuki.anvil.lightredstone;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LightEngine;

public final class AnvilBlockLightBridge extends AnvilLightBridgeBase {
    public AnvilBlockLightBridge(LightRedstoneNative nativeBindings, MemorySegment enginePtr) {
        super(nativeBindings, enginePtr, Long.BYTES, true);
    }

    public int tryRunLightUpdates(BlockLightEngine engine) {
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

        AnvilLightSectionStorageAccess storageAccess =
            (AnvilLightSectionStorageAccess) engineAccess.anvilGetLightStorage();
        DataLayerStorageMap<?> updatingSectionData = storageAccess.anvilUpdatingSectionData();

        this.seedSections.clear();
        this.stagedSectionSet.clear();
        this.batchBuffers.ensureCheckCapacity(blockNodesToCheck.size());

        long[] checkArr = this.batchBuffers.checkPositions;
        int validCheckCount = 0;
        LongIterator checkIter = blockNodesToCheck.iterator();
        while (checkIter.hasNext()) {
            long blockPos = checkIter.nextLong();
            long secPos = SectionPos.blockToSection(blockPos);
            if (storageAccess.anvilStoringLightForSection(secPos)) {
                checkArr[validCheckCount++] = blockPos;
                this.seedSections.add(secPos);
            }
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

        MemorySegment.copy(
            checkArr,
            0,
            this.batchBuffers.checkSeg,
            ValueLayout.JAVA_LONG,
            0L,
            validCheckCount
        );

        MemorySegment statsArg = prepareBatchConfigAndStatsArg(sectionCount, validCheckCount);
        boolean recordedStats = (statsArg != MemorySegment.NULL);
        int rc = this.nativeBindings.propagateBlockBatchRaw(
            this.ctxPtr,
            this.cfgSeg,
            this.batchBuffers.sectionsViewSeg,
            this.batchBuffers.checkSeg,
            this.outWorkCountSeg,
            statsArg
        );

        if (rc == LightRedstoneLayouts.ANVIL_ERR_FALLBACK_REQUIRED) {
            return -1;
        }
        if (rc != LightRedstoneLayouts.ANVIL_OK) {
            throw new LightRedstoneNative.LightRedstoneNativeException("anvil_light_propagate_block_batch", rc);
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
