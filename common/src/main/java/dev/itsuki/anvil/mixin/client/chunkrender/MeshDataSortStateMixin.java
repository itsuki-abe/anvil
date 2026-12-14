package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.IndexType;
import dev.itsuki.anvil.client.chunkrender.AnvilChunkRenderBridge;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MeshData.SortState.class)
public abstract class MeshDataSortStateMixin {
    @Shadow
    @Final
    private CompactVectorArray centroids;

    @Shadow
    @Final
    private IndexType indexType;

    @Inject(method = "buildSortedIndexBuffer", at = @At("HEAD"), cancellable = true)
    private void anvil$buildSortedIndexBuffer(
        ByteBufferBuilder targetBuffer,
        VertexSorting sorting,
        CallbackInfoReturnable<ByteBufferBuilder.Result> cir
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER)) {
            return;
        }
        ByteBufferBuilder.Result built = AnvilChunkRenderBridge.tryBuildSortedIndexBufferRuntime(
            ((CompactVectorArrayAccessor) this.centroids).anvil$contents(),
            this.indexType,
            targetBuffer,
            sorting
        );
        if (built != null) {
            cir.setReturnValue(built);
        }
    }

    @Inject(method = "writeSortedIndexBuffer", at = @At("HEAD"), cancellable = true)
    private void anvil$writeSortedIndexBuffer(
        ByteBuffer dstBuffer,
        VertexSorting sorting,
        CallbackInfo ci
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER)) {
            return;
        }
        boolean ok = AnvilChunkRenderBridge.tryWriteSortedIndexBufferRuntime(
            ((CompactVectorArrayAccessor) this.centroids).anvil$contents(),
            this.indexType,
            dstBuffer,
            sorting
        );
        if (ok) {
            ci.cancel();
        }
    }
}
