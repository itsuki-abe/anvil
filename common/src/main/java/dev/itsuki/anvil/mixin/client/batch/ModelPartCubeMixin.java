package dev.itsuki.anvil.mixin.client.batch;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.itsuki.anvil.client.batch.AnvilBatchBufferBuilder;
import dev.itsuki.anvil.client.batch.AnvilBatchPacker;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelPart.Cube.class)
public abstract class ModelPartCubeMixin {
    @Shadow
    @Final
    public ModelPart.Polygon[] polygons;

    @Unique
    private long[] anvil$cubeTemplate;

    @Unique
    private int anvil$cubePolyCount;

    @Unique
    private boolean anvil$cubeTemplateReady;

    @Unique
    private long[] anvil$ensureCubeTemplate() {
        if (this.anvil$cubeTemplateReady) {
            return this.anvil$cubeTemplate;
        }
        ModelPart.Polygon[] polys = this.polygons;
        long[] built = AnvilBatchPacker.buildModelCubeTemplate(polys);
        this.anvil$cubePolyCount = (polys != null && built != null) ? polys.length : 0;
        this.anvil$cubeTemplate = built;
        this.anvil$cubeTemplateReady = true;
        return built;
    }

    @Inject(
        method = "compile(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$compileFast(
        PoseStack.Pose pose,
        VertexConsumer consumer,
        int light,
        int overlay,
        int color,
        CallbackInfo ci
    ) {
        if (!AnvilBatchPacker.isBatchImmediateActive() || Boolean.getBoolean("anvil.forceJavaFallback")) {
            return;
        }
        if (!(consumer instanceof AnvilBatchBufferBuilder bb)) {
            return;
        }
        int fmt = bb.anvil$batchFormatKind();
        if (fmt < 0) {
            return;
        }
        long[] template = this.anvil$ensureCubeTemplate();
        if (template == null) {
            return;
        }
        int polyCount = this.anvil$cubePolyCount;
        if (polyCount == 0) {
            ci.cancel();
            return;
        }
        if (AnvilBatchPacker.tryPackModelCubeRuntime(bb, fmt, pose, template, polyCount, light, overlay, color)) {
            ci.cancel();
        }
    }
}
