package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.config.AnvilConfigHolder;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WeatherEffectRenderer.class)
public abstract class WeatherEffectRendererMixin {
    @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
    private void anvil$toggleWeather(
        ClientLevel level,
        float partialTick,
        Vec3 cameraPos,
        WeatherRenderState renderState,
        CallbackInfo ci
    ) {
        if (!AnvilConfigHolder.get().renderWeather()) {
            ci.cancel();
        }
    }
}
