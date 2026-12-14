package dev.itsuki.anvil.mixin.client.culling;

import dev.itsuki.anvil.client.culling.AnvilSectionOcclusionGraphAccess;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
public abstract class CameraFrustumCaptureMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    private Frustum capturedFrustum;

    @Shadow
    private boolean captureFrustum;

    @Unique
    private AnvilSectionOcclusionGraphAccess anvil$sectionGraphAccess() {
        if (this.minecraft == null
            || this.minecraft.levelRenderer == null
            || this.minecraft.gameRenderer == null
            || this.minecraft.gameRenderer.mainCamera() != (Object) this) {
            return null;
        }
        return (AnvilSectionOcclusionGraphAccess) this.minecraft.levelRenderer.sectionOcclusionGraph();
    }

    @Inject(method = "captureFrustum", at = @At("RETURN"))
    private void anvil$onCaptureFrustum(CallbackInfo ci) {
        AnvilSectionOcclusionGraphAccess access = this.anvil$sectionGraphAccess();
        if (access != null) {
            access.anvil$onFrustumCaptureActivated();
        }
    }

    @Inject(method = "killFrustum", at = @At("RETURN"))
    private void anvil$onKillFrustum(CallbackInfo ci) {
        if (this.captureFrustum) {
            return;
        }
        AnvilSectionOcclusionGraphAccess access = this.anvil$sectionGraphAccess();
        if (access != null) {
            access.anvil$onFrustumCaptureCleared();
        }
    }

    @Inject(method = "prepareCullFrustum", at = @At("RETURN"))
    private void anvil$onPrepareCullFrustum(CallbackInfo ci) {
        AnvilSectionOcclusionGraphAccess access = this.anvil$sectionGraphAccess();
        if (access == null) {
            return;
        }
        if (this.capturedFrustum != null) {
            access.anvil$onFrustumCaptureActivated();
        } else {
            access.anvil$onFrustumCaptureCleared();
        }
    }
}
