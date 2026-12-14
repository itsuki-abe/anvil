package dev.itsuki.anvil.client.culling;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Cleaner;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

public final class AnvilClientOcclusionCache implements AutoCloseable {
    private static final Cleaner CLEANER = Cleaner.create();
    private static final int SLOTS_PER_PAGE = 256;
    private static final long SLOT_BYTE_SIZE = CullingLayouts.OPAQUE_WORDS_BYTE_SIZE;
    private static final int INITIAL_SORTED_CAPACITY = 1024;

    private static final class GenerationState implements Runnable {
        private final Arena arena;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        GenerationState(Arena arena) {
            this.arena = arena;
        }

        @Override
        public void run() {
            if (closed.compareAndSet(false, true)) {
                arena.close();
            }
        }
    }

    private static final class CachedSection {
        int slotId = -1;
        MemorySegment wordsPtr;
    }

    private Arena arena;
    private Cleaner.Cleanable cleanable;
    private MemorySegment zeroWords;
    private final List<MemorySegment> slotPages = new ArrayList<>();
    private final IntArrayList freeSlots = new IntArrayList();
    private int nextSlotId;

    private final Long2ObjectOpenHashMap<CachedSection> sections = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet dirtySections = new LongOpenHashSet();
    private final long[] scratchWords = new long[64];
    private final BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();

    private ClientLevel boundLevel;
    private int lastCamSectionX = Integer.MIN_VALUE;
    private int lastCamSectionZ = Integer.MIN_VALUE;
    private int lastRadius = -1;
    private int lastLoadedChunksCount = -1;
    private long lastStampGameTime = Long.MIN_VALUE;
    private long lastWindowChunkStamp;
    private boolean indexDirty = true;

    private long[] activeKeys = new long[INITIAL_SORTED_CAPACITY];
    private MemorySegment sortedEntriesSegment;
    private int sortedEntriesCapacity;
    private int sortedSectionCount;

    private volatile long mutationEpoch = 1L;
    private volatile long fastEpoch = -1L;
    private ClientLevel fastLevel;
    private long fastGameTime = Long.MIN_VALUE;
    private int fastCamSectionX = Integer.MIN_VALUE;
    private int fastCamSectionZ = Integer.MIN_VALUE;
    private int fastRadius = -1;
    private int fastLoadedChunks = -1;
    private int fastSortedCount;
    private MemorySegment fastSortedSegment = MemorySegment.NULL;

    public AnvilClientOcclusionCache() {
        initGeneration();
    }

    private void clearFastSnapshot() {
        this.fastEpoch = -1L;
        this.fastLevel = null;
        this.fastSortedCount = 0;
        this.fastSortedSegment = MemorySegment.NULL;
    }

    private void publishFastSnapshot(
        long epochSnapshot,
        ClientLevel level,
        long gameTime,
        int camSecX,
        int camSecZ,
        int radius,
        int loadedChunks
    ) {
        this.fastLevel = level;
        this.fastGameTime = gameTime;
        this.fastCamSectionX = camSecX;
        this.fastCamSectionZ = camSecZ;
        this.fastRadius = radius;
        this.fastLoadedChunks = loadedChunks;
        this.fastSortedCount = this.sortedSectionCount;
        this.fastSortedSegment = this.sortedEntriesSegment != null ? this.sortedEntriesSegment : MemorySegment.NULL;
        this.fastEpoch = epochSnapshot;
    }

