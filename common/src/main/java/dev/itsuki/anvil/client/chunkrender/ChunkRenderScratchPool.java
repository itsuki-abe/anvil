package dev.itsuki.anvil.client.chunkrender;

import dev.itsuki.anvil.client.platform.ClientPlatformHooks;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.phys.shapes.Shapes;
import org.joml.Vector3fc;

public final class ChunkRenderScratchPool {
    private static final int INITIAL_QUAD_CAPACITY = 4096;
    private static final int INITIAL_MESH_QUAD_CAPACITY = 4096;
    private static final int INITIAL_SLOT_CAPACITY = 256;
    private static final int IDENTITY_TABLE_SIZE = 1024;
    private static final int IDENTITY_TABLE_MASK = IDENTITY_TABLE_SIZE - 1;
    private static final int STATE_CACHE_SIZE = 512;
    private static final int STATE_CACHE_MASK = STATE_CACHE_SIZE - 1;
    private static final Direction[] DIRECTIONS = Direction.values();

    static final long SLOT_META_STANDARD_BIT = 1L << 24;
    static final long SLOT_META_SHADE_OVERRIDE_BIT = 1L << 25;

    private static final ThreadLocal<ThreadScratch> LOCAL = ThreadLocal.withInitial(ThreadScratch::new);

    private ChunkRenderScratchPool() {}

    public static ThreadScratch current() {
        return LOCAL.get();
    }

    public static final class ThreadScratch {
        private final Arena autoArena;
        private final MemorySegment opaqueWordsSegment;
        private final MemorySegment visGraphConfigSegment;
        private final MemorySegment visibilityMaskSegment;
        private final MemorySegment quadSortConfigSegment;
        private final MemorySegment statsSegment;

        private MemorySegment centroidsSegment;
        private int centroidsFloatCapacity;

        private MemorySegment scratchKeysSegment;
        private int scratchKeyU64Capacity;

        private MemorySegment indexBytesSegment;
        private int indexByteCapacity;

        final MemorySegment voxelFlags8000Segment;
        final MemorySegment voxelShade8000Segment;
        final MemorySegment voxelLight8000Segment;
        final MemorySegment meshSectionConfigSegment;
        final MemorySegment meshSectionStatsSegment;
        final MemorySegment emittedFaces3Segment;
        final MemorySegment uniqueCounts3Segment;

        MemorySegment meshQuadsInSegment;
        int meshQuadCapacity;

        final MemorySegment[] outFaceBufSegments = new MemorySegment[3];
        final MemorySegment[] outUniqueQuadSlotSegments = new MemorySegment[3];
        final int[] layerFaceCapacities = new int[3];

        MemorySegment dedupTable3xSegment;
        int dedupStrideCapacity;

        MemorySegment slotVertBitsSegment;
        BakedQuad[] stagedSlotQuads;
        long[] stagedSlotMeta;
        int slotCapacity;
        int uniqueStagedQuadCount;

        final BakedQuad[] idTableQuads = new BakedQuad[IDENTITY_TABLE_SIZE];
        final int[] idTableSlots = new int[IDENTITY_TABLE_SIZE];
        final int[] idTableStamps = new int[IDENTITY_TABLE_SIZE];
        final Object2IntOpenHashMap<BakedQuad> valueSlotMap = new Object2IntOpenHashMap<>(128);

        final BlockState[] stateCacheKeys = new BlockState[STATE_CACHE_SIZE];
        final short[] stateCacheFlags = new short[STATE_CACHE_SIZE];

        final BlockState[] neighborhoodStates = new BlockState[ChunkRenderLayouts.ANVIL_MESH_GRID_VOLUME];
        final short[] neighborhoodFlags = new short[ChunkRenderLayouts.ANVIL_MESH_GRID_VOLUME];
        final int[] voxelLightStamps = new int[ChunkRenderLayouts.ANVIL_MESH_GRID_VOLUME];

