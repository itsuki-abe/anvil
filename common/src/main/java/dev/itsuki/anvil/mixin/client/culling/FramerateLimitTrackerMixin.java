package dev.itsuki.anvil.mixin.client.culling;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import com.mojang.blaze3d.platform.Window;
import dev.itsuki.anvil.client.culling.AnvilDynamicFpsController;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(FramerateLimitTracker.class)
public abstract class FramerateLimitTrackerMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    private int framerateLimit;

    @Inject(method = "getFramerateLimit()I", at = @At("RETURN"), cancellable = true)
    private void anvil$applyDynamicFpsLimit(CallbackInfoReturnable<Integer> cir) {
        if (AnvilDynamicFpsController.isDynamicFpsLoaded()) {
            return;
        }
        Window window = this.minecraft.getWindow();
        if (window == null) {
            return;
        }
        int vanillaLimit = cir.getReturnValueI();
        int resolved = AnvilDynamicFpsController.resolveFramerateLimit(
            this.framerateLimit,
            vanillaLimit,
            window.isIconified(),
            window.isFocused()
        );
        if (resolved != vanillaLimit) {
            cir.setReturnValue(resolved);
        }
    }
}