    private void initGeneration() {
        clearFastSnapshot();
        this.mutationEpoch++;
        Cleaner.Cleanable prev = this.cleanable;
        Arena nextArena = Arena.ofShared();
        GenerationState state = new GenerationState(nextArena);
        this.arena = nextArena;
        this.cleanable = CLEANER.register(this, state);
        this.zeroWords = nextArena.allocate(SLOT_BYTE_SIZE, CullingLayouts.SIMD_BYTE_ALIGNMENT);
        this.zeroWords.fill((byte) 0);
        this.slotPages.clear();
        this.freeSlots.clear();
        this.nextSlotId = 0;
        this.sections.clear();
        this.dirtySections.clear();
        this.sortedEntriesCapacity = INITIAL_SORTED_CAPACITY;
        this.sortedEntriesSegment = nextArena.allocate(
            (long) INITIAL_SORTED_CAPACITY * CullingLayouts.OPAQUE_SECTION_ENTRY_LAYOUT.byteSize(),
            CullingLayouts.SIMD_BYTE_ALIGNMENT
        );
        this.sortedSectionCount = 0;
        this.lastCamSectionX = Integer.MIN_VALUE;
        this.lastCamSectionZ = Integer.MIN_VALUE;
        this.lastRadius = -1;
        this.lastLoadedChunksCount = -1;
        this.lastStampGameTime = Long.MIN_VALUE;
        this.lastWindowChunkStamp = 0L;
        this.indexDirty = true;
        if (prev != null) {
            prev.clean();
        }
    }

    public static int voxelBitIndex(int vx, int vy, int vz) {
        return (vx & 15) | ((vz & 15) << 4) | ((vy & 15) << 8);
    }

    public static void setOpaqueVoxelBit(MemorySegment words64, int vx, int vy, int vz) {
        int bit = voxelBitIndex(vx, vy, vz);
        long off = (long) (bit >>> 6) * Long.BYTES;
        long cur = words64.get(ValueLayout.JAVA_LONG, off);
        words64.set(ValueLayout.JAVA_LONG, off, cur | (1L << (bit & 63)));
    }

    public static boolean testOpaqueVoxelBit(MemorySegment words64, int vx, int vy, int vz) {
        int bit = voxelBitIndex(vx, vy, vz);
        long off = (long) (bit >>> 6) * Long.BYTES;
        long cur = words64.get(ValueLayout.JAVA_LONG, off);
        return ((cur >>> (bit & 63)) & 1L) != 0L;
    }

    public synchronized void setLevel(ClientLevel newLevel) {
        clearFastSnapshot();
        this.mutationEpoch++;
        if (newLevel == null) {
            this.boundLevel = null;
            close();
            return;
        }
        if (this.arena == null || this.boundLevel != newLevel) {
            initGeneration();
        }
        this.boundLevel = newLevel;
    }

    public synchronized void invalidateAll() {
        clearFastSnapshot();
        this.mutationEpoch++;
        if (this.arena == null) {
            return;
        }
        for (CachedSection entry : sections.values()) {
            releaseSlot(entry);
        }
        sections.clear();
        dirtySections.clear();
        sortedSectionCount = 0;
        lastStampGameTime = Long.MIN_VALUE;
        lastWindowChunkStamp = 0L;
        indexDirty = true;
    }

    public synchronized void markSectionDirty(int sectionX, int sectionY, int sectionZ) {
        clearFastSnapshot();
        this.mutationEpoch++;
        if (this.arena == null) {
            return;
        }
        long key = SectionPos.asLong(sectionX, sectionY, sectionZ);
        dirtySections.add(key);
    }

    public synchronized void markBlockDirty(BlockPos pos) {
        if (pos == null) {
            return;
        }
        markSectionDirty(
            SectionPos.blockToSectionCoord(pos.getX()),
            SectionPos.blockToSectionCoord(pos.getY()),
            SectionPos.blockToSectionCoord(pos.getZ())
        );
    }

    public int prepareForCameraFast(
        ClientLevel level,
        int camSectionX,
        int camSectionY,
        int camSectionZ,
        int viewDistance
    ) {
        if (level != null) {
            int radius = Math.clamp(viewDistance, 2, 10);
            long ep = this.mutationEpoch;
            if (ep == this.fastEpoch
                && level == this.fastLevel
                && camSectionX == this.fastCamSectionX
                && camSectionZ == this.fastCamSectionZ
                && radius == this.fastRadius
                && level.getGameTime() == this.fastGameTime
                && level.getChunkSource().getLoadedChunksCount() == this.fastLoadedChunks) {
                return this.fastSortedCount;
            }
        }
        return prepareForCamera(level, camSectionX, camSectionY, camSectionZ, viewDistance);
    }