        final long[] opaqueWords64 = new long[ChunkRenderLayouts.VISGRAPH_WORD_COUNT];
        final BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos lightPos = new BlockPos.MutableBlockPos();
        final RandomSource random = RandomSource.createThreadLocalInstance(0L);
        final List<BlockStateModelPart> parts = new it.unimi.dsi.fastutil.objects.ObjectArrayList<>(4);

        int[] exoticFallbackCoords = new int[32];
        int exoticFallbackCount;

        List<BlockTintSource> currentTintSources;
        int cachedTintIndex = -1;
        int cachedTintColor = -1;

        private int sectionStampCounter = 1;
        private int currentSectionStamp = 1;
        private LayerLightEventListener blockLightListener;
        private LayerLightEventListener skyLightListener;

        private ThreadScratch() {
            Arena auto = Arena.ofAuto();
            this.autoArena = auto;
            long align = ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT;
            this.opaqueWordsSegment = auto.allocate((long) ChunkRenderLayouts.VISGRAPH_WORD_COUNT * Long.BYTES, align);
            this.visGraphConfigSegment = auto.allocate(ChunkRenderLayouts.VISGRAPH_CONFIG_LAYOUT.byteSize(), align);
            this.visibilityMaskSegment = auto.allocate(Long.BYTES, align);
            this.quadSortConfigSegment = auto.allocate(ChunkRenderLayouts.QUAD_SORT_CONFIG_LAYOUT.byteSize(), align);
            this.statsSegment = auto.allocate(ChunkRenderLayouts.CHUNK_RENDER_STATS_LAYOUT.byteSize(), align);

            this.centroidsFloatCapacity = INITIAL_QUAD_CAPACITY * 3;
            this.centroidsSegment = auto.allocate((long) this.centroidsFloatCapacity * Float.BYTES, align);

            this.scratchKeyU64Capacity = INITIAL_QUAD_CAPACITY * 2;
            this.scratchKeysSegment = auto.allocate((long) this.scratchKeyU64Capacity * Long.BYTES, align);

            this.indexByteCapacity = INITIAL_QUAD_CAPACITY * 6 * Short.BYTES;
            this.indexBytesSegment = auto.allocate(this.indexByteCapacity, align);

            this.voxelFlags8000Segment = auto.allocate((long) ChunkRenderLayouts.ANVIL_MESH_GRID_VOLUME * Short.BYTES, align);
            this.voxelShade8000Segment = auto.allocate((long) ChunkRenderLayouts.ANVIL_MESH_GRID_VOLUME * Integer.BYTES, align);
            this.voxelLight8000Segment = auto.allocate((long) ChunkRenderLayouts.ANVIL_MESH_GRID_VOLUME * Integer.BYTES, align);
            this.meshSectionConfigSegment = auto.allocate(ChunkRenderLayouts.MESH_SECTION_CONFIG_LAYOUT.byteSize(), align);
            this.meshSectionStatsSegment = auto.allocate(ChunkRenderLayouts.MESH_SECTION_STATS_LAYOUT.byteSize(), align);
            this.emittedFaces3Segment = auto.allocate(3L * Integer.BYTES, align);
            this.uniqueCounts3Segment = auto.allocate(3L * Integer.BYTES, align);

            this.meshQuadCapacity = INITIAL_MESH_QUAD_CAPACITY;
            this.meshQuadsInSegment = auto.allocate((long) this.meshQuadCapacity * ChunkRenderLayouts.MESH_QUAD_INPUT_LAYOUT.byteSize(), align);

            for (int l = 0; l < 3; l++) {
                int initLayerCap = l == 2 ? 1024 : 4096;
                this.layerFaceCapacities[l] = initLayerCap;
                this.outFaceBufSegments[l] = auto.allocate((long) initLayerCap * 32L, align);
                this.outUniqueQuadSlotSegments[l] = auto.allocate((long) initLayerCap * Integer.BYTES, align);
            }

            this.dedupStrideCapacity = INITIAL_SLOT_CAPACITY;
            this.dedupTable3xSegment = auto.allocate(3L * this.dedupStrideCapacity * Integer.BYTES, align);

            this.slotCapacity = INITIAL_SLOT_CAPACITY;
            this.slotVertBitsSegment = auto.allocate((long) this.slotCapacity * 48L, align);
            this.stagedSlotQuads = new BakedQuad[this.slotCapacity];
            this.stagedSlotMeta = new long[this.slotCapacity];

            this.valueSlotMap.defaultReturnValue(-1);
        }

