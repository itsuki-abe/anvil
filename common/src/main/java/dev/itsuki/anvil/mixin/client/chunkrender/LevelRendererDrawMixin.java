package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.itsuki.anvil.client.chunkrender.AnvilCachedLayerSlice;
import dev.itsuki.anvil.client.chunkrender.AnvilChunkRenderBridge;
import dev.itsuki.anvil.client.chunkrender.AnvilDynamicGpuDataAccess;
import dev.itsuki.anvil.client.chunkrender.AnvilRenderSectionEpochs;
import dev.itsuki.anvil.client.chunkrender.AnvilRenderSectionFastAccess;
import dev.itsuki.anvil.client.culling.AnvilCompiledSectionMeshAccess;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererDrawMixin {
    @Unique
    private static final ChunkSectionLayer[] ANVIL_CHUNK_LAYERS = ChunkSectionLayer.values();

    @Unique
    private static final int ANVIL_GAP_MERGE_THRESHOLD = Integer.getInteger("anvil.drawGapMergeThreshold", 16);

    @Unique
    private static volatile boolean anvil$groupHandlesInit;

    @Unique
    private static MethodHandle anvil$newChunkDrawGroup;

    @Unique
    private static MethodHandle anvil$getChunkDrawGroupDraws;

    @Shadow
    private SectionRenderDispatcher sectionRenderDispatcher;

    @Shadow
    @Final
    private OptionsRenderState optionsRenderState;

    @Shadow
    @Final
    private ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections;

    @Shadow
    @Final
    private LevelRenderState levelRenderState;

    @Shadow
    @Final
    private TextureManager textureManager;

    @Unique
    private final Int2ObjectOpenHashMap<Object> anvil$drawGroupMap = new Int2ObjectOpenHashMap<>(16);

    @Unique
    private final ArrayList<ArrayList<DynamicGpuData.IndexedDraw>> anvil$drawListPool = new ArrayList<>(16);

    @Unique
    private final ArrayList<AnvilDirectDrawGroup> anvil$directGroupPool = new ArrayList<>(16);

    @Unique
    private final int[][] anvil$layerKeys = new int[][] { new int[8], new int[8], new int[8] };

    @Unique
    @SuppressWarnings("unchecked")
    private final ArrayList<AnvilDirectDrawGroup>[] anvil$directLayerGroups = new ArrayList[] {
        new ArrayList<AnvilDirectDrawGroup>(4),
        new ArrayList<AnvilDirectDrawGroup>(4),
        new ArrayList<AnvilDirectDrawGroup>(4)
    };

    @Unique
    private ByteBuffer anvil$sectionInfoBuf = ByteBuffer.allocateDirect(2048 * 24).order(ByteOrder.nativeOrder());

    @Unique
    private ByteBuffer anvil$mdiCommandBuf = ByteBuffer.allocateDirect(4096 * 20).order(ByteOrder.nativeOrder());

    @Unique
    private final EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> anvil$reusableResultPerLayer =
        new EnumMap<>(ChunkSectionLayer.class);

    @Unique
    @SuppressWarnings("unchecked")
    private final ReferenceArrayList<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>[] anvil$reusableLayerDrawLists =
        new ReferenceArrayList[] {
            new ReferenceArrayList<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>(8),
            new ReferenceArrayList<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>(8),
            new ReferenceArrayList<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>(8)
        };

    @Unique
    private int[][] anvil$flatDrawData = new int[16][];

    @Unique
    private int[] anvil$flatDrawCounts = new int[16];

    @Unique
    private boolean[] anvil$flatReverse = new boolean[16];

    @Unique
    private boolean anvil$indirectCacheValid;

    @Unique
    private SectionRenderDispatcher anvil$cachedDispatcher;

    @Unique
    private int anvil$cachedVisibleSize;

    @Unique
    private int anvil$cachedGraphEpoch;

    @Unique
    private int anvil$cachedMeshEpoch;

    @Unique
    private int anvil$cachedUberEpoch;

    @Unique
    private int anvil$cachedCamSecX;

    @Unique
    private int anvil$cachedCamSecY;

    @Unique
    private int anvil$cachedCamSecZ;

    @Unique
    private boolean anvil$cachedUseBucketCull;

    @Unique
    private boolean anvil$cachedSortTranslucent;

    @Unique
    private boolean anvil$cachedAnyFading;

    @Unique
    private long anvil$cachedFadeInMs = -1L;

    @Unique
    private int anvil$cachedSectionInfoCount;

    @Unique
    private int anvil$cachedMaxIndices;

    @Unique
    private int anvil$cachedFlatIdx;

    @Unique
    private int anvil$cachedTotalDraws;


    @Unique
    private static final class AnvilDirectDrawGroup {
        GpuBufferSlice vertexBuffer;
        GpuBufferSlice indexBuffer;
        IndexType indexType;
        int[] drawData = new int[512 * 5];
        int drawCount;

        void reset(GpuBufferSlice vb, GpuBufferSlice ib, IndexType it) {
            this.vertexBuffer = vb;
            this.indexBuffer = ib;
            this.indexType = it;
            this.drawCount = 0;
        }

        void addDraw(int indexCount, int instanceCount, int firstIndex, int baseVertex, int baseInstance) {
            int offset = this.drawCount * 5;
            int[] arr = this.drawData;
            if (offset + 5 > arr.length) {
                arr = Arrays.copyOf(arr, arr.length << 1);
                this.drawData = arr;
            }
            arr[offset] = indexCount;
            arr[offset + 1] = instanceCount;
            arr[offset + 2] = firstIndex;
            arr[offset + 3] = baseVertex;
            arr[offset + 4] = baseInstance;
            this.drawCount++;
        }
    }

    @Unique
    private AnvilDirectDrawGroup anvil$borrowDirectGroup(int index, GpuBufferSlice vb, GpuBufferSlice ib, IndexType it) {
        ArrayList<AnvilDirectDrawGroup> pool = this.anvil$directGroupPool;
        AnvilDirectDrawGroup group;
        if (index < pool.size()) {
            group = pool.get(index);
        } else {
            group = new AnvilDirectDrawGroup();
            pool.add(group);
        }
        group.reset(vb, ib, it);
        return group;
    }

    @Unique
    private ByteBuffer anvil$ensureSectionInfoCapacity(int requiredSections) {
        int requiredBytes = requiredSections * 24;
        ByteBuffer buf = this.anvil$sectionInfoBuf;
        if (buf.capacity() < requiredBytes) {
            int newCap = Math.max(buf.capacity() << 1, requiredBytes);
            ByteBuffer grown = ByteBuffer.allocateDirect(newCap).order(ByteOrder.nativeOrder());
            if (requiredSections > 1) {
                int existingBytes = (requiredSections - 1) * 24;
                MemoryUtil.memCopy(MemoryUtil.memAddress(buf), MemoryUtil.memAddress(grown), existingBytes);
            }
            this.anvil$sectionInfoBuf = grown;
            return grown;
        }
        return buf;
    }

    @Unique
    private ByteBuffer anvil$ensureMdiCommandCapacity(int totalDraws) {
        int requiredBytes = Math.max(20, totalDraws * 20);
        ByteBuffer buf = this.anvil$mdiCommandBuf;
        if (buf.capacity() < requiredBytes) {
            int newCap = Math.max(buf.capacity() << 1, requiredBytes);
            buf = ByteBuffer.allocateDirect(newCap).order(ByteOrder.nativeOrder());
            this.anvil$mdiCommandBuf = buf;
        }
        return buf;
    }

    @Unique
    private void anvil$ensureFlatGroupCapacity(int count) {
        if (this.anvil$flatDrawData.length < count) {
            int newLen = Math.max(this.anvil$flatDrawData.length << 1, count);
            this.anvil$flatDrawData = Arrays.copyOf(this.anvil$flatDrawData, newLen);
            this.anvil$flatDrawCounts = Arrays.copyOf(this.anvil$flatDrawCounts, newLen);
            this.anvil$flatReverse = Arrays.copyOf(this.anvil$flatReverse, newLen);
        }
    }

    @Unique
    private static boolean anvil$ensureGroupHandles() {
        if (anvil$groupHandlesInit) {
            return anvil$newChunkDrawGroup != null && anvil$getChunkDrawGroupDraws != null;
        }
        try {
            Class<?> groupClass = Class.forName("net.minecraft.client.renderer.LevelRenderer$ChunkDrawGroup");
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            MethodHandle ctor = lookup.findConstructor(
                groupClass,
                MethodType.methodType(void.class, GpuBufferSlice.class, GpuBufferSlice.class, IndexType.class, List.class)
            ).asType(MethodType.methodType(Object.class, GpuBufferSlice.class, GpuBufferSlice.class, IndexType.class, List.class));
            MethodHandle drawsGetter = lookup.findVirtual(
                groupClass,
                "draws",
                MethodType.methodType(List.class)
            ).asType(MethodType.methodType(List.class, Object.class));
            anvil$newChunkDrawGroup = ctor;
            anvil$getChunkDrawGroupDraws = drawsGetter;
        } catch (Throwable ignored) {
            anvil$newChunkDrawGroup = null;
            anvil$getChunkDrawGroupDraws = null;
        }
        anvil$groupHandlesInit = true;
        return anvil$newChunkDrawGroup != null && anvil$getChunkDrawGroupDraws != null;
    }

    @Unique
    private ArrayList<DynamicGpuData.IndexedDraw> anvil$borrowDrawList(int index) {
        ArrayList<ArrayList<DynamicGpuData.IndexedDraw>> pool = this.anvil$drawListPool;
        if (index < pool.size()) {
            ArrayList<DynamicGpuData.IndexedDraw> list = pool.get(index);
            list.clear();
            return list;
        }
        ArrayList<DynamicGpuData.IndexedDraw> list = new ArrayList<>(64);
        pool.add(list);
        return list;
    }

    @Unique
    private AnvilDirectDrawGroup anvil$findOrCreateLayerGroup(
        int li,
        int drawKey,
        boolean sortTranslucent,
        AnvilCachedLayerSlice cached,
        int poolIndex
    ) {
        ArrayList<AnvilDirectDrawGroup> groups = this.anvil$directLayerGroups[li];
        int size = groups.size();
        int[] keys = this.anvil$layerKeys[li];
        if (li == 2 && sortTranslucent) {
            if (size > 0 && keys[size - 1] == drawKey) {
                return groups.get(size - 1);
            }
        } else {
            for (int i = 0; i < size; i++) {
                if (keys[i] == drawKey) {
                    return groups.get(i);
                }
            }
        }
        if (size >= keys.length) {
            keys = Arrays.copyOf(keys, keys.length << 1);
            this.anvil$layerKeys[li] = keys;
        }
        keys[size] = drawKey;
        AnvilDirectDrawGroup created = this.anvil$borrowDirectGroup(
            poolIndex,
            cached.vertexBufferSlice,
            cached.indexBufferSlice,
            cached.indexType
        );
        groups.add(created);
        return created;
    }

    @Unique
    private static int anvil$emitBucketDraws(
        AnvilDirectDrawGroup drawGroup,
        int[] bucketCounts,
        int visMask,
        int gapThreshold,
        int sectionInfoIdx,
        int maxIndices
    ) {
        int faceCursor = 0;
        int runStart = -1;
        int runFaces = 0;
        int gapFaces = 0;
        for (int b = 0, bucketLen = bucketCounts.length; b < bucketLen; b++) {
            int cnt = bucketCounts[b];
            if (cnt == 0) {
                continue;
            }
            if ((visMask & (1 << b)) != 0) {
                if (runStart < 0) {
                    runStart = faceCursor;
                    runFaces = cnt;
                    gapFaces = 0;
                } else if (gapFaces <= gapThreshold) {
                    runFaces += gapFaces + cnt;
                    gapFaces = 0;
                } else {
                    int runIndices = runFaces * 6;
                    if (runIndices > maxIndices) {
                        maxIndices = runIndices;
                    }
                    drawGroup.addDraw(runIndices, 1, 0, runStart << 2, sectionInfoIdx);
                    runStart = faceCursor;
                    runFaces = cnt;
                    gapFaces = 0;
                }
            } else if (runStart >= 0) {
                gapFaces += cnt;
            }
            faceCursor += cnt;
        }
        if (runFaces > 0) {
            int runIndices = runFaces * 6;
            if (runIndices > maxIndices) {
                maxIndices = runIndices;
            }
            drawGroup.addDraw(runIndices, 1, 0, runStart << 2, sectionInfoIdx);
        }
        return maxIndices;
    }

    @Inject(method = "prepareChunkRendersIndirect", at = @At("HEAD"), cancellable = true)
    private void anvil$prepareChunkRendersIndirect(
        Matrix4fc viewMatrix,
        boolean sortTranslucent,
        CallbackInfoReturnable<ChunkSectionsToRender> cir
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER)) {
            return;
        }
        DynamicGpuData dynamicGpuData = RenderSystem.getDynamicUniforms();
        if (!(((Object) dynamicGpuData) instanceof AnvilDynamicGpuDataAccess directGpuData)) {
            return;
        }

        GpuTextureView blocksView = this.textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
        int atlasWidth = blocksView.getWidth(0);
        int atlasHeight = blocksView.getHeight(0);

        ArrayList<AnvilDirectDrawGroup>[] layerGroups = this.anvil$directLayerGroups;
        SectionRenderDispatcher dispatcher = this.sectionRenderDispatcher;
        ObjectArrayList<SectionRenderDispatcher.RenderSection> sections = this.visibleSections;
        int sectionCount = sections.size();

        boolean useBucketCull = true;
        int camSecX = 0;
        int camSecY = 0;
        int camSecZ = 0;
        if (useBucketCull) {
            CameraRenderState cam = this.levelRenderState != null ? this.levelRenderState.cameraRenderState : null;
            Vec3 camPos = cam != null ? cam.pos : null;
            if (camPos != null) {
                camSecX = Math.floorDiv((int) Math.floor(camPos.x), 16);
                camSecY = Math.floorDiv((int) Math.floor(camPos.y), 16);
                camSecZ = Math.floorDiv((int) Math.floor(camPos.z), 16);
            } else {
                useBucketCull = false;
            }
        }

        int graphEpoch = AnvilRenderSectionEpochs.visibleGraphEpoch();
        int meshEpoch = AnvilRenderSectionEpochs.meshEpoch();
        int uberEpoch = AnvilCachedLayerSlice.currentUberCloseEpoch();
        long fadeInMs = Util.toMillis(this.optionsRenderState.chunkSectionFadeInTime);

        int maxIndices;
        int sectionInfoCount;
        int flatIdx;
        int totalDraws;

        if (this.anvil$indirectCacheValid
            && AnvilRenderSectionEpochs.isVisibleGraphHookActive()
            && dispatcher != null
            && dispatcher == this.anvil$cachedDispatcher
            && sectionCount == this.anvil$cachedVisibleSize
            && graphEpoch == this.anvil$cachedGraphEpoch
            && meshEpoch == this.anvil$cachedMeshEpoch
            && uberEpoch == this.anvil$cachedUberEpoch
            && useBucketCull == this.anvil$cachedUseBucketCull
            && sortTranslucent == this.anvil$cachedSortTranslucent
            && fadeInMs == this.anvil$cachedFadeInMs
            && (!useBucketCull
                || (camSecX == this.anvil$cachedCamSecX
                    && camSecY == this.anvil$cachedCamSecY
                    && camSecZ == this.anvil$cachedCamSecZ))
            && (fadeInMs == 0L || !this.anvil$cachedAnyFading)) {
            maxIndices = this.anvil$cachedMaxIndices;
            sectionInfoCount = this.anvil$cachedSectionInfoCount;
            flatIdx = this.anvil$cachedFlatIdx;
            totalDraws = this.anvil$cachedTotalDraws;
        } else {
            layerGroups[0].clear();
            layerGroups[1].clear();
            layerGroups[2].clear();

            maxIndices = 0;
            sectionInfoCount = 0;
            boolean anyFading = false;

            if (dispatcher != null) {
                ByteBuffer infoBuf = this.anvil$sectionInfoBuf;
                long infoAddr = MemoryUtil.memAddress(infoBuf);
                int infoCap = infoBuf.capacity() / 24;

                int poolCursor = 0;
                int lastKey0 = 0;
                AnvilDirectDrawGroup lastGroup0 = null;
                int lastKey1 = 0;
                AnvilDirectDrawGroup lastGroup1 = null;

                dispatcher.lock();
                try {
                    long nowMs = fadeInMs != 0L ? Util.getMillis() : 0L;
                    int texelBlockSize = BindGroupLayouts.TERRAIN_VERTEX_TEXEL_FORMAT.blockSize();
                    Object[] sectionArr = sections.elements();
                    ChunkSectionLayer[] layers = ANVIL_CHUNK_LAYERS;
                    int gapThreshold = ANVIL_GAP_MERGE_THRESHOLD;

                    for (int si = 0; si < sectionCount; si++) {
                        Object rawSec = sectionArr[si];
                        AnvilRenderSectionFastAccess fastSec = (AnvilRenderSectionFastAccess) rawSec;
                        AnvilRenderSectionFastAccess.Snapshot snap = fastSec.anvil$snapshot();
                        int layerMask = snap.renderableLayerMask();
                        if (layerMask == 0) {
                            continue;
                        }
                        AnvilCachedLayerSlice[] slices = snap.layerSlices();
                        if (slices == null) {
                            continue;
                        }
                        CompiledSectionMesh compiledMesh = snap.compiledMesh();
                        if (compiledMesh == null) {
                            continue;
                        }
                        int ox = fastSec.anvil$originX();
                        int oy = fastSec.anvil$originY();
                        int oz = fastSec.anvil$originZ();

                        int visMask = 0xFF;
                        if (useBucketCull) {
                            int sx = ox >> 4;
                            int sy = oy >> 4;
                            int sz = oz >> 4;
                            visMask = 129;
                            if (camSecY <= sy) {
                                visMask |= 2;
                            }
                            if (camSecY >= sy) {
                                visMask |= 4;
                            }
                            if (camSecZ <= sz) {
                                visMask |= 8;
                            }
                            if (camSecZ >= sz) {
                                visMask |= 16;
                            }
                            if (camSecX <= sx) {
                                visMask |= 32;
                            }
                            if (camSecX >= sx) {
                                visMask |= 64;
                            }
                        }

                        float visibility = fadeInMs == 0L ? 1.0F : -1.0F;

                        for (int li = 0; li < 3; li++) {
                            if ((layerMask & (1 << li)) == 0) {
                                continue;
                            }
                            AnvilCachedLayerSlice cached = slices[li];
                            if (cached == null || cached.ownerDispatcher != dispatcher || cached.closeEpoch != uberEpoch) {
                                AnvilCompiledSectionMeshAccess meshAcc =
                                    (((Object) compiledMesh) instanceof AnvilCompiledSectionMeshAccess a) ? a : null;
                                cached = AnvilCachedLayerSlice.populate(
                                    dispatcher,
                                    compiledMesh,
                                    meshAcc,
                                    slices,
                                    layers[li],
                                    li,
                                    texelBlockSize,
                                    uberEpoch
                                );
                                if (cached == null) {
                                    continue;
                                }
                            }

                            int[] bucketCounts = (useBucketCull && (visMask & 0x7F) != 0x7F) ? cached.bucketCounts : null;
                            if (bucketCounts != null) {
                                int visibleFaceTotal = 0;
                                if ((visMask & 1) != 0) visibleFaceTotal += bucketCounts[0];
                                if ((visMask & 2) != 0) visibleFaceTotal += bucketCounts[1];
                                if ((visMask & 4) != 0) visibleFaceTotal += bucketCounts[2];
                                if ((visMask & 8) != 0) visibleFaceTotal += bucketCounts[3];
                                if ((visMask & 16) != 0) visibleFaceTotal += bucketCounts[4];
                                if ((visMask & 32) != 0) visibleFaceTotal += bucketCounts[5];
                                if ((visMask & 64) != 0) visibleFaceTotal += bucketCounts[6];
                                if (bucketCounts.length > 7) visibleFaceTotal += bucketCounts[7];
                                if (visibleFaceTotal == 0) {
                                    continue;
                                }
                            }

                            if (sectionInfoCount >= infoCap) {
                                infoBuf = this.anvil$ensureSectionInfoCapacity(sectionInfoCount + 1);
                                infoAddr = MemoryUtil.memAddress(infoBuf);
                                infoCap = infoBuf.capacity() / 24;
                            }
                            if (visibility < 0.0F) {
                                visibility = ((SectionRenderDispatcher.RenderSection) rawSec).getVisibility(nowMs, fadeInMs);
                                if (visibility < 1.0F) {
                                    anyFading = true;
                                }
                            }
                            long infoOff = (long) sectionInfoCount * 24L;
                            MemoryUtil.memPutInt(infoAddr + infoOff, ox);
                            MemoryUtil.memPutInt(infoAddr + infoOff + 4L, oy);
                            MemoryUtil.memPutInt(infoAddr + infoOff + 8L, oz);
                            MemoryUtil.memPutFloat(infoAddr + infoOff + 12L, visibility);
                            MemoryUtil.memPutInt(infoAddr + infoOff + 16L, cached.bufferStartOffset);
                            MemoryUtil.memPutInt(infoAddr + infoOff + 20L, cached.bakedBufferOffset);
                            int sectionInfoIdx = sectionInfoCount++;

                            int drawKey = cached.drawKey;
                            AnvilDirectDrawGroup drawGroup;
                            if (li == 0 && lastGroup0 != null && drawKey == lastKey0) {
                                drawGroup = lastGroup0;
                            } else if (li == 1 && lastGroup1 != null && drawKey == lastKey1) {
                                drawGroup = lastGroup1;
                            } else {
                                int prevSize = layerGroups[li].size();
                                drawGroup = this.anvil$findOrCreateLayerGroup(
                                    li,
                                    drawKey,
                                    sortTranslucent,
                                    cached,
                                    poolCursor
                                );
                                if (layerGroups[li].size() > prevSize) {
                                    poolCursor++;
                                }
                                if (li == 0) {
                                    lastKey0 = drawKey;
                                    lastGroup0 = drawGroup;
                                } else if (li == 1) {
                                    lastKey1 = drawKey;
                                    lastGroup1 = drawGroup;
                                }
                            }

                            if (bucketCounts != null) {
                                maxIndices = anvil$emitBucketDraws(
                                    drawGroup,
                                    bucketCounts,
                                    visMask,
                                    gapThreshold,
                                    sectionInfoIdx,
                                    maxIndices
                                );
                            } else {
                                int totalIndexCount = cached.totalIndexCount;
                                if (!cached.hasCustomIndex && totalIndexCount > maxIndices) {
                                    maxIndices = totalIndexCount;
                                }
                                drawGroup.addDraw(totalIndexCount, 1, cached.firstIndex, 0, sectionInfoIdx);
                            }
                        }
                    }
                } finally {
                    dispatcher.unlock();
                }
            }

            int totalGroups = layerGroups[0].size() + layerGroups[1].size() + layerGroups[2].size();
            this.anvil$ensureFlatGroupCapacity(totalGroups);
            int[][] flatData = this.anvil$flatDrawData;
            int[] flatCounts = this.anvil$flatDrawCounts;
            boolean[] flatRev = this.anvil$flatReverse;

            flatIdx = 0;
            totalDraws = 0;
            for (int li = 0; li < 3; li++) {
                ArrayList<AnvilDirectDrawGroup> groups = layerGroups[li];
                int gSize = groups.size();
                boolean reverse = (li == 2 && sortTranslucent);
                if (!reverse) {
                    for (int gi = 0; gi < gSize; gi++) {
                        AnvilDirectDrawGroup g = groups.get(gi);
                        flatData[flatIdx] = g.drawData;
                        flatCounts[flatIdx] = g.drawCount;
                        flatRev[flatIdx] = false;
                        totalDraws += g.drawCount;
                        flatIdx++;
                    }
                } else {
                    for (int gi = gSize - 1; gi >= 0; gi--) {
                        AnvilDirectDrawGroup g = groups.get(gi);
                        flatData[flatIdx] = g.drawData;
                        flatCounts[flatIdx] = g.drawCount;
                        flatRev[flatIdx] = true;
                        totalDraws += g.drawCount;
                        flatIdx++;
                    }
                }
            }

            if (totalDraws > 0) {
                ByteBuffer cmdBuf = this.anvil$ensureMdiCommandCapacity(totalDraws);
                long cmdBaseAddr = MemoryUtil.memAddress(cmdBuf);
                long cmdOff = 0L;
                for (int gi = 0; gi < flatIdx; gi++) {
                    int draws = flatCounts[gi];
                    if (draws <= 0) {
                        continue;
                    }
                    int[] gData = flatData[gi];
                    long groupBytes = (long) draws * 20L;
                    if (!flatRev[gi]) {
                        MemorySegment.copy(
                            gData,
                            0,
                            MemorySegment.ofAddress(cmdBaseAddr + cmdOff).reinterpret(groupBytes),
                            ValueLayout.JAVA_INT,
                            0L,
                            draws * 5
                        );
                        cmdOff += groupBytes;
                    } else {
                        for (int d = draws - 1; d >= 0; d--) {
                            int src = d * 5;
                            MemoryUtil.memPutInt(cmdBaseAddr + cmdOff, gData[src]);
                            MemoryUtil.memPutInt(cmdBaseAddr + cmdOff + 4L, gData[src + 1]);
                            MemoryUtil.memPutInt(cmdBaseAddr + cmdOff + 8L, gData[src + 2]);
                            MemoryUtil.memPutInt(cmdBaseAddr + cmdOff + 12L, gData[src + 3]);
                            MemoryUtil.memPutInt(cmdBaseAddr + cmdOff + 16L, gData[src + 4]);
                            cmdOff += 20L;
                        }
                    }
                }
            }

            this.anvil$cachedDispatcher = dispatcher;
            this.anvil$cachedVisibleSize = sectionCount;
            this.anvil$cachedGraphEpoch = graphEpoch;
            this.anvil$cachedMeshEpoch = meshEpoch;
            this.anvil$cachedUberEpoch = uberEpoch;
            this.anvil$cachedCamSecX = camSecX;
            this.anvil$cachedCamSecY = camSecY;
            this.anvil$cachedCamSecZ = camSecZ;
            this.anvil$cachedUseBucketCull = useBucketCull;
            this.anvil$cachedSortTranslucent = sortTranslucent;
            this.anvil$cachedAnyFading = anyFading;
            this.anvil$cachedFadeInMs = fadeInMs;
            this.anvil$cachedSectionInfoCount = sectionInfoCount;
            this.anvil$cachedMaxIndices = maxIndices;
            this.anvil$cachedFlatIdx = flatIdx;
            this.anvil$cachedTotalDraws = totalDraws;
            this.anvil$indirectCacheValid = dispatcher != null;
        }

        GpuBufferSlice[] cmdSlices = directGpuData.anvil$writeChunkSectionCommandsContiguous(
            this.anvil$mdiCommandBuf,
            this.anvil$flatDrawCounts,
            flatIdx,
            totalDraws
        );

        EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> resultPerLayer =
            this.anvil$reusableResultPerLayer;
        int sliceCursor = 0;
        ChunkSectionLayer[] layers = ANVIL_CHUNK_LAYERS;
        for (int li = 0; li < 3; li++) {
            ArrayList<AnvilDirectDrawGroup> groups = layerGroups[li];
            int gSize = groups.size();
            ReferenceArrayList<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect> outList =
                this.anvil$reusableLayerDrawLists[li];
            outList.clear();
            if (gSize > 0) {
                boolean reverse = (li == 2 && sortTranslucent);
                if (!reverse) {
                    for (int gi = 0; gi < gSize; gi++) {
                        AnvilDirectDrawGroup g = groups.get(gi);
                        outList.add(new ChunkSectionsToRender.GpuMultiDrawIndexedIndirect(
                            g.vertexBuffer,
                            g.indexBuffer,
                            g.indexType,
                            cmdSlices[sliceCursor++],
                            g.drawCount
                        ));
                    }
                } else {
                    for (int gi = gSize - 1; gi >= 0; gi--) {
                        AnvilDirectDrawGroup g = groups.get(gi);
                        outList.add(new ChunkSectionsToRender.GpuMultiDrawIndexedIndirect(
                            g.vertexBuffer,
                            g.indexBuffer,
                            g.indexType,
                            cmdSlices[sliceCursor++],
                            g.drawCount
                        ));
                    }
                }
            }
            resultPerLayer.put(layers[li], outList);
        }

        GpuBufferSlice terrainTransform = dynamicGpuData.writeTerrainTransform(viewMatrix, atlasWidth, atlasHeight);
        GpuBufferSlice chunkSectionInfos = directGpuData.anvil$writeChunkSectionsDirect(
            this.anvil$sectionInfoBuf,
            sectionInfoCount
        );
        if (maxIndices != 0) {
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(maxIndices);
        }
        cir.setReturnValue(new ChunkSectionsToRender.DrawIndirect(
            terrainTransform,
            resultPerLayer,
            maxIndices,
            chunkSectionInfos
        ));
    }

    @Inject(method = "extractSectionDrawGroups", at = @At("HEAD"), cancellable = true)
    private void anvil$extractSectionDrawGroups(
        boolean sortTranslucent,
        List<DynamicGpuData.ChunkSectionInfo> sectionInfos,
        Map<ChunkSectionLayer, List<Object>> drawGroupsByLayer,
        CallbackInfoReturnable<Integer> cir
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER)) {
            return;
        }
        if (!anvil$ensureGroupHandles()) {
            return;
        }

        int maxIndices = 0;
        SectionRenderDispatcher dispatcher = this.sectionRenderDispatcher;
        if (dispatcher == null) {
            cir.setReturnValue(0);
            return;
        }

        boolean useBucketCull = true;
        double camX = 0.0;
        double camY = 0.0;
        double camZ = 0.0;
        if (useBucketCull) {
            CameraRenderState cam = this.levelRenderState != null ? this.levelRenderState.cameraRenderState : null;
            Vec3 camPos = cam != null ? cam.pos : null;
            if (camPos != null) {
                camX = camPos.x;
                camY = camPos.y;
                camZ = camPos.z;
            } else {
                useBucketCull = false;
            }
        }

        Int2ObjectOpenHashMap<Object> groupMap = this.anvil$drawGroupMap;
        groupMap.clear();
        int poolCursor = 0;
        int gapThreshold = ANVIL_GAP_MERGE_THRESHOLD;

        dispatcher.lock();
        try {
            long fadeInMs = Util.toMillis(this.optionsRenderState.chunkSectionFadeInTime);
            long nowMs = fadeInMs != 0L ? Util.getMillis() : 0L;
            int lastTranslucentKey = 0;
            int texelBlockSize = BindGroupLayouts.TERRAIN_VERTEX_TEXEL_FORMAT.blockSize();
            int uberEpoch = AnvilCachedLayerSlice.currentUberCloseEpoch();

            ObjectArrayList<SectionRenderDispatcher.RenderSection> sections = this.visibleSections;
            int sectionCount = sections.size();
            ChunkSectionLayer[] layers = ANVIL_CHUNK_LAYERS;

            for (int si = 0; si < sectionCount; si++) {
                SectionRenderDispatcher.RenderSection section = sections.get(si);
                SectionMesh mesh = section.getSectionMesh();
                if (!(mesh instanceof CompiledSectionMesh compiledMesh)) {
                    continue;
                }
                AnvilCompiledSectionMeshAccess acc =
                    (((Object) compiledMesh) instanceof AnvilCompiledSectionMeshAccess a) ? a : null;
                int layerMask;
                AnvilCachedLayerSlice[] slices;
                if (acc != null) {
                    layerMask = acc.anvil$renderableLayerMask();
                    slices = acc.anvil$cachedLayerSlices();
                    if (layerMask == 0 && compiledMesh.hasRenderableLayers()) {
                        layerMask = AnvilCachedLayerSlice.computeVanillaLayerMask(compiledMesh);
                    }
                } else if (((Object) section) instanceof AnvilRenderSectionFastAccess fastSec) {
                    AnvilRenderSectionFastAccess.Snapshot snap = fastSec.anvil$snapshot();
                    layerMask = snap.renderableLayerMask();
                    slices = snap.layerSlices();
                    if (layerMask == 0 && compiledMesh.hasRenderableLayers()) {
                        layerMask = AnvilCachedLayerSlice.computeVanillaLayerMask(compiledMesh);
                    }
                } else {
                    layerMask = AnvilCachedLayerSlice.computeVanillaLayerMask(compiledMesh);
                    slices = null;
                }
                if (layerMask == 0) {
                    continue;
                }

                BlockPos origin = section.getRenderOrigin();
                int ox = origin.getX();
                int oy = origin.getY();
                int oz = origin.getZ();

                int visMask = 0xFF;
                if (useBucketCull) {
                    visMask = 129;
                    if (camY < (double) (oy + 16)) {
                        visMask |= 2;
                    }
                    if (camY > (double) oy) {
                        visMask |= 4;
                    }
                    if (camZ < (double) (oz + 16)) {
                        visMask |= 8;
                    }
                    if (camZ > (double) oz) {
                        visMask |= 16;
                    }
                    if (camX < (double) (ox + 16)) {
                        visMask |= 32;
                    }
                    if (camX > (double) ox) {
                        visMask |= 64;
                    }
                }

                for (int li = 0; li < 3; li++) {
                    if ((layerMask & (1 << li)) == 0) {
                        continue;
                    }
                    ChunkSectionLayer layer = layers[li];
                    AnvilCachedLayerSlice cached = slices != null ? slices[li] : null;
                    if (cached == null || cached.ownerDispatcher != dispatcher || cached.closeEpoch != uberEpoch) {
                        cached = AnvilCachedLayerSlice.populate(
                            dispatcher,
                            compiledMesh,
                            acc,
                            slices,
                            layer,
                            li,
                            texelBlockSize,
                            uberEpoch
                        );
                        if (cached == null) {
                            continue;
                        }
                    }

                    int[] bucketCounts = (useBucketCull && (visMask & 0x7F) != 0x7F) ? cached.bucketCounts : null;
                    if (bucketCounts != null) {
                        int visibleFaceTotal = 0;
                        if ((visMask & 1) != 0) visibleFaceTotal += bucketCounts[0];
                        if ((visMask & 2) != 0) visibleFaceTotal += bucketCounts[1];
                        if ((visMask & 4) != 0) visibleFaceTotal += bucketCounts[2];
                        if ((visMask & 8) != 0) visibleFaceTotal += bucketCounts[3];
                        if ((visMask & 16) != 0) visibleFaceTotal += bucketCounts[4];
                        if ((visMask & 32) != 0) visibleFaceTotal += bucketCounts[5];
                        if ((visMask & 64) != 0) visibleFaceTotal += bucketCounts[6];
                        if (bucketCounts.length > 7) visibleFaceTotal += bucketCounts[7];
                        if (visibleFaceTotal == 0) {
                            continue;
                        }
                    }

                    int sectionInfoIdx = sectionInfos.size();
                    sectionInfos.add(new DynamicGpuData.ChunkSectionInfo(
                        ox,
                        oy,
                        oz,
                        fadeInMs == 0L ? 1.0F : section.getVisibility(nowMs, fadeInMs),
                        cached.bufferStartOffset,
                        cached.bakedBufferOffset
                    ));

                    int key = cached.drawKey;
                    Object drawGroup = null;
                    if (li == 2 && sortTranslucent) {
                        if (key == lastTranslucentKey) {
                            List<Object> layerGroups = drawGroupsByLayer.get(layer);
                            drawGroup = layerGroups.getLast();
                        }
                        lastTranslucentKey = key;
                    } else {
                        drawGroup = groupMap.get(key);
                    }

                    List<DynamicGpuData.IndexedDraw> draws;
                    if (drawGroup == null) {
                        ArrayList<DynamicGpuData.IndexedDraw> pooledDraws = anvil$borrowDrawList(poolCursor++);
                        try {
                            drawGroup = anvil$newChunkDrawGroup.invokeExact(
                                cached.vertexBufferSlice,
                                cached.indexBufferSlice,
                                cached.indexType,
                                (List<DynamicGpuData.IndexedDraw>) pooledDraws
                            );
                        } catch (Throwable t) {
                            throw new RuntimeException(t);
                        }
                        groupMap.put(key, drawGroup);
                        drawGroupsByLayer.get(layer).add(drawGroup);
                        draws = pooledDraws;
                    } else {
                        try {
                            @SuppressWarnings("unchecked")
                            List<DynamicGpuData.IndexedDraw> existingDraws =
                                (List<DynamicGpuData.IndexedDraw>) anvil$getChunkDrawGroupDraws.invokeExact(drawGroup);
                            draws = existingDraws;
                        } catch (Throwable t) {
                            throw new RuntimeException(t);
                        }
                    }

                    if (bucketCounts != null) {
                        int faceCursor = 0;
                        int runStart = -1;
                        int runFaces = 0;
                        int gapFaces = 0;
                        for (int b = 0, bucketLen = bucketCounts.length; b < bucketLen; b++) {
                            int cnt = bucketCounts[b];
                            if (cnt == 0) {
                                continue;
                            }
                            if ((visMask & (1 << b)) != 0) {
                                if (runStart < 0) {
                                    runStart = faceCursor;
                                    runFaces = cnt;
                                    gapFaces = 0;
                                } else if (gapFaces <= gapThreshold) {
                                    runFaces += gapFaces + cnt;
                                    gapFaces = 0;
                                } else {
                                    int runIndices = runFaces * 6;
                                    if (runIndices > maxIndices) {
                                        maxIndices = runIndices;
                                    }
                                    draws.add(new DynamicGpuData.IndexedDraw(runIndices, 1, 0, runStart << 2, sectionInfoIdx));
                                    runStart = faceCursor;
                                    runFaces = cnt;
                                    gapFaces = 0;
                                }
                            } else if (runStart >= 0) {
                                gapFaces += cnt;
                            }
                            faceCursor += cnt;
                        }
                        if (runFaces > 0) {
                            int runIndices = runFaces * 6;
                            if (runIndices > maxIndices) {
                                maxIndices = runIndices;
                            }
                            draws.add(new DynamicGpuData.IndexedDraw(runIndices, 1, 0, runStart << 2, sectionInfoIdx));
                        }
                    } else {
                        int totalIndexCount = cached.totalIndexCount;
                        if (!cached.hasCustomIndex && totalIndexCount > maxIndices) {
                            maxIndices = totalIndexCount;
                        }
                        draws.add(new DynamicGpuData.IndexedDraw(totalIndexCount, 1, cached.firstIndex, 0, sectionInfoIdx));
                    }
                }
            }
        } finally {
            groupMap.clear();
            dispatcher.unlock();
        }

        cir.setReturnValue(maxIndices);
    }
}