    public MemorySegment sortedSectionsSegmentFast() {
        MemorySegment seg = this.fastSortedSegment;
        return seg != null ? seg : sortedSectionsSegment();
    }

    public synchronized int prepareForCamera(
        ClientLevel level,
        int camSectionX,
        int camSectionY,
        int camSectionZ,
        int viewDistance
    ) {
        if (level == null) {
            setLevel(null);
            return 0;
        }
        if (this.arena == null || this.boundLevel != level) {
            initGeneration();
            this.boundLevel = level;
        }

        long epochNow = this.mutationEpoch;
        int radius = Math.clamp(viewDistance, 2, 10);
        ClientChunkCache chunkSource = level.getChunkSource();
        int loadedChunks = chunkSource.getLoadedChunksCount();
        long gameTime = level.getGameTime();

        int minCx = camSectionX - radius;
        int maxCx = camSectionX + radius;
        int minCz = camSectionZ - radius;
        int maxCz = camSectionZ + radius;

        boolean windowMoved = camSectionX != lastCamSectionX
            || camSectionZ != lastCamSectionZ
            || radius != lastRadius;
        boolean countChanged = loadedChunks != lastLoadedChunksCount;
        boolean chunksChanged = countChanged;
        long currentStamp = lastWindowChunkStamp;
        if (windowMoved || countChanged || indexDirty || gameTime != lastStampGameTime) {
            currentStamp = computeWindowChunkStamp(chunkSource, minCx, maxCx, minCz, maxCz);
            lastStampGameTime = gameTime;
            if (currentStamp != lastWindowChunkStamp) {
                chunksChanged = true;
            }
        }

        if (!windowMoved && !chunksChanged && dirtySections.isEmpty() && !indexDirty) {
            publishFastSnapshot(epochNow, level, gameTime, camSectionX, camSectionZ, radius, loadedChunks);
            return sortedSectionCount;
        }

        int minSecY = level.getMinSectionY();
        int secCountY = level.getSectionsCount();

        if (!windowMoved && !chunksChanged && !indexDirty) {
            long[] dirtyArr = dirtySections.toLongArray();
            dirtySections.clear();
            boolean pointerChanged = false;
            for (long key : dirtyArr) {
                int sx = SectionPos.x(key);
                int sy = SectionPos.y(key);
                int sz = SectionPos.z(key);
                if (sx < minCx || sx > maxCx || sz < minCz || sz > maxCz) {
                    CachedSection removed = sections.remove(key);
                    if (removed != null) {
                        releaseSlot(removed);
                        indexDirty = true;
                    }
                    continue;
                }
                int secIdx = sy - minSecY;
                if (secIdx < 0 || secIdx >= secCountY) {
                    continue;
                }
                LevelChunk chunk = chunkSource.getChunk(sx, sz, ChunkStatus.FULL, false);
                if (chunk == null || chunk.isEmpty()) {
                    CachedSection removed = sections.remove(key);
                    if (removed != null) {
                        releaseSlot(removed);
                        indexDirty = true;
                    }
                    continue;
                }
                CachedSection existing = sections.get(key);
                if (existing == null) {
                    existing = new CachedSection();
                    sections.put(key, existing);
                    indexDirty = true;
                }
                MemorySegment prevPtr = existing.wordsPtr;
                rebuildSectionBitboard(chunk, chunk.getSection(secIdx), sx, sy, sz, existing);
                if (prevPtr == null || prevPtr.address() != existing.wordsPtr.address()) {
                    pointerChanged = true;
                }
            }
            if (!indexDirty) {
                if (pointerChanged) {
                    rewriteSortedPointers();
                }
                publishFastSnapshot(epochNow, level, gameTime, camSectionX, camSectionZ, radius, loadedChunks);
                return sortedSectionCount;
            }
        }

        if (windowMoved) {
            var it = sections.long2ObjectEntrySet().fastIterator();
            while (it.hasNext()) {
                var e = it.next();
                long key = e.getLongKey();
                int sx = SectionPos.x(key);
                int sz = SectionPos.z(key);
                if (sx < minCx || sx > maxCx || sz < minCz || sz > maxCz) {
                    releaseSlot(e.getValue());
                    it.remove();
                }
            }
        }

        int count = 0;
        int maxPossible = (maxCx - minCx + 1) * (maxCz - minCz + 1) * secCountY;
        if (activeKeys.length < maxPossible) {
            activeKeys = new long[Math.max(maxPossible, activeKeys.length << 1)];
        }

        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                LevelChunk chunk = chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false);
                if (chunk == null || chunk.isEmpty()) {
                    for (int idx = 0; idx < secCountY; idx++) {
                        long k = SectionPos.asLong(cx, minSecY + idx, cz);
                        CachedSection removed = sections.remove(k);
                        if (removed != null) {
                            releaseSlot(removed);
                        }
                    }
                    continue;
                }
                LevelChunkSection[] chunkSections = chunk.getSections();
                int limit = Math.min(secCountY, chunkSections.length);
                for (int idx = 0; idx < limit; idx++) {
                    int sy = minSecY + idx;
                    long key = SectionPos.asLong(cx, sy, cz);
                    CachedSection entry = sections.get(key);
                    boolean needsRebuild = dirtySections.remove(key);
                    if (entry == null) {
                        entry = new CachedSection();
                        sections.put(key, entry);
                        needsRebuild = true;
                    }
                    if (needsRebuild || entry.wordsPtr == null) {
                        rebuildSectionBitboard(chunk, chunkSections[idx], cx, sy, cz, entry);
                    }
                    activeKeys[count++] = key;
                }
            }
        }

        dirtySections.clear();
        Arrays.sort(activeKeys, 0, count);
        ensureSortedSegmentCapacity(count);
        for (int i = 0; i < count; i++) {
            long key = activeKeys[i];
            CachedSection entry = sections.get(key);
            long base = (long) i * 16L;
            sortedEntriesSegment.set(ValueLayout.JAVA_LONG, base, key);
            sortedEntriesSegment.set(ValueLayout.ADDRESS, base + 8L, entry.wordsPtr);
        }

        this.sortedSectionCount = count;
        this.lastCamSectionX = camSectionX;
        this.lastCamSectionZ = camSectionZ;
        this.lastRadius = radius;
        this.lastLoadedChunksCount = loadedChunks;
        this.lastWindowChunkStamp = currentStamp;
        this.lastStampGameTime = gameTime;
        this.indexDirty = false;
        publishFastSnapshot(epochNow, level, gameTime, camSectionX, camSectionZ, radius, loadedChunks);
        return count;
    }

    private static long computeWindowChunkStamp(
        ClientChunkCache chunkSource,
        int minCx,
        int maxCx,
        int minCz,
        int maxCz
    ) {
        long h = 0xCBF29CE484222325L;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                LevelChunk chunk = chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false);
                int id = (chunk != null && !chunk.isEmpty()) ? System.identityHashCode(chunk) : 0;
                h ^= id;
                h *= 0x100000001B3L;
            }
        }
        return h;
    }

    private void rewriteSortedPointers() {
        for (int i = 0; i < sortedSectionCount; i++) {
            long base = (long) i * 16L;
            long key = sortedEntriesSegment.get(ValueLayout.JAVA_LONG, base);
            CachedSection entry = sections.get(key);
            MemorySegment ptr = (entry != null && entry.wordsPtr != null) ? entry.wordsPtr : zeroWords;
            sortedEntriesSegment.set(ValueLayout.ADDRESS, base + 8L, ptr);
        }
    }

    private void ensureSortedSegmentCapacity(int required) {
        if (required <= sortedEntriesCapacity) {
            return;
        }
        int next = sortedEntriesCapacity;
        while (next < required) {
            next <<= 1;
        }
        sortedEntriesSegment = arena.allocate(
            (long) next * CullingLayouts.OPAQUE_SECTION_ENTRY_LAYOUT.byteSize(),
            CullingLayouts.SIMD_BYTE_ALIGNMENT
        );
        sortedEntriesCapacity = next;
    }

    private void rebuildSectionBitboard(
        LevelChunk chunk,
        LevelChunkSection section,
        int sx,
        int sy,
        int sz,
        CachedSection target
    ) {
        if (section == null || section.hasOnlyAir()) {
            releaseSlot(target);
            target.wordsPtr = zeroWords;
            return;
        }

        Arrays.fill(scratchWords, 0L);
        boolean anyOpaque = false;
        int baseX = sx << 4;
        int baseY = sy << 4;
        int baseZ = sz << 4;

        for (int ly = 0; ly < 16; ly++) {
            int yShift = ly << 8;
            int worldY = baseY + ly;
            for (int lz = 0; lz < 16; lz++) {
                int yzShift = yShift | (lz << 4);
                int worldZ = baseZ + lz;
                for (int lx = 0; lx < 16; lx++) {
                    BlockState state = section.getBlockState(lx, ly, lz);
                    if (state.isSolidRender()) {
                        scratchPos.set(baseX + lx, worldY, worldZ);
                        if (state.isCollisionShapeFullBlock(chunk, scratchPos)) {
                            int bit = yzShift | lx;
                            scratchWords[bit >>> 6] |= (1L << (bit & 63));
                            anyOpaque = true;
                        }
                    }
                }
            }
        }

        if (!anyOpaque) {
            releaseSlot(target);
            target.wordsPtr = zeroWords;
            return;
        }

        if (target.slotId < 0) {
            target.slotId = acquireSlotId();
            target.wordsPtr = slotSegment(target.slotId);
        }
        MemorySegment.copy(scratchWords, 0, target.wordsPtr, ValueLayout.JAVA_LONG, 0L, 64);
    }

    private int acquireSlotId() {
        if (!freeSlots.isEmpty()) {
            return freeSlots.popInt();
        }
        int id = nextSlotId++;
        int pageIdx = id / SLOTS_PER_PAGE;
        while (slotPages.size() <= pageIdx) {
            MemorySegment page = arena.allocate(
                (long) SLOTS_PER_PAGE * SLOT_BYTE_SIZE,
                CullingLayouts.SIMD_BYTE_ALIGNMENT
            );
            slotPages.add(page);
        }
        return id;
    }

    private MemorySegment slotSegment(int slotId) {
        int pageIdx = slotId / SLOTS_PER_PAGE;
        long byteOffset = (long) (slotId % SLOTS_PER_PAGE) * SLOT_BYTE_SIZE;
        return slotPages.get(pageIdx).asSlice(byteOffset, SLOT_BYTE_SIZE);
    }

    private void releaseSlot(CachedSection section) {
        if (section.slotId >= 0) {
            freeSlots.push(section.slotId);
            section.slotId = -1;
        }
        section.wordsPtr = zeroWords;
    }

    public synchronized MemorySegment sortedSectionsSegment() {
        return sortedEntriesSegment != null ? sortedEntriesSegment : MemorySegment.NULL;
    }

    public synchronized int sortedSectionCount() {
        return sortedSectionCount;
    }

    @Override
    public synchronized void close() {
        clearFastSnapshot();
        this.mutationEpoch++;
        Cleaner.Cleanable c = this.cleanable;
        this.cleanable = null;
        this.arena = null;
        this.zeroWords = null;
        this.slotPages.clear();
        this.freeSlots.clear();
        this.sections.clear();
        this.dirtySections.clear();
        this.sortedEntriesSegment = null;
        this.sortedSectionCount = 0;
        if (c != null) {
            c.clean();
        }
    }
}
