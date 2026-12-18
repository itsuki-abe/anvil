package dev.itsuki.anvil.lightredstone;

import dev.itsuki.anvil.mixin.lightredstone.AnvilLightLevelThreadAccessor;
import dev.itsuki.anvil.mixin.lightredstone.RedstoneWireBlockAccessor;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.redstone.NeighborUpdater;

public final class AnvilRedstoneWireSolver {
    private static final int MAX_WIRES = LightRedstoneLayouts.ANVIL_REDSTONE_MAX_WIRES;
    private static final int MAX_NEIGHBORS = LightRedstoneLayouts.ANVIL_REDSTONE_MAX_NEIGHBORS;
    private static final int[] HORIZ_DX = {0, 0, -1, 1};
    private static final int[] HORIZ_DZ = {-1, 1, 0, 0};
    private static final Direction[] ALL_DIRECTIONS = Direction.values();
    private static final Direction[] NEIGHBOR_UPDATE_ORDER = NeighborUpdater.UPDATE_ORDER;

    private static volatile int faultMode = LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_NONE;
    private static volatile boolean accumulateStatsEnabled;
    private static volatile RedstoneStatsSnapshot accumulatedStats = RedstoneStatsSnapshot.ZERO;

    private static final class SolverScratch {
        final Arena arena;
        final MemorySegment cfgSeg;
        final MemorySegment nodesSeg;
        final MemorySegment outPowersSeg;
        final MemorySegment outChangedSeg;
        final MemorySegment outChangedCountSeg;
        final MemorySegment outStatsSeg;

        final Long2IntOpenHashMap posToIndex = new Long2IntOpenHashMap(MAX_WIRES * 2);
        final LongOpenHashSet sourceDedup = new LongOpenHashSet(MAX_WIRES * 4);
        final LongOpenHashSet targetDedup = new LongOpenHashSet(MAX_WIRES * 8);
        final LongOpenHashSet activeComponentSet = new LongOpenHashSet(MAX_WIRES * 2);
        final long[] nodePositions = new long[MAX_WIRES];
        final BlockState[] nodeStates = new BlockState[MAX_WIRES];
        final int[] outDeg = new int[MAX_WIRES];
        final short[] adjMatrix = new short[MAX_WIRES * MAX_NEIGHBORS];
        final long[] sourceQueue = new long[MAX_WIRES * 7];
        final long[] targetQueue = new long[MAX_WIRES * 16];
        final BlockPos.MutableBlockPos queryPos = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos condPos = new BlockPos.MutableBlockPos();

        long cachedChunkKey = ChunkPos.INVALID_CHUNK_POS;
        ChunkAccess cachedChunk;
        boolean busy;
        Level activeNotifyLevel;

        SolverScratch() {
            this.arena = Arena.ofAuto();
            this.cfgSeg = this.arena.allocate(LightRedstoneLayouts.REDSTONE_BATCH_CONFIG_LAYOUT);
            this.nodesSeg = this.arena.allocate(
                (long) MAX_WIRES * LightRedstoneLayouts.REDSTONE_WIRE_NODE_BYTES,
                8L
            );
            this.outPowersSeg = this.arena.allocate(MAX_WIRES, 8L);
            this.outChangedSeg = this.arena.allocate((long) MAX_WIRES * Short.BYTES, 8L);
            this.outChangedCountSeg = this.arena.allocate(ValueLayout.JAVA_INT);
            this.outStatsSeg = this.arena.allocate(LightRedstoneLayouts.REDSTONE_STATS_LAYOUT);
            this.posToIndex.defaultReturnValue(-1);
        }

        ChunkAccess resolveLoadedChunk(Level level, int cx, int cz) {
            long key = ChunkPos.pack(cx, cz);
            if (key == this.cachedChunkKey && this.cachedChunk != null) {
                return this.cachedChunk;
            }
            ChunkAccess chunk = level.getChunk(cx, cz, ChunkStatus.FULL, false);
            if (chunk != null) {
                this.cachedChunkKey = key;
                this.cachedChunk = chunk;
            }
            return chunk;
        }

