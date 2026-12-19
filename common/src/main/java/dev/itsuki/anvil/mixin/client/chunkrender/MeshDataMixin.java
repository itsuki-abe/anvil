package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import dev.itsuki.anvil.client.chunkrender.AnvilChunkRenderBridge;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MeshData.class)
public abstract class MeshDataMixin {
    @Shadow
    @Final
    private ByteBufferBuilder.Result vertexBuffer;

    @Shadow
    private ByteBufferBuilder.Result indexBuffer;

    @Shadow
    @Final
    private MeshData.DrawState drawState;

    @Inject(method = "decodeQuadCentroidsFromPerFaceData", at = @At("HEAD"), cancellable = true)
    private static void anvil$decodePulledCentroids(
        ByteBuffer buffer,
        int vertexCount,
        ChunkSectionLayer layer,
        CompactVectorArray output,
        int startIndex,
        CallbackInfo ci
    ) {
        if (layer == null || output == null) {
            return;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER)) {
            return;
        }
        boolean ok = AnvilChunkRenderBridge.tryDecodePulledCentroidsRuntime(
            buffer,
            vertexCount,
            layer.vertexBufferFaceSize(),
            layer.vertexBufferBakedFaceSize(),
            ((CompactVectorArrayAccessor) output).anvil$contents(),
            startIndex
        );
        if (ok) {
            ci.cancel();
        }
    }

    @Inject(method = "sortQuads", at = @At("HEAD"), cancellable = true)
    private void anvil$fusedSortQuads(
        ByteBufferBuilder targetBuffer,
        VertexSorting sorting,
        ChunkSectionLayer layer,
        CallbackInfoReturnable<MeshData.SortState> cir
    ) {
        if (layer == null || targetBuffer == null || sorting == null) {
            return;
        }
        if (!dev.itsuki.anvil.config.AnvilConfigHolder.get().translucentFaceSorting()) {
            cir.setReturnValue(null);
            return;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER)) {
            return;
        }
        if (this.drawState.primitiveTopology() != PrimitiveTopology.QUADS) {
            cir.setReturnValue(null);
            return;
        }
        int vertexCount = this.drawState.vertexCount();
        int quadCount = vertexCount / 4;
        if (quadCount <= 0) {
            return;
        }
        CompactVectorArray centroids = new CompactVectorArray(quadCount);
        float[] rawCentroids = ((CompactVectorArrayAccessor) centroids).anvil$contents();
        ByteBufferBuilder.Result built = AnvilChunkRenderBridge.tryFusedDecodeAndSortRuntime(
            this.vertexBuffer.byteBuffer(),
            vertexCount,
            layer.vertexBufferFaceSize(),
            layer.vertexBufferBakedFaceSize(),
            rawCentroids,
            this.drawState.indexType(),
            targetBuffer,
            sorting
        );
        if (built == null) {
            return;
        }
        this.indexBuffer = built;
        cir.setReturnValue(new MeshData.SortState(centroids, this.drawState.indexType()));
    }
}
