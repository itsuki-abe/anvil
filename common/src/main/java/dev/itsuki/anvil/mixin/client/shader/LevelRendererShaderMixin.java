package dev.itsuki.anvil.mixin.client.shader;

import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.itsuki.anvil.client.shader.AnvilShaderPipelineController;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererShaderMixin {
    @Shadow
    @Final
    private GameRenderer gameRenderer;

    @Shadow
    @Final
    private TextureManager textureManager;

    @Shadow
    @Final
    private LevelRenderState levelRenderState;

    @Shadow
    public abstract ViewArea viewArea();

    @Shadow
    public abstract SectionRenderDispatcher sectionRenderDispatcher();

    @Inject(
        method = "render",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelTargetBundle;clear()V"
        )
    )
    private void anvil$executeActiveShaderpackPasses(
        GraphicsResourceAllocator resourceAllocator,
        boolean renderOutline,
        CameraRenderState cameraState,
        GpuBufferSlice fogBuffer,
        boolean consistentDepthRequired,
        CallbackInfo ci
    ) {
        if (!AnvilShaderPipelineController.hasWorkForFrame()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Path gameDir = (mc != null && mc.gameDirectory != null) ? mc.gameDirectory.toPath() : null;
        AnvilShaderPipelineController.executeFrameIfActive(
            gameDir,
            this.gameRenderer.mainRenderTarget(),
            this.viewArea(),
            this.sectionRenderDispatcher(),
            this.textureManager,
            this.levelRenderState,
            cameraState
        );
    }

    @Inject(method = "resize", at = @At("TAIL"))
    private void anvil$resizeShaderpackTargets(int width, int height, CallbackInfo ci) {
        if (AnvilShaderPipelineController.activePack() != null) {
            AnvilShaderPipelineController.onRendererResize(width, height);
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void anvil$closeShaderpackRenderer(CallbackInfo ci) {
        AnvilShaderPipelineController.onRendererClose();
    }
}