        BlockState getBlockStateIfLoaded(Level level, int bx, int by, int bz) {
            int minY = level.getMinY();
            int relY = by - minY;
            if (relY < 0 || relY >= level.getHeight()) {
                return level.getBlockState(this.queryPos.set(bx, by, bz));
            }
            ChunkAccess chunk = resolveLoadedChunk(
                level,
                SectionPos.blockToSectionCoord(bx),
                SectionPos.blockToSectionCoord(bz)
            );
            if (chunk == null) {
                return null;
            }
            LevelChunkSection[] sections = chunk.getSections();
            int secIdx = relY >> 4;
            if (secIdx < 0 || secIdx >= sections.length) {
                return chunk.getBlockState(this.queryPos.set(bx, by, bz));
            }
            LevelChunkSection section = sections[secIdx];
            if (section == null) {
                return chunk.getBlockState(this.queryPos.set(bx, by, bz));
            }
            return section.getBlockState(bx & 15, by & 15, bz & 15);
        }
    }

    private static final ThreadLocal<SolverScratch> SCRATCH = ThreadLocal.withInitial(SolverScratch::new);

    private AnvilRedstoneWireSolver() {}

    public static void setFaultMode(int mode) {
        if (mode < LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_NONE
            || mode > LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_DECAY_BY_TWO) {
            throw new IllegalArgumentException("Invalid AnvilRedstoneFaultMode: " + mode);
        }
        faultMode = mode;
    }

    public static int faultMode() {
        return faultMode;
    }

    public static void setAccumulateStatsEnabled(boolean enabled) {
        accumulateStatsEnabled = enabled;
        if (enabled) {
            accumulatedStats = RedstoneStatsSnapshot.ZERO;
        }
    }

    public static RedstoneStatsSnapshot accumulatedStats() {
        return accumulatedStats;
    }

    public static boolean shouldSkipSolvedWireSelfUpdate(Level level, BlockPos pos) {
        SolverScratch scratch = SCRATCH.get();
        return scratch.activeNotifyLevel == level && scratch.activeComponentSet.contains(pos.asLong());
    }

    private static int computeLocalTargetStrengthIfLoaded(
        SolverScratch scratch,
        Level level,
        BlockPos pos,
        RedstoneWireBlock wireBlock,
        RedstoneWireBlockAccessor wireAcc
    ) {
        int bx = pos.getX();
        int by = pos.getY();
        int bz = pos.getZ();

        int extSignal;
        wireAcc.anvil$setShouldSignal(false);
        try {
            extSignal = level.getBestNeighborSignal(pos);
        } finally {
            wireAcc.anvil$setShouldSignal(true);
        }
        if (extSignal >= 15) {
            return 15;
        }

        BlockState aboveState = scratch.getBlockStateIfLoaded(level, bx, by + 1, bz);
        if (aboveState == null) {
            return -1;
        }
        boolean aboveConductor = aboveState.isRedstoneConductor(level, scratch.condPos.set(bx, by + 1, bz));

        int maxNeighborWire = 0;
        for (int d = 0; d < 4; d++) {
            int sx = bx + HORIZ_DX[d];
            int sz = bz + HORIZ_DZ[d];
            BlockState sideState = scratch.getBlockStateIfLoaded(level, sx, by, sz);
            if (sideState == null) {
                return -1;
            }
            if (sideState.is(wireBlock)) {
                int p = sideState.getValue(RedstoneWireBlock.POWER);
                if (p > maxNeighborWire) {
                    maxNeighborWire = p;
                }
            }
            boolean sideConductor = sideState.isRedstoneConductor(level, scratch.condPos.set(sx, by, sz));
            if (sideConductor && !aboveConductor) {
                BlockState upState = scratch.getBlockStateIfLoaded(level, sx, by + 1, sz);
                if (upState == null) {
                    return -1;
                }
                if (upState.is(wireBlock)) {
                    int p = upState.getValue(RedstoneWireBlock.POWER);
                    if (p > maxNeighborWire) {
                        maxNeighborWire = p;
                    }
                }
            } else if (!sideConductor) {
                BlockState downState = scratch.getBlockStateIfLoaded(level, sx, by - 1, sz);
                if (downState == null) {
                    return -1;
                }
                if (downState.is(wireBlock)) {
                    int p = downState.getValue(RedstoneWireBlock.POWER);
                    if (p > maxNeighborWire) {
                        maxNeighborWire = p;
                    }
                }
            }
        }
        return Math.max(extSignal, maxNeighborWire - 1);
    }

