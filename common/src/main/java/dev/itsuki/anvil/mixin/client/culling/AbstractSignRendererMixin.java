package dev.itsuki.anvil.mixin.client.culling;

import dev.itsuki.anvil.AnvilStrictParity;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import net.minecraft.client.renderer.blockentity.AbstractSignRenderer;
import net.minecraft.client.renderer.blockentity.state.SignRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractSignRenderer.class)
public abstract class AbstractSignRendererMixin<S extends SignRenderState> {
    @Unique
    private static final double ANVIL_SIGN_TEXT_MAX_DIST_SQ = 2304.0D;

    @Inject(
        method = "extractRenderState(Lnet/minecraft/world/level/block/entity/SignBlockEntity;Lnet/minecraft/client/renderer/blockentity/state/SignRenderState;FLnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;)V",
        at = @At("TAIL")
    )
    private void anvil$cullDistantSignText(
        SignBlockEntity blockEntity,
        S state,
        float partialTick,
        Vec3 cameraPos,
        ModelFeatureRenderer.CrumblingOverlay crumbling,
        CallbackInfo ci
    ) {
        if (AnvilStrictParity.isEnabled() || cameraPos == null) {
            return;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)) {
            return;
        }
        BlockPos pos = blockEntity.getBlockPos();
        double dx = (double) pos.getX() + 0.5D - cameraPos.x;
        double dy = (double) pos.getY() + 0.5D - cameraPos.y;
        double dz = (double) pos.getZ() + 0.5D - cameraPos.z;
        if (dx * dx + dy * dy + dz * dz > ANVIL_SIGN_TEXT_MAX_DIST_SQ) {
            state.frontText = null;
            state.backText = null;
        }
    }
}