        public MemorySegment opaqueWordsSegment() {
            return opaqueWordsSegment;
        }

        public MemorySegment visGraphConfigSegment() {
            return visGraphConfigSegment;
        }

        public MemorySegment visibilityMaskSegment() {
            return visibilityMaskSegment;
        }

        public MemorySegment quadSortConfigSegment() {
            return quadSortConfigSegment;
        }

        public MemorySegment statsSegment() {
            return statsSegment;
        }

        public MemorySegment ensureCentroidsFloatCapacity(int requiredFloats) {
            if (requiredFloats <= centroidsFloatCapacity) {
                return centroidsSegment;
            }
            int nextCap = growCapacity(centroidsFloatCapacity, requiredFloats);
            this.centroidsSegment = autoArena.allocate(
                (long) nextCap * Float.BYTES,
                ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT
            );
            this.centroidsFloatCapacity = nextCap;
            return this.centroidsSegment;
        }

        public MemorySegment ensureScratchKeysU64Capacity(int requiredU64s) {
            if (requiredU64s <= scratchKeyU64Capacity) {
                return scratchKeysSegment;
            }
            int nextCap = growCapacity(scratchKeyU64Capacity, requiredU64s);
            this.scratchKeysSegment = autoArena.allocate(
                (long) nextCap * Long.BYTES,
                ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT
            );
            this.scratchKeyU64Capacity = nextCap;
            return this.scratchKeysSegment;
        }

        public MemorySegment ensureIndexBytesCapacity(int requiredBytes) {
            if (requiredBytes <= indexByteCapacity) {
                return indexBytesSegment;
            }
            int nextCap = growCapacity(indexByteCapacity, requiredBytes);
            this.indexBytesSegment = autoArena.allocate(
                nextCap,
                ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT
            );
            this.indexByteCapacity = nextCap;
            return this.indexBytesSegment;
        }

        long[] resetAndGetOpaqueWords() {
            Arrays.fill(this.opaqueWords64, 0L);
            return this.opaqueWords64;
        }

        void beginSection(BlockAndTintGetter region) {
            int next = this.sectionStampCounter + 1;
            if (next <= 0) {
                Arrays.fill(this.voxelLightStamps, 0);
                Arrays.fill(this.idTableStamps, 0);
                next = 1;
            }
            this.sectionStampCounter = next;
            this.currentSectionStamp = next;
            this.uniqueStagedQuadCount = 0;
            this.exoticFallbackCount = 0;
            this.valueSlotMap.clear();
            LevelLightEngine le = region.getLightEngine();
            this.blockLightListener = le.getLayerListener(LightLayer.BLOCK);
            this.skyLightListener = le.getLayerListener(LightLayer.SKY);
        }

        void finishSectionCleanup() {
            if (this.uniqueStagedQuadCount > 0) {
                Arrays.fill(this.stagedSlotQuads, 0, this.uniqueStagedQuadCount, null);
                this.uniqueStagedQuadCount = 0;
            }
            this.valueSlotMap.clear();
            this.parts.clear();
            this.currentTintSources = null;
            this.blockLightListener = null;
            this.skyLightListener = null;
        }

