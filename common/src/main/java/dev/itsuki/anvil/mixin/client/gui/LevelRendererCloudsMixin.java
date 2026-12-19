package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.config.AnvilConfigHolder;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererCloudsMixin {
    @Inject(method = "shouldRenderClouds", at = @At("HEAD"), cancellable = true)
    private void anvil$toggleClouds(CallbackInfoReturnable<Boolean> cir) {
        if (!AnvilConfigHolder.get().renderClouds()) {
            cir.setReturnValue(Boolean.FALSE);
        }
    }
}
