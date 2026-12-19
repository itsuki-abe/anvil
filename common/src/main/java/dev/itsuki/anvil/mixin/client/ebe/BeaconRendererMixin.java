package dev.itsuki.anvil.mixin.client.ebe;

import dev.itsuki.anvil.client.ebe.AnvilMoreCulling;
import dev.itsuki.anvil.client.ebe.AnvilParticleCuller;
import net.minecraft.client.renderer.blockentity.BeaconRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BeaconBeamOwner;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BeaconRenderer.class)
public abstract class BeaconRendererMixin<T extends BlockEntity & BeaconBeamOwner> {
    @Inject(
        method = "shouldRender(Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/phys/Vec3;)Z",
        at = @At("RETURN"),
        cancellable = true
    )
    private void anvil$frustumCullBeaconBeam(
        T blockEntity,
        Vec3 cameraPos,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (!cir.getReturnValueZ()) {
            return;
        }
        Frustum frustum = AnvilParticleCuller.currentFrustum();
        if (frustum == null) {
            return;
        }
        BlockPos pos = blockEntity.getBlockPos();
        if (AnvilMoreCulling.shouldCullBeaconBeam(
            frustum,
            pos.getX(),
            pos.getY(),
            pos.getZ(),
            pos.getY() + BeaconRenderer.MAX_RENDER_Y
        )) {
            cir.setReturnValue(false);
        }
    }
}
