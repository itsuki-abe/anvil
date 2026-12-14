package dev.itsuki.anvil.mixin.client.batch;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.itsuki.anvil.client.batch.AnvilBatchBufferBuilder;
import dev.itsuki.anvil.client.batch.AnvilBatchPacker;
import dev.itsuki.anvil.client.platform.ClientPlatformHooks;
import java.util.List;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemFeatureRenderer.class)
public abstract class ItemFeatureRendererMixin extends RenderTypeFeatureRenderer<ItemFeatureRenderer.Submit> {
    @Shadow
    @Final
    private QuadInstance quadInstance;

    @Inject(method = "prepareMainSubmit", at = @At("HEAD"), cancellable = true)
    private void anvil$prepareMainSubmit(ItemFeatureRenderer.Submit submit, CallbackInfo ci) {
        if (!AnvilBatchPacker.isBatchImmediateActive()) {
            return;
        }
        ItemStackRenderState.FoilType foilType = submit.foilType();
        if (foilType == ItemStackRenderState.FoilType.SPECIAL) {
            return;
        }
        this.quadInstance.setLightCoords(submit.lightCoords());
        this.quadInstance.setOverlayCoords(submit.overlayCoords());
        List<BakedQuad> quads = submit.quads();
        int size = quads.size();
        if (size == 0) {
            ci.cancel();
            return;
        }
        boolean standardFoil = foilType == ItemStackRenderState.FoilType.STANDARD;
        PoseStack.Pose pose = submit.pose();
        int[] tintLayers = submit.tintLayers();
        ClientPlatformHooks platformHooks = ClientPlatformHooks.current();

        int idx = 0;
        while (idx < size) {
            BakedQuad firstQuad = quads.get(idx);
            boolean firstStandard = platformHooks.isStandardVanillaQuad(firstQuad);
            BakedQuad.MaterialInfo firstMat = firstQuad.materialInfo();
            RenderType rt = standardFoil ? firstMat.itemGlintRenderType() : firstMat.itemRenderType();
            int runEnd = idx + 1;
            if (firstStandard && rt.canConsolidateConsecutiveGeometry()) {
                while (runEnd < size) {
                    BakedQuad nextQuad = quads.get(runEnd);
                    if (!platformHooks.isStandardVanillaQuad(nextQuad)) {
                        break;
                    }
                    BakedQuad.MaterialInfo nextMat = nextQuad.materialInfo();
                    RenderType nextRt = standardFoil ? nextMat.itemGlintRenderType() : nextMat.itemRenderType();
                    if (nextRt != rt) {
                        break;
                    }
                    runEnd++;
                }
            }
            VertexConsumer vc = this.getVertexBuilder(rt);
            boolean packed = false;
            if (firstStandard && vc instanceof AnvilBatchBufferBuilder bb) {
                int fmt = bb.anvil$batchFormatKind();
                if (fmt >= 0) {
                    packed = AnvilBatchPacker.tryPackItemQuadRun(
                        bb,
                        fmt,
                        pose,
                        quads,
                        idx,
                        runEnd,
                        this.quadInstance,
                        tintLayers,
                        false,
                        -1
                    );
                }
            }
            if (!packed) {
                for (int q = idx; q < runEnd; q++) {
                    BakedQuad quad = quads.get(q);
                    BakedQuad.MaterialInfo mat = quad.materialInfo();
                    int color = -1;
                    if (mat.isTinted()) {
                        int tintIdx = mat.tintIndex();
                        if (tintIdx >= 0 && tintIdx < tintLayers.length) {
                            color = tintLayers[tintIdx];
                        }
                    }
                    this.quadInstance.setColor(color);
                    vc.putBakedQuad(pose, quad, this.quadInstance);
                }
            }
            idx = runEnd;
        }
        ci.cancel();
    }

    @Inject(method = "prepareOutlineSubmit", at = @At("HEAD"), cancellable = true)
    private void anvil$prepareOutlineSubmit(ItemFeatureRenderer.Submit submit, CallbackInfo ci) {
        if (!AnvilBatchPacker.isBatchImmediateActive()) {
            return;
        }
        List<BakedQuad> quads = submit.quads();
        int size = quads.size();
        if (size == 0) {
            ci.cancel();
            return;
        }
        PoseStack.Pose pose = submit.pose();
        int outlineColor = submit.outlineColor();
        ClientPlatformHooks platformHooks = ClientPlatformHooks.current();

        int idx = 0;
        while (idx < size) {
            BakedQuad firstQuad = quads.get(idx);
            RenderType outlineRt = firstQuad.materialInfo().itemRenderType().outline().orElse(null);
            if (outlineRt == null) {
                idx++;
                continue;
            }
            boolean firstStandard = platformHooks.isStandardVanillaQuad(firstQuad);
            int runEnd = idx + 1;
            if (firstStandard && outlineRt.canConsolidateConsecutiveGeometry()) {
                while (runEnd < size) {
                    BakedQuad nextQuad = quads.get(runEnd);
                    if (!platformHooks.isStandardVanillaQuad(nextQuad)) {
                        break;
                    }
                    RenderType nextRt = nextQuad.materialInfo().itemRenderType().outline().orElse(null);
                    if (nextRt != outlineRt) {
                        break;
                    }
                    runEnd++;
                }
            }
            this.quadInstance.setColor(outlineColor);
            VertexConsumer vc = this.getVertexBuilder(outlineRt);
            boolean packed = false;
            if (firstStandard && vc instanceof AnvilBatchBufferBuilder bb) {
                int fmt = bb.anvil$batchFormatKind();
                if (fmt >= 0) {
                    packed = AnvilBatchPacker.tryPackItemQuadRun(
                        bb,
                        fmt,
                        pose,
                        quads,
                        idx,
                        runEnd,
                        this.quadInstance,
                        null,
                        true,
                        outlineColor
                    );
                }
            }
            if (!packed) {
                for (int q = idx; q < runEnd; q++) {
                    vc.putBakedQuad(pose, quads.get(q), this.quadInstance);
                }
            }
            idx = runEnd;
        }
        ci.cancel();
    }
}
