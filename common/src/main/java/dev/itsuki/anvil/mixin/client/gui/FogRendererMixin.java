package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.client.gui.AnvilFogOcclusionState;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {
    @Inject(method = "setupFog", at = @At("RETURN"))
    private void anvil$captureFogCutoff(
        Camera camera,
        int renderDistanceChunks,
        DeltaTracker deltaTracker,
        float darkenWorldAmount,
        ClientLevel level,
        boolean renderDistanceFog,
        CallbackInfoReturnable<FogData> cir
    ) {
        FogData data = cir.getReturnValue();
        if (data == null) {
            AnvilFogOcclusionState.clear();
            return;
        }
        float cutoff = Math.min(data.environmentalEnd, data.renderDistanceEnd);
        AnvilFogOcclusionState.updateFogCutoff(cutoff, renderDistanceFog);
    }
}
