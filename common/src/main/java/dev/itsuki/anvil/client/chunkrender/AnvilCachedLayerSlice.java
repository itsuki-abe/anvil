package dev.itsuki.anvil.client.chunkrender;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import dev.itsuki.anvil.client.culling.AnvilCompiledSectionMeshAccess;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;

public final class AnvilCachedLayerSlice {
    private static final AtomicInteger UBER_CLOSE_EPOCH = new AtomicInteger(1);
    private static final ChunkSectionLayer[] CHUNK_SECTION_LAYERS = ChunkSectionLayer.values();

    public final SectionRenderDispatcher ownerDispatcher;
    public final int closeEpoch;
    public final GpuBufferSlice vertexBufferSlice;
    public final GpuBufferSlice indexBufferSlice;
    public final IndexType indexType;
    public final int drawKey;
    public final int firstIndex;
    public final int totalIndexCount;
    public final int bufferStartOffset;
    public final int bakedBufferOffset;
    public final boolean hasCustomIndex;
    public final int[] bucketCounts;

    public AnvilCachedLayerSlice(
        SectionRenderDispatcher ownerDispatcher,
        int closeEpoch,
        GpuBufferSlice vertexBufferSlice,
        GpuBufferSlice indexBufferSlice,
        IndexType indexType,
        int drawKey,
        int firstIndex,
        int totalIndexCount,
        int bufferStartOffset,
        int bakedBufferOffset,
        boolean hasCustomIndex,
        int[] bucketCounts
    ) {
        this.ownerDispatcher = ownerDispatcher;
        this.closeEpoch = closeEpoch;
        this.vertexBufferSlice = vertexBufferSlice;
        this.indexBufferSlice = indexBufferSlice;
        this.indexType = indexType;
        this.drawKey = drawKey;
        this.firstIndex = firstIndex;
        this.totalIndexCount = totalIndexCount;
        this.bufferStartOffset = bufferStartOffset;
        this.bakedBufferOffset = bakedBufferOffset;
        this.hasCustomIndex = hasCustomIndex;
        this.bucketCounts = bucketCounts;
    }

    public static int currentUberCloseEpoch() {
        return UBER_CLOSE_EPOCH.get();
    }

    public static void bumpUberCloseEpoch() {
        UBER_CLOSE_EPOCH.incrementAndGet();
    }

    public static int computeVanillaLayerMask(CompiledSectionMesh mesh) {
        if (mesh == null || !mesh.hasRenderableLayers()) {
            return 0;
        }
        int mask = 0;
        ChunkSectionLayer[] layers = CHUNK_SECTION_LAYERS;
        for (int i = 0; i < layers.length; i++) {
            if (mesh.getSectionDraw(layers[i]) != null) {
                mask |= (1 << i);
            }
        }
        return mask;
    }

    public static AnvilRenderSectionFastAccess.Snapshot buildSectionSnapshot(SectionMesh mesh) {
        if (mesh instanceof CompiledSectionMesh compiled) {
            int mask;
            AnvilCachedLayerSlice[] slices;
            if (((Object) compiled) instanceof AnvilCompiledSectionMeshAccess acc) {
                mask = acc.anvil$renderableLayerMask();
                slices = acc.anvil$cachedLayerSlices();
                if (mask == 0 && compiled.hasRenderableLayers()) {
                    mask = computeVanillaLayerMask(compiled);
                    if (mask != 0 && slices == null) {
                        slices = new AnvilCachedLayerSlice[3];
                    }
                }
            } else {
                mask = computeVanillaLayerMask(compiled);
                slices = mask != 0 ? new AnvilCachedLayerSlice[3] : null;
            }
            List<BlockEntity> blockEntities = compiled.getRenderableBlockEntities();
            List<BlockEntity> nonEmptyBes = (blockEntities != null && !blockEntities.isEmpty()) ? blockEntities : null;
            return (mask == 0 && nonEmptyBes == null)
                ? AnvilRenderSectionFastAccess.Snapshot.EMPTY
                : new AnvilRenderSectionFastAccess.Snapshot(mask, compiled, slices, nonEmptyBes);
        }
        List<BlockEntity> blockEntities = mesh != null ? mesh.getRenderableBlockEntities() : null;
        List<BlockEntity> nonEmptyBes = (blockEntities != null && !blockEntities.isEmpty()) ? blockEntities : null;
        return nonEmptyBes == null
            ? AnvilRenderSectionFastAccess.Snapshot.EMPTY
            : new AnvilRenderSectionFastAccess.Snapshot(0, null, null, nonEmptyBes);
    }

    public static AnvilCachedLayerSlice populate(
        SectionRenderDispatcher dispatcher,
        CompiledSectionMesh mesh,
        AnvilCompiledSectionMeshAccess access,
        AnvilCachedLayerSlice[] slices,
        ChunkSectionLayer layer,
        int layerOrdinal,
        int texelBlockSize,
        int closeEpoch
    ) {
        SectionMesh.SectionDraw sectionDraw = mesh.getSectionDraw(layer);
        if (sectionDraw == null) {
            return null;
        }
        SectionRenderDispatcher.RenderSectionBufferSlice slice = dispatcher.getRenderSectionSlice(mesh, layer);
        if (slice == null) {
            return null;
        }
        boolean hasCustomIndex = sectionDraw.hasCustomIndexBuffer();
        GpuBuffer indexBuffer = hasCustomIndex ? slice.indexBuffer() : null;
        if (hasCustomIndex && indexBuffer == null) {
            return null;
        }
        GpuBuffer vertexBuffer = slice.vertexBuffer();
        if (vertexBuffer.isClosed() || (indexBuffer != null && indexBuffer.isClosed())) {
            return null;
        }
        int key = 173 * 31 + vertexBuffer.hashCode();
        IndexType indexType = null;
        int firstIndex = 0;
        GpuBufferSlice indexBufferSlice = null;
        if (hasCustomIndex) {
            indexType = sectionDraw.indexType();
            key = 31 * key + indexBuffer.hashCode();
            key = 31 * key + indexType.hashCode();
            firstIndex = (int) (slice.indexBufferOffset() / (long) indexType.bytes);
            indexBufferSlice = indexBuffer.slice();
        }
        int totalIndexCount = sectionDraw.indexCount();
        long totalFaceCount = Long.divideUnsigned(totalIndexCount, 6L);
        long vboOffset = slice.vertexBufferOffset();
        long bakedOffsetBytes = vboOffset + totalFaceCount * (long) layer.vertexBufferFaceSize();
        int bufferStartOffset = (int) Long.divideUnsigned(vboOffset, texelBlockSize);
        int bakedBufferOffset = (int) Long.divideUnsigned(bakedOffsetBytes, texelBlockSize);
        int[] buckets = null;
        if (!hasCustomIndex && access != null) {
            if (layerOrdinal == 0) {
                buckets = access.anvil$solidBucketCounts();
            } else if (layerOrdinal == 1) {
                buckets = access.anvil$cutoutBucketCounts();
            }
        }
        AnvilCachedLayerSlice created = new AnvilCachedLayerSlice(
            dispatcher,
            closeEpoch,
            vertexBuffer.slice(),
            indexBufferSlice,
            indexType,
            key,
            firstIndex,
            totalIndexCount,
            bufferStartOffset,
            bakedBufferOffset,
            hasCustomIndex,
            buckets
        );
        if (slices != null) {
            slices[layerOrdinal] = created;
        }
        return created;
    }
}