        MemorySegment ensureMeshQuadInputCapacity(int requiredQuads) {
            if (requiredQuads <= this.meshQuadCapacity) {
                return this.meshQuadsInSegment;
            }
            int nextCap = growCapacity(this.meshQuadCapacity, requiredQuads);
            MemorySegment grown = autoArena.allocate(
                (long) nextCap * ChunkRenderLayouts.MESH_QUAD_INPUT_LAYOUT.byteSize(),
                ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT
            );
            MemorySegment.copy(this.meshQuadsInSegment, 0L, grown, 0L, (long) this.meshQuadCapacity * 88L);
            this.meshQuadsInSegment = grown;
            this.meshQuadCapacity = nextCap;
            return grown;
        }

        void ensureLayerOutputCapacity(int layer, int requiredFaces) {
            if (requiredFaces <= this.layerFaceCapacities[layer]) {
                return;
            }
            int nextCap = growCapacity(this.layerFaceCapacities[layer], requiredFaces);
            this.outFaceBufSegments[layer] = autoArena.allocate((long) nextCap * 32L, ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT);
            this.outUniqueQuadSlotSegments[layer] = autoArena.allocate((long) nextCap * Integer.BYTES, ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT);
            this.layerFaceCapacities[layer] = nextCap;
        }

        MemorySegment prepareDedupTable3x(int stride) {
            int reqStride = Math.max(1, stride);
            if (reqStride > this.dedupStrideCapacity) {
                int nextCap = growCapacity(this.dedupStrideCapacity, reqStride);
                this.dedupTable3xSegment = autoArena.allocate(
                    3L * nextCap * Integer.BYTES,
                    ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT
                );
                this.dedupStrideCapacity = nextCap;
            }
            this.dedupTable3xSegment.asSlice(0L, 3L * reqStride * Integer.BYTES).fill((byte) 0xFF);
            return this.dedupTable3xSegment;
        }

        private void ensureSlotCapacity(int requiredSlots) {
            if (requiredSlots <= this.slotCapacity) {
                return;
            }
            int nextCap = growCapacity(this.slotCapacity, requiredSlots);
            MemorySegment grownVerts = autoArena.allocate((long) nextCap * 48L, ChunkRenderLayouts.SIMD_BYTE_ALIGNMENT);
            MemorySegment.copy(this.slotVertBitsSegment, 0L, grownVerts, 0L, (long) this.uniqueStagedQuadCount * 48L);
            this.slotVertBitsSegment = grownVerts;
            this.stagedSlotQuads = Arrays.copyOf(this.stagedSlotQuads, nextCap);
            this.stagedSlotMeta = Arrays.copyOf(this.stagedSlotMeta, nextCap);
            this.slotCapacity = nextCap;
        }

        int internBakedQuad(BakedQuad quad, ClientPlatformHooks hooks) {
            int stamp = this.currentSectionStamp;
            int h = mixHash(System.identityHashCode(quad)) & IDENTITY_TABLE_MASK;
            for (int probe = 0; probe < 4; probe++) {
                int idx = (h + probe) & IDENTITY_TABLE_MASK;
                if (this.idTableStamps[idx] == stamp) {
                    if (this.idTableQuads[idx] == quad) {
                        return this.idTableSlots[idx];
                    }
                } else {
                    int slot = internSlowValuePath(quad, hooks);
                    this.idTableStamps[idx] = stamp;
                    this.idTableQuads[idx] = quad;
                    this.idTableSlots[idx] = slot;
                    return slot;
                }
            }
            int slot = internSlowValuePath(quad, hooks);
            this.idTableStamps[h] = stamp;
            this.idTableQuads[h] = quad;
            this.idTableSlots[h] = slot;
            return slot;
        }

