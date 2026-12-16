package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.blaze3d.vertex.UberGpuBuffer;
import dev.itsuki.anvil.client.chunkrender.AnvilCachedLayerSlice;
import dev.itsuki.anvil.client.chunkrender.AnvilRenderSectionEpochs;
import dev.itsuki.anvil.client.culling.AnvilCompiledSectionMeshAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(UberGpuBuffer.class)
public abstract class UberGpuBufferMixin {
    @Inject(method = "freeAllocation", at = @At("HEAD"))
    private void anvil$invalidateCachedSliceOnFree(Object key, CallbackInfo ci) {
        if (key instanceof AnvilCompiledSectionMeshAccess access) {
            access.anvil$invalidateAllLayerSlices();
        }
        AnvilRenderSectionEpochs.bumpMeshEpoch();
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void anvil$bumpEpochOnClose(CallbackInfo ci) {
        AnvilCachedLayerSlice.bumpUberCloseEpoch();
    }
}
