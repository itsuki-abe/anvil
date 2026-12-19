package dev.itsuki.anvil.mixin.client.ebe;

import dev.itsuki.anvil.config.AnvilConfigHolder;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.debug.DebugRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(DebugRenderer.class)
public abstract class DebugRendererMixin {
    @Shadow
    @Final
    private List<DebugRenderer.SimpleDebugRenderer> renderers;

    @Shadow
    private long lastDebugEntriesVersion;

    @Inject(
        method = "emitGizmos(Lnet/minecraft/client/renderer/culling/Frustum;DDDF)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$skipIdleDebugRenderers(
        Frustum frustum,
        double camX,
        double camY,
        double camZ,
        float partialTick,
        CallbackInfo ci
    ) {
        if (!AnvilConfigHolder.get().skipIdleDebugRenderers()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null
            && mc.debugEntries != null
            && mc.debugEntries.getCurrentlyEnabledVersion() == this.lastDebugEntriesVersion
            && this.renderers.isEmpty()) {
            ci.cancel();
        }
    }
}
