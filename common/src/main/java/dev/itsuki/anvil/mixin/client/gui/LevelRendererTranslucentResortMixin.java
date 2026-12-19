package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.client.gui.AnvilTranslucentSortState;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererTranslucentResortMixin {
    @Inject(method = "scheduleResort", at = @At("HEAD"), cancellable = true)
    private void anvil$throttleTranslucentResort(
        SectionRenderDispatcher.RenderSection section,
        TranslucencyPointOfView pointOfView,
        Vec3 cameraPos,
        boolean forceResort,
        boolean isInCameraSection,
        CallbackInfo ci
    ) {
        if (section == null || cameraPos == null) {
            return;
        }
        if (AnvilConfigHolder.get().translucentSortCameraDelta() <= 0.0F) {
            return;
        }
        if (AnvilTranslucentSortState.shouldSkipSort(section.getSectionNode(), cameraPos.x, cameraPos.y, cameraPos.z)) {
            ci.cancel();
        }
    }
}