        private int internSlowValuePath(BakedQuad quad, ClientPlatformHooks hooks) {
            int nextSlot = this.uniqueStagedQuadCount;
            int existing = this.valueSlotMap.putIfAbsent(quad, nextSlot);
            if (existing != -1) {
                return existing;
            }
            ensureSlotCapacity(nextSlot + 1);
            this.stagedSlotQuads[nextSlot] = quad;

            BakedQuad.MaterialInfo mat = quad.materialInfo();
            Direction dir = quad.direction();
            int nominalDir = dir != null ? dir.get3DDataValue() : 0;
            Direction shadeOv = mat != null ? mat.shadeDirectionOverride() : null;
            int shadeDir = shadeOv != null ? shadeOv.get3DDataValue() : nominalDir;
            ChunkSectionLayer layer = mat != null ? mat.layer() : null;
            int layerOrd = layer != null ? layer.ordinal() : 0;
            int emission = mat != null ? (mat.lightEmission() & 0xFF) : 0;
            int tintIdx = mat != null ? mat.tintIndex() : -1;
            boolean standard = hooks.isStandardVanillaQuad(quad);

            long meta = (nominalDir & 7L)
                | ((shadeDir & 7L) << 3)
                | ((layerOrd & 3L) << 6)
                | ((long) emission << 8)
                | (standard ? SLOT_META_STANDARD_BIT : 0L)
                | (shadeOv != null ? SLOT_META_SHADE_OVERRIDE_BIT : 0L)
                | ((long) tintIdx << 32);
            this.stagedSlotMeta[nextSlot] = meta;

            long vOff = (long) nextSlot * 48L;
            for (int v = 0; v < 4; v++) {
                Vector3fc p = quad.position(v);
                this.slotVertBitsSegment.set(ValueLayout.JAVA_INT, vOff + (long) v * 12L, Float.floatToRawIntBits(p.x()));
                this.slotVertBitsSegment.set(ValueLayout.JAVA_INT, vOff + (long) v * 12L + 4L, Float.floatToRawIntBits(p.y()));
                this.slotVertBitsSegment.set(ValueLayout.JAVA_INT, vOff + (long) v * 12L + 8L, Float.floatToRawIntBits(p.z()));
            }

            this.uniqueStagedQuadCount = nextSlot + 1;
            return nextSlot;
        }

        short resolveVoxelFlags(BlockState state, BlockAndTintGetter region, int wx, int wy, int wz) {
            boolean cacheable = !state.hasLargeCollisionShape();
            if (cacheable) {
                int slot = mixHash(System.identityHashCode(state)) & STATE_CACHE_MASK;
                if (this.stateCacheKeys[slot] == state) {
                    return this.stateCacheFlags[slot];
                }
                short computed = computeStaticFlags(state);
                this.stateCacheKeys[slot] = state;
                this.stateCacheFlags[slot] = computed;
                return computed;
            }
            return computeDynamicFlags(state, region, this.lightPos.set(wx, wy, wz));
        }

