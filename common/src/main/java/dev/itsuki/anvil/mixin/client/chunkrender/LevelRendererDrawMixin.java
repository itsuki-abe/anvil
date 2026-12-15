package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import dev.itsuki.anvil.client.chunkrender.AnvilChunkRenderBridge;
import dev.itsuki.anvil.client.culling.AnvilCompiledSectionMeshAccess;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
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

    @Unique
    private final Int2ObjectOpenHashMap<Object> anvil$drawGroupMap = new Int2ObjectOpenHashMap<>(16);

    @Unique
    private final ArrayList<ArrayList<DynamicGpuData.IndexedDraw>> anvil$drawListPool = new ArrayList<>(16);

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

        boolean useBucketCull = !AnvilChunkRenderBridge.isStrictParity();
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

        dispatcher.lock();
        try {
            long fadeInMs = Util.toMillis(this.optionsRenderState.chunkSectionFadeInTime);
            long nowMs = Util.getMillis();
            int lastTranslucentKey = 0;
            int texelBlockSize = BindGroupLayouts.TERRAIN_VERTEX_TEXEL_FORMAT.blockSize();

            ObjectArrayList<SectionRenderDispatcher.RenderSection> sections = this.visibleSections;
            int sectionCount = sections.size();
            ChunkSectionLayer[] layers = ANVIL_CHUNK_LAYERS;
            int layerCount = layers.length;

            for (int si = 0; si < sectionCount; si++) {
                SectionRenderDispatcher.RenderSection section = sections.get(si);
                SectionMesh mesh = section.getSectionMesh();
                BlockPos origin = section.getRenderOrigin();
                int ox = origin.getX();
                int oy = origin.getY();
                int oz = origin.getZ();

                AnvilCompiledSectionMeshAccess bucketAccess =
                    (useBucketCull && mesh instanceof AnvilCompiledSectionMeshAccess acc) ? acc : null;

                int visMask = 0x7F;
                if (bucketAccess != null) {
                    visMask = 1;
                    if (camY < (double) (oy + 16)) {
                        visMask |= (1 << 1);
                    }
                    if (camY > (double) oy) {
                        visMask |= (1 << 2);
                    }
                    if (camZ < (double) (oz + 16)) {
                        visMask |= (1 << 3);
                    }
                    if (camZ > (double) oz) {
                        visMask |= (1 << 4);
                    }
                    if (camX < (double) (ox + 16)) {
                        visMask |= (1 << 5);
                    }
                    if (camX > (double) ox) {
                        visMask |= (1 << 6);
                    }
                }

                for (int li = 0; li < layerCount; li++) {
                    ChunkSectionLayer layer = layers[li];
                    SectionMesh.SectionDraw sectionDraw = mesh.getSectionDraw(layer);
                    SectionRenderDispatcher.RenderSectionBufferSlice slice = dispatcher.getRenderSectionSlice(mesh, layer);
                    if (slice == null || sectionDraw == null) {
                        continue;
                    }
                    boolean hasCustomIndex = sectionDraw.hasCustomIndexBuffer();
                    if (hasCustomIndex && slice.indexBuffer() == null) {
                        continue;
                    }

                    int[] bucketCounts = null;
                    if (bucketAccess != null && !hasCustomIndex && visMask != 0x7F) {
                        if (layer == ChunkSectionLayer.SOLID) {
                            bucketCounts = bucketAccess.anvil$solidBucketCounts();
                        } else if (layer == ChunkSectionLayer.CUTOUT) {
                            bucketCounts = bucketAccess.anvil$cutoutBucketCounts();
                        }
                    }

                    if (bucketCounts != null) {
                        int visibleFaceTotal = 0;
                        for (int b = 0; b < 7; b++) {
                            if ((visMask & (1 << b)) != 0) {
                                visibleFaceTotal += bucketCounts[b];
                            }
                        }
                        if (visibleFaceTotal == 0) {
                            continue;
                        }
                    }

                    int key = 173;
                    GpuBuffer vertexBuffer = slice.vertexBuffer();
                    key = 31 * key + vertexBuffer.hashCode();
                    GpuBuffer indexBuffer;
                    IndexType indexType;
                    int firstIndex = 0;
                    if (!hasCustomIndex) {
                        indexBuffer = null;
                        indexType = null;
                    } else {
                        indexBuffer = slice.indexBuffer();
                        indexType = sectionDraw.indexType();
                        key = 31 * key + indexBuffer.hashCode();
                        key = 31 * key + indexType.hashCode();
                        firstIndex = (int) (slice.indexBufferOffset() / (long) indexType.bytes);
                    }

                    int totalIndexCount = sectionDraw.indexCount();
                    long totalFaceCount = Long.divideUnsigned(totalIndexCount, 6L);
                    long vboOffset = slice.vertexBufferOffset();
                    long bakedOffsetBytes = vboOffset + totalFaceCount * (long) layer.vertexBufferFaceSize();
                    int bufferStartOffset = (int) Long.divideUnsigned(vboOffset, texelBlockSize);
                    int bakedBufferOffset = (int) Long.divideUnsigned(bakedOffsetBytes, texelBlockSize);

                    int sectionInfoIdx = sectionInfos.size();
                    sectionInfos.add(new DynamicGpuData.ChunkSectionInfo(
                        ox,
                        oy,
                        oz,
                        section.getVisibility(nowMs, fadeInMs),
                        bufferStartOffset,
                        bakedBufferOffset
                    ));

                    Object drawGroup = null;
                    if (layer.translucent() && sortTranslucent) {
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
                            GpuBufferSlice vertexSlice = vertexBuffer.slice();
                            GpuBufferSlice indexSlice = indexBuffer != null ? indexBuffer.slice() : null;
                            drawGroup = anvil$newChunkDrawGroup.invokeExact(
                                vertexSlice,
                                indexSlice,
                                indexType,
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
                        for (int b = 0; b < 7; b++) {
                            int cnt = bucketCounts[b];
                            if (cnt == 0) {
                                continue;
                            }
                            if ((visMask & (1 << b)) != 0) {
                                if (runStart < 0) {
                                    runStart = faceCursor;
                                }
                                runFaces += cnt;
                            } else if (runFaces > 0) {
                                int runIndices = runFaces * 6;
                                if (runIndices > maxIndices) {
                                    maxIndices = runIndices;
                                }
                                draws.add(new DynamicGpuData.IndexedDraw(runIndices, 1, 0, runStart << 2, sectionInfoIdx));
                                runStart = -1;
                                runFaces = 0;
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
                        if (!hasCustomIndex && totalIndexCount > maxIndices) {
                            maxIndices = totalIndexCount;
                        }
                        draws.add(new DynamicGpuData.IndexedDraw(totalIndexCount, 1, firstIndex, 0, sectionInfoIdx));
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
