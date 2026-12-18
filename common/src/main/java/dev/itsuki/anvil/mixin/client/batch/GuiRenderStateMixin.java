package dev.itsuki.anvil.mixin.client.batch;

import dev.itsuki.anvil.client.batch.AnvilTrackedBoundsList;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.util.List;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.ScreenArea;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GuiRenderState.class)
public abstract class GuiRenderStateMixin {
    @Inject(method = "hasIntersection", at = @At("HEAD"), cancellable = true)
    private void anvil$fastHasIntersection(
        ScreenRectangle bounds,
        List<? extends ScreenArea> list,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.BATCH_IMMEDIATE) || Boolean.getBoolean("anvil.forceJavaFallback")) {
            return;
        }
        if (list instanceof AnvilTrackedBoundsList<?> tracked) {
            cir.setReturnValue(tracked.intersects(bounds));
        }
    }
}