        private static short computeStaticFlags(BlockState state) {
            int f = 0;
            if (state.isLightPermeable()) {
                f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE;
            }
            if (state.isSolidRender()) {
                f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_SOLID_RENDER;
            }
            if (state.isCollisionShapeFullBlock(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) {
                f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_COLLISION_FULL_BLOCK;
            }
            if (state.emissiveRendering()) {
                f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_EMISSIVE;
            }
            for (int d = 0; d < 6; d++) {
                if (state.getFaceOcclusionShape(DIRECTIONS[d]) == Shapes.block()) {
                    f |= (1 << (ChunkRenderLayouts.ANVIL_VOXEL_OPAQUE_FACE_SHIFT + d));
                }
            }
            return (short) f;
        }

        private static short computeDynamicFlags(BlockState state, BlockAndTintGetter region, BlockPos pos) {
            int f = 0;
            if (state.isLightPermeable()) {
                f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE;
            }
            if (state.isSolidRender()) {
                f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_SOLID_RENDER;
            }
            if (state.isCollisionShapeFullBlock(region, pos)) {
                f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_COLLISION_FULL_BLOCK;
            }
            if (state.emissiveRendering()) {
                f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_EMISSIVE;
            }
            for (int d = 0; d < 6; d++) {
                if (state.getFaceOcclusionShape(DIRECTIONS[d]) == Shapes.block()) {
                    f |= (1 << (ChunkRenderLayouts.ANVIL_VOXEL_OPAQUE_FACE_SHIFT + d));
                }
            }
            return (short) f;
        }

        void ensureNeighborhood3x3x3Lit(
            int lx,
            int ly,
            int lz,
            int originX,
            int originY,
            int originZ,
            BlockAndTintGetter region,
            ClientPlatformHooks hooks
        ) {
            int stamp = this.currentSectionStamp;
            int baseGz = lz + 2;
            int baseGy = ly + 2;
            int baseGx = lx + 2;

            for (int dz = -1; dz <= 1; dz++) {
                int gz = baseGz + dz;
                int wz = originZ + lz + dz;
                int zRow = gz * 400;
                for (int dy = -1; dy <= 1; dy++) {
                    int gy = baseGy + dy;
                    int wy = originY + ly + dy;
                    int zyBase = zRow + gy * 20;
                    for (int dx = -1; dx <= 1; dx++) {
                        int gx = baseGx + dx;
                        int gIdx = zyBase + gx;
                        if (this.voxelLightStamps[gIdx] == stamp) {
                            continue;
                        }
                        this.voxelLightStamps[gIdx] = stamp;
                        populateSingleVoxelShadeAndLight(gIdx, originX + lx + dx, wy, wz, region, hooks);
                    }
                }
            }
        }

        private void populateSingleVoxelShadeAndLight(
            int gIdx,
            int wx,
            int wy,
            int wz,
            BlockAndTintGetter region,
            ClientPlatformHooks hooks
        ) {
            BlockState st = this.neighborhoodStates[gIdx];
            short fl = this.neighborhoodFlags[gIdx];
            BlockPos.MutableBlockPos pos = this.lightPos.set(wx, wy, wz);

            float shade = st.isAir()
                ? 1.0f
                : st.getShadeBrightness(region, pos);
            this.voxelShade8000Segment.set(ValueLayout.JAVA_INT, (long) gIdx << 2, Float.floatToRawIntBits(shade));

            int rawBlk = this.blockLightListener.getLightValue(pos);
            int rawSky = this.skyLightListener.getLightValue(pos);

            int selfLc;
            if ((fl & ChunkRenderLayouts.ANVIL_VOXEL_FLAG_EMISSIVE) != 0) {
                selfLc = LightCoordsUtil.FULL_BRIGHT;
            } else {
                int selfEm = hooks.getBlockLightEmission(st, region, pos);
                int effBlk = Math.max(rawBlk, selfEm);
                selfLc = (effBlk << 4) | (rawSky << 20);
            }

            int rawMsb = (rawBlk & 0x0F) | ((rawSky & 0x0F) << 4);
            this.voxelLight8000Segment.set(ValueLayout.JAVA_INT, (long) gIdx << 2, (selfLc & 0x00FF_00FF) | (rawMsb << 24));
        }

        void recordExoticFallbackBlock(int lx, int ly, int lz) {
            int idx = this.exoticFallbackCount;
            if (idx >= this.exoticFallbackCoords.length) {
                this.exoticFallbackCoords = Arrays.copyOf(this.exoticFallbackCoords, this.exoticFallbackCoords.length << 1);
            }
            this.exoticFallbackCoords[idx] = (lx & 15) | ((ly & 15) << 4) | ((lz & 15) << 8);
            this.exoticFallbackCount = idx + 1;
        }

        private static int mixHash(int h) {
            int x = h * 0x9E3779B9;
            return x ^ (x >>> 16);
        }

        private static int growCapacity(int current, int required) {
            int next = Math.max(64, current);
            while (next < required) {
                int doubled = next << 1;
                if (doubled <= 0) {
                    return required;
                }
                next = doubled;
            }
            return next;
        }
    }
}
