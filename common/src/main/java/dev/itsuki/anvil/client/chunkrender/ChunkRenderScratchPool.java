package dev.itsuki.anvil.client.chunkrender;

import dev.itsuki.anvil.client.platform.ClientPlatformHooks;
import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenCustomHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;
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

    private static final byte SKY_MODE_FALLBACK = 0;
    private static final byte SKY_MODE_CONSTANT_ZERO = 1;
    private static final byte SKY_MODE_FAST_CACHE = 2;

    static final long SLOT_META_STANDARD_BIT = 1L << 24;
    static final long SLOT_META_SHADE_OVERRIDE_BIT = 1L << 25;
    static final long SLOT_META_NO_NOMINAL_BIT = 1L << 26;
    static final long SLOT_META_OUTER_PLANE_BIT = 1L << 27;

    private static final class SkyLightHandles {
        static final MethodHandle MH_LIGHT_STORAGE;
        static final MethodHandle MH_VISIBLE_SECTION_DATA;
        static final MethodHandle MH_RAW_LAYER_MAP;
        static final MethodHandle MH_SKY_TOP_SECTIONS;
        static final MethodHandle MH_SKY_CURRENT_LOWEST_Y;
        static final boolean READY;

        static {
            MethodHandle lightStorage = null;
            MethodHandle visibleData = null;
            MethodHandle rawMap = null;
            MethodHandle topSections = null;
            MethodHandle currentLowestY = null;
            try {
                MethodHandles.Lookup lookup = MethodHandles.lookup();
                Field storageField = LightEngine.class.getDeclaredField("storage");
                storageField.setAccessible(true);
                lightStorage = lookup.unreflectGetter(storageField);

                Field visField = LayerLightSectionStorage.class.getDeclaredField("visibleSectionData");
                visField.setAccessible(true);
                visibleData = lookup.unreflectGetter(visField);

                Field mapField = DataLayerStorageMap.class.getDeclaredField("map");
                mapField.setAccessible(true);
                rawMap = lookup.unreflectGetter(mapField);

                Class<?> skyMapClass = Class.forName(
                    "net.minecraft.world.level.lighting.SkyLightSectionStorage$SkyDataLayerStorageMap",
                    false,
                    ChunkRenderScratchPool.class.getClassLoader()
                );
                Field topField = skyMapClass.getDeclaredField("topSections");
                topField.setAccessible(true);
                topSections = lookup.unreflectGetter(topField);

                Field lowField = skyMapClass.getDeclaredField("currentLowestY");
                lowField.setAccessible(true);
                currentLowestY = lookup.unreflectGetter(lowField);
            } catch (Throwable ignored) {
                lightStorage = null;
                visibleData = null;
                rawMap = null;
                topSections = null;
                currentLowestY = null;
            }
            MH_LIGHT_STORAGE = lightStorage;
            MH_VISIBLE_SECTION_DATA = visibleData;
            MH_RAW_LAYER_MAP = rawMap;
            MH_SKY_TOP_SECTIONS = topSections;
            MH_SKY_CURRENT_LOWEST_Y = currentLowestY;
            READY = lightStorage != null
                && visibleData != null
                && rawMap != null
                && topSections != null
                && currentLowestY != null;
        }
    }

    private static final Hash.Strategy<BakedQuad> TRAILER_QUAD_STRATEGY = new Hash.Strategy<>() {
        @Override
        public int hashCode(BakedQuad q) {
            if (q == null) {
                return 0;
            }
            int h = 1;
            for (int i = 0; i < 4; i++) {
                Vector3fc p = q.position(i);
                h = 31 * h + Float.floatToRawIntBits(p.x());
                h = 31 * h + Float.floatToRawIntBits(p.y());
                h = 31 * h + Float.floatToRawIntBits(p.z());
                h = 31 * h + Long.hashCode(q.packedUV(i));
            }
            return h;
        }

        @Override
        public boolean equals(BakedQuad a, BakedQuad b) {
            if (a == b) {
                return true;
            }
            if (a == null || b == null) {
                return false;
            }
            for (int i = 0; i < 4; i++) {
                Vector3fc pa = a.position(i);
                Vector3fc pb = b.position(i);
                if (Float.floatToRawIntBits(pa.x()) != Float.floatToRawIntBits(pb.x())
                    || Float.floatToRawIntBits(pa.y()) != Float.floatToRawIntBits(pb.y())
                    || Float.floatToRawIntBits(pa.z()) != Float.floatToRawIntBits(pb.z())
                    || a.packedUV(i) != b.packedUV(i)) {
                    return false;
                }
            }
            return true;
        }
    };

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
        int[] stagedTrailerSlots;
        int slotCapacity;
        int uniqueStagedQuadCount;

        final BakedQuad[] idTableQuads = new BakedQuad[IDENTITY_TABLE_SIZE];
        final int[] idTableSlots = new int[IDENTITY_TABLE_SIZE];
        final int[] idTableStamps = new int[IDENTITY_TABLE_SIZE];
        final Object2IntOpenHashMap<BakedQuad> valueSlotMap = new Object2IntOpenHashMap<>(128);
        final Object2IntOpenCustomHashMap<BakedQuad> trailerSlotMap = new Object2IntOpenCustomHashMap<>(128, TRAILER_QUAD_STRATEGY);

        final BlockState[] stateCacheKeys = new BlockState[STATE_CACHE_SIZE];
        final short[] stateCacheFlags = new short[STATE_CACHE_SIZE];

        final BlockState[] neighborhoodStates = new BlockState[ChunkRenderLayouts.ANVIL_MESH_GRID_VOLUME];
        final short[] neighborhoodFlags = new short[ChunkRenderLayouts.ANVIL_MESH_GRID_VOLUME];
        final int[] voxelLightStamps = new int[ChunkRenderLayouts.ANVIL_MESH_GRID_VOLUME];

        final int[] paletteUnpack4096 = new int[4096];
        final BlockState[] paletteResolvedStates = new BlockState[256];
        final short[] paletteResolvedFlags = new short[256];
        final byte[] paletteDynamicMask = new byte[256];

        final long[] opaqueWords64 = new long[ChunkRenderLayouts.VISGRAPH_WORD_COUNT];
        final BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos lightPos = new BlockPos.MutableBlockPos();
        final RandomSource random = RandomSource.createThreadLocalInstance(0L);
        final List<BlockStateModelPart> parts = new it.unimi.dsi.fastutil.objects.ObjectArrayList<>(4);
        final int[] stagingCounts = new int[4];
        final int[] activeCoords = new int[3];
        final int[] multiTintValues = new int[8];
        boolean fluidNonStandardAbort;

        int[] exoticFallbackCoords = new int[32];
        int exoticFallbackCount;

        List<BlockTintSource> currentTintSources;
        int cachedTintIndex = -1;
        int cachedTintColor = -1;

        private BlockState airState;
        private final DataLayer[] cachedBlockDataLayers = new DataLayer[27];
        private final byte[] cachedBlockDataLayerState = new byte[27];
        private boolean fastBlockDataLayers;

        private final DataLayer[] cachedSkyDataLayers = new DataLayer[27];
        private final byte[] cachedSkyDataLayerState = new byte[27];
        private final int[] cachedSkyColTopY = new int[9];
        private final byte[] cachedSkyColTopState = new byte[9];
        private Long2ObjectOpenHashMap<DataLayer> skyRawLayerMap;
        private Long2IntOpenHashMap skyTopSections;
        private int skyCurrentLowestY;
        private byte skyLightMode;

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
            this.emittedFaces3Segment = auto.allocate((long) ChunkRenderLayouts.ANVIL_MESH_EMITTED_BUCKETED_LEN * Integer.BYTES, align);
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
            this.stagedTrailerSlots = new int[this.slotCapacity];

            this.valueSlotMap.defaultReturnValue(-1);
            this.trailerSlotMap.defaultReturnValue(-1);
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

        @SuppressWarnings("unchecked")
        void beginSection(BlockAndTintGetter region) {
            if (this.airState == null) {
                this.airState = Blocks.AIR.defaultBlockState();
            }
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
            this.trailerSlotMap.clear();
            LevelLightEngine le = region.getLightEngine();
            this.blockLightListener = le.getLayerListener(LightLayer.BLOCK);
            this.skyLightListener = le.getLayerListener(LightLayer.SKY);
            this.fastBlockDataLayers = this.blockLightListener instanceof LightEngine<?, ?>;
            if (this.fastBlockDataLayers) {
                Arrays.fill(this.cachedBlockDataLayerState, (byte) 0);
            }

            this.skyLightMode = SKY_MODE_FALLBACK;
            if (this.skyLightListener == LayerLightEventListener.DummyLightLayerEventListener.INSTANCE) {
                this.skyLightMode = SKY_MODE_CONSTANT_ZERO;
            } else if (this.skyLightListener instanceof SkyLightEngine && SkyLightHandles.READY) {
                try {
                    Object storage = SkyLightHandles.MH_LIGHT_STORAGE.invoke(this.skyLightListener);
                    if (storage instanceof SkyLightSectionStorage) {
                        Object visData = SkyLightHandles.MH_VISIBLE_SECTION_DATA.invoke(storage);
                        if (visData != null) {
                            Long2ObjectOpenHashMap<DataLayer> rawMap =
                                (Long2ObjectOpenHashMap<DataLayer>) SkyLightHandles.MH_RAW_LAYER_MAP.invoke(visData);
                            Long2IntOpenHashMap topSecs =
                                (Long2IntOpenHashMap) SkyLightHandles.MH_SKY_TOP_SECTIONS.invoke(visData);
                            int lowestY = (int) SkyLightHandles.MH_SKY_CURRENT_LOWEST_Y.invoke(visData);
                            if (rawMap != null && topSecs != null) {
                                this.skyRawLayerMap = rawMap;
                                this.skyTopSections = topSecs;
                                this.skyCurrentLowestY = lowestY;
                                Arrays.fill(this.cachedSkyDataLayerState, (byte) 0);
                                Arrays.fill(this.cachedSkyColTopState, (byte) 0);
                                this.skyLightMode = SKY_MODE_FAST_CACHE;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    this.skyRawLayerMap = null;
                    this.skyTopSections = null;
                    this.skyLightMode = SKY_MODE_FALLBACK;
                }
            }
        }

        void finishSectionCleanup() {
            if (this.uniqueStagedQuadCount > 0) {
                Arrays.fill(this.stagedSlotQuads, 0, this.uniqueStagedQuadCount, null);
                this.uniqueStagedQuadCount = 0;
            }
            this.valueSlotMap.clear();
            this.trailerSlotMap.clear();
            this.parts.clear();
            this.currentTintSources = null;
            this.blockLightListener = null;
            this.skyLightListener = null;
            if (this.fastBlockDataLayers) {
                Arrays.fill(this.cachedBlockDataLayers, null);
                this.fastBlockDataLayers = false;
            }
            if (this.skyLightMode == SKY_MODE_FAST_CACHE) {
                Arrays.fill(this.cachedSkyDataLayers, null);
            }
            this.skyRawLayerMap = null;
            this.skyTopSections = null;
            this.skyLightMode = SKY_MODE_FALLBACK;
        }

        boolean isFastSkyLightActiveForTest() {
            return this.skyLightMode == SKY_MODE_FAST_CACHE;
        }

        int sampleRawSkyLightForTest(int nlx, int nly, int nlz, int wx, int wy, int wz, BlockPos pos) {
            return sampleRawSkyLight(nlx, nly, nlz, wx, wy, wz, pos);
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
            this.stagedTrailerSlots = Arrays.copyOf(this.stagedTrailerSlots, nextCap);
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

            int trailerSlot = nextSlot;
            if (hooks.activeTerrainLighterMode() == ChunkRenderLayouts.ANVIL_MESH_LIGHTER_FABRIC_INDIGO) {
                int existingTrailer = this.trailerSlotMap.putIfAbsent(quad, nextSlot);
                if (existingTrailer != -1) {
                    trailerSlot = existingTrailer;
                }
            }
            this.stagedTrailerSlots[nextSlot] = trailerSlot;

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

            boolean outerPlane = false;
            if (dir != null) {
                int axis = switch (nominalDir) {
                    case 0, 1 -> 1;
                    case 2, 3 -> 2;
                    default -> 0;
                };
                float target = (nominalDir & 1) != 0 ? 1.0f : 0.0f;
                outerPlane = true;
                for (int v = 0; v < 4; v++) {
                    Vector3fc p = quad.position(v);
                    float coord = axis == 0 ? p.x() : (axis == 1 ? p.y() : p.z());
                    if (coord != target) {
                        outerPlane = false;
                        break;
                    }
                }
            }

            long meta = (nominalDir & 7L)
                | ((shadeDir & 7L) << 3)
                | ((layerOrd & 3L) << 6)
                | ((long) emission << 8)
                | (standard ? SLOT_META_STANDARD_BIT : 0L)
                | (shadeOv != null ? SLOT_META_SHADE_OVERRIDE_BIT : 0L)
                | (dir == null ? SLOT_META_NO_NOMINAL_BIT : 0L)
                | (outerPlane ? SLOT_META_OUTER_PLANE_BIT : 0L)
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
            if (state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) {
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

        void ensureFacePlaneLit(
            int lx,
            int ly,
            int lz,
            int planeDir,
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
            int centerGIdx = (baseGz * 20 + baseGy) * 20 + baseGx;
            if (this.voxelLightStamps[centerGIdx] != stamp) {
                this.voxelLightStamps[centerGIdx] = stamp;
                populateSingleVoxelShadeAndLight(
                    centerGIdx,
                    lx,
                    ly,
                    lz,
                    originX + lx,
                    originY + ly,
                    originZ + lz,
                    region,
                    hooks
                );
            }

            int dxMin = planeDir == 5 ? 1 : -1;
            int dxMax = planeDir == 4 ? -1 : 1;
            int dyMin = planeDir == 1 ? 1 : -1;
            int dyMax = planeDir == 0 ? -1 : 1;
            int dzMin = planeDir == 3 ? 1 : -1;
            int dzMax = planeDir == 2 ? -1 : 1;

            for (int dz = dzMin; dz <= dzMax; dz++) {
                int nlz = lz + dz;
                int gz = baseGz + dz;
                int wz = originZ + nlz;
                int zRow = gz * 400;
                for (int dy = dyMin; dy <= dyMax; dy++) {
                    int nly = ly + dy;
                    int gy = baseGy + dy;
                    int wy = originY + nly;
                    int zyBase = zRow + gy * 20;
                    for (int dx = dxMin; dx <= dxMax; dx++) {
                        int nlx = lx + dx;
                        int gIdx = zyBase + baseGx + dx;
                        if (this.voxelLightStamps[gIdx] == stamp) {
                            continue;
                        }
                        this.voxelLightStamps[gIdx] = stamp;
                        populateSingleVoxelShadeAndLight(gIdx, nlx, nly, nlz, originX + nlx, wy, wz, region, hooks);
                    }
                }
            }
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
                int nlz = lz + dz;
                int gz = baseGz + dz;
                int wz = originZ + nlz;
                int zRow = gz * 400;
                for (int dy = -1; dy <= 1; dy++) {
                    int nly = ly + dy;
                    int gy = baseGy + dy;
                    int wy = originY + nly;
                    int zyBase = zRow + gy * 20;
                    for (int dx = -1; dx <= 1; dx++) {
                        int nlx = lx + dx;
                        int gIdx = zyBase + baseGx + dx;
                        if (this.voxelLightStamps[gIdx] == stamp) {
                            continue;
                        }
                        this.voxelLightStamps[gIdx] = stamp;
                        populateSingleVoxelShadeAndLight(gIdx, nlx, nly, nlz, originX + nlx, wy, wz, region, hooks);
                    }
                }
            }
        }

        private int sampleRawBlockLight(int nlx, int nly, int nlz, int wx, int wy, int wz, BlockPos pos) {
            if (!this.fastBlockDataLayers) {
                return this.blockLightListener.getLightValue(pos);
            }
            int subIdx = ((nlx >> 4) + 1) + ((nly >> 4) + 1) * 3 + ((nlz >> 4) + 1) * 9;
            byte state = this.cachedBlockDataLayerState[subIdx];
            DataLayer dl;
            if (state == 0) {
                dl = this.blockLightListener.getDataLayerData(SectionPos.of(wx >> 4, wy >> 4, wz >> 4));
                this.cachedBlockDataLayers[subIdx] = dl;
                state = dl != null ? (byte) 1 : (byte) 2;
                this.cachedBlockDataLayerState[subIdx] = state;
            } else {
                dl = this.cachedBlockDataLayers[subIdx];
            }
            return state == 1 ? dl.get(wx & 15, wy & 15, wz & 15) : 0;
        }

        private int sampleRawSkyLight(int nlx, int nly, int nlz, int wx, int wy, int wz, BlockPos pos) {
            byte mode = this.skyLightMode;
            if (mode == SKY_MODE_CONSTANT_ZERO) {
                return 0;
            }
            if (mode != SKY_MODE_FAST_CACHE) {
                return this.skyLightListener.getLightValue(pos);
            }
            int sx = (nlx >> 4) + 1;
            int sy = (nly >> 4) + 1;
            int sz = (nlz >> 4) + 1;
            int subIdx = sx + sy * 3 + sz * 9;
            byte state = this.cachedSkyDataLayerState[subIdx];
            DataLayer dl;
            if (state == 0) {
                int secX = wx >> 4;
                int secY = wy >> 4;
                int secZ = wz >> 4;
                int colIdx = sx + sz * 3;
                int topY;
                if (this.cachedSkyColTopState[colIdx] != 0) {
                    topY = this.cachedSkyColTopY[colIdx];
                } else {
                    topY = this.skyTopSections.get(SectionPos.getZeroNode(SectionPos.asLong(secX, secY, secZ)));
                    this.cachedSkyColTopY[colIdx] = topY;
                    this.cachedSkyColTopState[colIdx] = 1;
                }
                if (topY == this.skyCurrentLowestY || secY >= topY) {
                    dl = null;
                    state = 2;
                } else {
                    dl = this.skyRawLayerMap.get(SectionPos.asLong(secX, secY, secZ));
                    if (dl != null) {
                        state = 1;
                    } else {
                        int upY = secY + 1;
                        while (upY < topY) {
                            dl = this.skyRawLayerMap.get(SectionPos.asLong(secX, upY, secZ));
                            if (dl != null) {
                                break;
                            }
                            upY++;
                        }
                        state = dl != null ? (byte) 3 : (byte) 2;
                    }
                }
                this.cachedSkyDataLayers[subIdx] = dl;
                this.cachedSkyDataLayerState[subIdx] = state;
            } else {
                dl = this.cachedSkyDataLayers[subIdx];
            }
            if (state == 1) {
                return dl.get(wx & 15, wy & 15, wz & 15);
            }
            if (state == 3) {
                return dl.get(wx & 15, 0, wz & 15);
            }
            return 15;
        }

        private void populateSingleVoxelShadeAndLight(
            int gIdx,
            int nlx,
            int nly,
            int nlz,
            int wx,
            int wy,
            int wz,
            BlockAndTintGetter region,
            ClientPlatformHooks hooks
        ) {
            BlockState st = this.neighborhoodStates[gIdx];
            BlockPos.MutableBlockPos pos = this.lightPos.set(wx, wy, wz);
            long byteOff = (long) gIdx << 2;

            if (st == this.airState) {
                this.voxelShade8000Segment.set(ValueLayout.JAVA_INT, byteOff, 0x3F80_0000);
                int rawBlk = sampleRawBlockLight(nlx, nly, nlz, wx, wy, wz, pos);
                int rawSky = sampleRawSkyLight(nlx, nly, nlz, wx, wy, wz, pos);
                int selfLc = (rawBlk << 4) | (rawSky << 20);
                int rawMsb = (rawBlk & 0x0F) | ((rawSky & 0x0F) << 4);
                this.voxelLight8000Segment.set(ValueLayout.JAVA_INT, byteOff, selfLc | (rawMsb << 24));
                return;
            }

            short fl = this.neighborhoodFlags[gIdx];
            float shade = st.isAir()
                ? 1.0f
                : st.getShadeBrightness(region, pos);
            this.voxelShade8000Segment.set(ValueLayout.JAVA_INT, byteOff, Float.floatToRawIntBits(shade));

            int rawBlk = sampleRawBlockLight(nlx, nly, nlz, wx, wy, wz, pos);
            int rawSky = sampleRawSkyLight(nlx, nly, nlz, wx, wy, wz, pos);

            int selfLc;
            if ((fl & ChunkRenderLayouts.ANVIL_VOXEL_FLAG_EMISSIVE) != 0) {
                selfLc = LightCoordsUtil.FULL_BRIGHT;
            } else {
                int selfEm = hooks.getBlockLightEmission(st, region, pos);
                int effBlk = Math.max(rawBlk, selfEm);
                selfLc = (effBlk << 4) | (rawSky << 20);
            }

            int rawMsb = (rawBlk & 0x0F) | ((rawSky & 0x0F) << 4);
            this.voxelLight8000Segment.set(ValueLayout.JAVA_INT, byteOff, (selfLc & 0x00FF_00FF) | (rawMsb << 24));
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
