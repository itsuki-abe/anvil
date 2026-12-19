package dev.itsuki.anvil.mixin.client.ebe;

import dev.itsuki.anvil.client.ebe.AnvilMoreCulling;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import net.minecraft.client.renderer.blockentity.AbstractSignRenderer;
import net.minecraft.client.renderer.blockentity.state.SignRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractSignRenderer.class)
public abstract class AbstractSignRendererMixin<S extends SignRenderState> {
    @Inject(
        method = "extractRenderState(Lnet/minecraft/world/level/block/entity/SignBlockEntity;Lnet/minecraft/client/renderer/blockentity/state/SignRenderState;FLnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;)V",
        at = @At("TAIL")
    )
    private void anvil$cullDistantSignText(
        SignBlockEntity blockEntity,
        S state,
        float partialTick,
        Vec3 cameraPos,
        ModelFeatureRenderer.CrumblingOverlay breakProgress,
        CallbackInfo ci
    ) {
        int maxDist = AnvilConfigHolder.get().signTextCullDistance();
        double distSq = cameraPos.distanceToSqr(Vec3.atCenterOf(blockEntity.getBlockPos()));
        if (AnvilMoreCulling.shouldCullByDistance(distSq, maxDist)) {
            state.frontText = null;
            state.backText = null;
        }
    }
}
