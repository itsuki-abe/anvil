package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.client.gui.AnvilHudOverlay;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Hud.class)
public abstract class HudOverlayMixin {
    @Inject(method = "extractVignette", at = @At("HEAD"), cancellable = true)
    private void anvil$skipVignetteWhenDisabled(GuiGraphicsExtractor graphics, Entity camera, CallbackInfo ci) {
        if (!AnvilConfigHolder.get().renderVignette()) {
            ci.cancel();
        }
    }

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void anvil$renderHudOverlays(GuiGraphicsExtractor graphics, CallbackInfo ci) {
        AnvilHudOverlay.render(graphics);
    }
}
