package dev.itsuki.anvil.mixin.client.batch;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.itsuki.anvil.client.batch.AnvilBatchBufferBuilder;
import dev.itsuki.anvil.client.batch.AnvilBatchPacker;
import java.util.List;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlockModelFeatureRenderer.class)
public abstract class BlockModelFeatureRendererMixin extends RenderTypeFeatureRenderer<BlockModelFeatureRenderer.Submit> {
    @Shadow
    @Final
    private QuadInstance quadInstance;

    @Shadow
    private static void putPartQuads(
        BlockStateModelPart part,
        PoseStack.Pose pose,
        QuadInstance quadInstance,
        int tintColor,
        int[] tintLayers,
        VertexConsumer consumer
    ) {}

    @Inject(method = "buildGroup", at = @At("HEAD"), cancellable = true)
    private void anvil$buildGroup(
        FeatureFrameContext context,
        List<BlockModelFeatureRenderer.Submit> submits,
        CallbackInfo ci
    ) {
        if (!AnvilBatchPacker.isBatchImmediateActive()) {
            return;
        }
        for (int i = 0, n = submits.size(); i < n; i++) {
            BlockModelFeatureRenderer.Submit submit = submits.get(i);
            VertexConsumer baseVc = this.getVertexBuilder(submit.renderType());
            VertexConsumer targetVc = submit.sheetedDecalPose() != null
                ? new SheetedDecalTextureGenerator(baseVc, submit.sheetedDecalPose(), 1.0f)
                : baseVc;
            this.quadInstance.setLightCoords(submit.lightCoords());
            this.quadInstance.setOverlayCoords(submit.overlayCoords());
            List<BlockStateModelPart> parts = submit.modelParts();
            boolean packed = false;
            if (submit.sheetedDecalPose() == null && targetVc instanceof AnvilBatchBufferBuilder bb) {
                int fmt = bb.anvil$batchFormatKind();
                if (fmt >= 0) {
                    packed = AnvilBatchPacker.tryPackBlockModelSubmit(
                        bb,
                        fmt,
                        submit.pose(),
                        parts,
                        this.quadInstance,
                        submit.tintColor(),
                        submit.tintLayers()
                    );
                }
            }
            if (!packed) {
                for (int p = 0, pLen = parts.size(); p < pLen; p++) {
                    putPartQuads(
                        parts.get(p),
                        submit.pose(),
                        this.quadInstance,
                        submit.tintColor(),
                        submit.tintLayers(),
                        targetVc
                    );
                }
            }
        }
        ci.cancel();
    }
}