    private static int ensureWireNode(
        SolverScratch scratch,
        long packedPos,
        BlockState wireState,
        int currentCount
    ) {
        int existing = scratch.posToIndex.get(packedPos);
        if (existing >= 0) {
            return existing;
        }
        if (currentCount >= MAX_WIRES) {
            return -1;
        }
        scratch.posToIndex.put(packedPos, currentCount);
        scratch.nodePositions[currentCount] = packedPos;
        scratch.nodeStates[currentCount] = wireState;
        scratch.outDeg[currentCount] = 0;
        return currentCount;
    }

    private static boolean addDirectedEdge(SolverScratch scratch, int srcIdx, int dstIdx) {
        int deg = scratch.outDeg[srcIdx];
        int base = srcIdx * MAX_NEIGHBORS;
        for (int i = 0; i < deg; i++) {
            if (Short.toUnsignedInt(scratch.adjMatrix[base + i]) == dstIdx) {
                return true;
            }
        }
        if (deg >= MAX_NEIGHBORS) {
            return false;
        }
        scratch.adjMatrix[base + deg] = (short) dstIdx;
        scratch.outDeg[srcIdx] = deg + 1;
        return true;
    }

    public static boolean tryUpdatePowerStrength(
        Level level,
        BlockPos startPos,
        BlockState startState,
        RedstoneWireBlock wireBlock
    ) {
        if (level == null || level.isClientSide()) {
            return false;
        }
        Thread ownerThread = ((AnvilLightLevelThreadAccessor) level).anvil$getThread();
        if (ownerThread == null || Thread.currentThread() != ownerThread) {
            return false;
        }
        RedstoneWireBlockAccessor wireAcc = (RedstoneWireBlockAccessor) wireBlock;
        if (!wireAcc.anvil$isShouldSignal()) {
            return false;
        }
        SolverScratch scratch = SCRATCH.get();
        if (scratch.busy) {
            return false;
        }
        LightRedstoneNative nativeBindings = LightRedstoneNative.tryResolveRuntime();
        if (nativeBindings == null) {
            return false;
        }

        scratch.busy = true;
        scratch.cachedChunkKey = ChunkPos.INVALID_CHUNK_POS;
        scratch.cachedChunk = null;
        int nodeCount = 0;
        try {
            BlockState liveStart = scratch.getBlockStateIfLoaded(
                level,
                startPos.getX(),
                startPos.getY(),
                startPos.getZ()
            );
            if (liveStart == null || liveStart != startState || !liveStart.is(wireBlock)) {
                return false;
            }

            int activeFault = faultMode;
            if (activeFault == LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_NONE) {
                int localTarget = computeLocalTargetStrengthIfLoaded(
                    scratch,
                    level,
                    startPos,
                    wireBlock,
                    wireAcc
                );
                if (localTarget < 0) {
                    return false;
                }
                if (liveStart.getValue(RedstoneWireBlock.POWER) == localTarget) {
                    return true;
                }
            }

            scratch.posToIndex.clear();
            long startPacked = startPos.asLong();
            scratch.posToIndex.put(startPacked, 0);
            scratch.nodePositions[0] = startPacked;
            scratch.nodeStates[0] = liveStart;
            scratch.outDeg[0] = 0;
            nodeCount = 1;

            int head = 0;
            while (head < nodeCount) {
                int uIdx = head++;
                long uPacked = scratch.nodePositions[uIdx];
                int ux = BlockPos.getX(uPacked);
                int uy = BlockPos.getY(uPacked);
                int uz = BlockPos.getZ(uPacked);

                BlockState uAboveState = scratch.getBlockStateIfLoaded(level, ux, uy + 1, uz);
                if (uAboveState == null) {
                    return false;
                }
                boolean uAboveConductor = uAboveState.isRedstoneConductor(
                    level,
                    scratch.condPos.set(ux, uy + 1, uz)
                );

                for (int d = 0; d < 4; d++) {
                    int sx = ux + HORIZ_DX[d];
                    int sz = uz + HORIZ_DZ[d];
                    BlockState sideState = scratch.getBlockStateIfLoaded(level, sx, uy, sz);
                    if (sideState == null) {
                        return false;
                    }

                    if (sideState.is(wireBlock)) {
                        long sidePacked = BlockPos.asLong(sx, uy, sz);
                        int srcIdx = ensureWireNode(scratch, sidePacked, sideState, nodeCount);
                        if (srcIdx < 0) {
                            return false;
                        }
                        if (srcIdx == nodeCount) {
                            nodeCount++;
                        }
                        if (!addDirectedEdge(scratch, srcIdx, uIdx)) {
                            return false;
                        }
                    }

                    boolean sideConductor = sideState.isRedstoneConductor(
                        level,
                        scratch.condPos.set(sx, uy, sz)
                    );
                    if (sideConductor && !uAboveConductor) {
                        BlockState upState = scratch.getBlockStateIfLoaded(level, sx, uy + 1, sz);
                        if (upState == null) {
                            return false;
                        }
                        if (upState.is(wireBlock)) {
                            long upPacked = BlockPos.asLong(sx, uy + 1, sz);
                            int srcIdx = ensureWireNode(scratch, upPacked, upState, nodeCount);
                            if (srcIdx < 0) {
                                return false;
                            }
                            if (srcIdx == nodeCount) {
                                nodeCount++;
                            }
                            if (!addDirectedEdge(scratch, srcIdx, uIdx)) {
                                return false;
                            }
                        }
                    } else if (!sideConductor) {
                        BlockState downState = scratch.getBlockStateIfLoaded(level, sx, uy - 1, sz);
                        if (downState == null) {
                            return false;
                        }
                        if (downState.is(wireBlock)) {
                            long downPacked = BlockPos.asLong(sx, uy - 1, sz);
                            int srcIdx = ensureWireNode(scratch, downPacked, downState, nodeCount);
                            if (srcIdx < 0) {
                                return false;
                            }
                            if (srcIdx == nodeCount) {
                                nodeCount++;
                            }
                            if (!addDirectedEdge(scratch, srcIdx, uIdx)) {
                                return false;
                            }
                        }
                        if (!uAboveConductor) {
                            BlockState diagUpState = scratch.getBlockStateIfLoaded(level, sx, uy + 1, sz);
                            if (diagUpState == null) {
                                return false;
                            }
                            if (diagUpState.is(wireBlock)) {
                                long diagUpPacked = BlockPos.asLong(sx, uy + 1, sz);
                                int dstIdx = ensureWireNode(scratch, diagUpPacked, diagUpState, nodeCount);
                                if (dstIdx < 0) {
                                    return false;
                                }
                                if (dstIdx == nodeCount) {
                                    nodeCount++;
                                }
                            }
                        }
                    }
                }
            }

            MemorySegment nodesSeg = scratch.nodesSeg;
            wireAcc.anvil$setShouldSignal(false);
            try {
                for (int i = 0; i < nodeCount; i++) {
                    scratch.queryPos.set(scratch.nodePositions[i]);
                    int extPower = Math.min(15, Math.max(0, level.getBestNeighborSignal(scratch.queryPos)));
                    int curPower = scratch.nodeStates[i].getValue(RedstoneWireBlock.POWER);
                    int deg = scratch.outDeg[i];

                    long base = (long) i * LightRedstoneLayouts.REDSTONE_WIRE_NODE_BYTES;
                    nodesSeg.set(ValueLayout.JAVA_BYTE, base, (byte) curPower);
                    nodesSeg.set(ValueLayout.JAVA_BYTE, base + 1L, (byte) extPower);
                    nodesSeg.set(ValueLayout.JAVA_BYTE, base + 2L, (byte) deg);
                    nodesSeg.set(ValueLayout.JAVA_BYTE, base + 3L, (byte) 0);
                    int adjBase = i * MAX_NEIGHBORS;
                    for (int k = 0; k < MAX_NEIGHBORS; k++) {
                        short v = (k < deg) ? scratch.adjMatrix[adjBase + k] : (short) 0;
                        nodesSeg.set(ValueLayout.JAVA_SHORT, base + 4L + (long) k * Short.BYTES, v);
                    }
                    nodesSeg.set(ValueLayout.JAVA_INT, base + 28L, 0);
                }
            } finally {
                wireAcc.anvil$setShouldSignal(true);
            }

            scratch.cfgSeg.set(ValueLayout.JAVA_INT, 0L, nodeCount);
            scratch.cfgSeg.set(ValueLayout.JAVA_INT, 4L, activeFault);
            scratch.cfgSeg.set(ValueLayout.JAVA_INT, 8L, 0);
            scratch.cfgSeg.set(ValueLayout.JAVA_INT, 12L, 0);

            boolean recordStats = accumulateStatsEnabled;
            MemorySegment statsArg = recordStats ? scratch.outStatsSeg : MemorySegment.NULL;
            int rc = nativeBindings.solveWireNetworkRaw(
                scratch.cfgSeg,
                nodesSeg,
                scratch.outPowersSeg,
                scratch.outChangedSeg,
                scratch.outChangedCountSeg,
                statsArg
            );
            if (rc == LightRedstoneLayouts.ANVIL_ERR_FALLBACK_REQUIRED) {
                return false;
            }
            if (rc != LightRedstoneLayouts.ANVIL_OK) {
                throw new LightRedstoneNative.LightRedstoneNativeException(
                    "anvil_redstone_solve_wire_network",
                    rc
                );
            }

            if (recordStats) {
                accumulatedStats = accumulatedStats.add(
                    LightRedstoneNative.readRedstoneStats(scratch.outStatsSeg)
                );
            }

            int changedCount = scratch.outChangedCountSeg.get(ValueLayout.JAVA_INT, 0L);
            if (changedCount == 0) {
                return true;
            }

            scratch.sourceDedup.clear();
            scratch.targetDedup.clear();
            scratch.activeComponentSet.clear();
            for (int i = 0; i < nodeCount; i++) {
                scratch.activeComponentSet.add(scratch.nodePositions[i]);
            }

            int sourceCount = 0;
            for (int k = 0; k < changedCount; k++) {
                int idx = Short.toUnsignedInt(
                    scratch.outChangedSeg.getAtIndex(ValueLayout.JAVA_SHORT, k)
                );
                int newPower = Byte.toUnsignedInt(
                    scratch.outPowersSeg.get(ValueLayout.JAVA_BYTE, idx)
                );
                long packed = scratch.nodePositions[idx];
                BlockPos wPos = BlockPos.of(packed);
                BlockState curLive = level.getBlockState(wPos);
                if (curLive.is(wireBlock) && curLive.getValue(RedstoneWireBlock.POWER) != newPower) {
                    level.setBlock(wPos, curLive.setValue(RedstoneWireBlock.POWER, newPower), 2);
                }
                if (scratch.sourceDedup.add(packed)) {
                    scratch.sourceQueue[sourceCount++] = packed;
                }
                for (Direction dir : ALL_DIRECTIONS) {
                    long adjPacked = BlockPos.offset(packed, dir);
                    if (scratch.sourceDedup.add(adjPacked)) {
                        scratch.sourceQueue[sourceCount++] = adjPacked;
                    }
                }
            }

            int targetCount = 0;
            for (int i = 0; i < sourceCount; i++) {
                long srcPacked = scratch.sourceQueue[i];
                for (Direction dir : NEIGHBOR_UPDATE_ORDER) {
                    long dstPacked = BlockPos.offset(srcPacked, dir);
                    if (!scratch.activeComponentSet.contains(dstPacked)
                        && scratch.targetDedup.add(dstPacked)) {
                        if (targetCount >= scratch.targetQueue.length) {
                            return false;
                        }
                        scratch.targetQueue[targetCount++] = dstPacked;
                    }
                }
            }

            scratch.activeNotifyLevel = level;
            try {
                for (int i = 0; i < targetCount; i++) {
                    level.neighborChanged(BlockPos.of(scratch.targetQueue[i]), wireBlock, null);
                }
            } finally {
                scratch.activeNotifyLevel = null;
                scratch.activeComponentSet.clear();
            }

            return true;
        } finally {
            Arrays.fill(scratch.nodeStates, 0, nodeCount, null);
            scratch.cachedChunk = null;
            scratch.cachedChunkKey = ChunkPos.INVALID_CHUNK_POS;
            scratch.busy = false;
        }
    }
}
