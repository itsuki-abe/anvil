package dev.itsuki.anvil.mixin.client.ebe;

import dev.itsuki.anvil.client.ebe.AnvilLightmapCache;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Lightmap.class)
public abstract class LightmapMixin {
    @Unique
    private final AnvilLightmapCache anvil$lightmapCache = new AnvilLightmapCache();

    @Inject(
        method = "render(Lnet/minecraft/client/renderer/state/LightmapRenderState;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$skipUnchangedLightmap(LightmapRenderState state, CallbackInfo ci) {
        if (this.anvil$lightmapCache.shouldSkipRender(AnvilConfigHolder.get().cacheLightmap(), state)) {
            ci.cancel();
        }
    }
}
