package dev.itsuki.anvil.mixin.client.ebe;

import dev.itsuki.anvil.client.ebe.AnvilEbeBakedMeshEmitter;
import dev.itsuki.anvil.client.ebe.AnvilEbeController;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Inject(
        method = "tryExtractRenderState(Lnet/minecraft/world/level/block/entity/BlockEntity;FLnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;Z)Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;",
        at = @At("HEAD"),
        cancellable = true
    )
    private <E extends BlockEntity, S extends BlockEntityRenderState> void anvil$ebeTryExtract(
        E blockEntity,
        float partialTick,
        ModelFeatureRenderer.CrumblingOverlay breakProgress,
        boolean offScreen,
        CallbackInfoReturnable<S> cir
    ) {
        if (!AnvilEbeController.isActive() || !AnvilEbeController.isStaticCandidate(blockEntity)) {
            return;
        }
        boolean currentlyStatic = AnvilEbeController.isCurrentlyStatic(blockEntity);
        boolean useStatic = AnvilEbeController.evaluateStaticDispatch(
            blockEntity.getBlockPos(),
            currentlyStatic,
            breakProgress != null
        );
        if (useStatic) {
            AnvilEbeBakedMeshEmitter.BakedBlockEntityEntry entry =
                AnvilEbeBakedMeshEmitter.lookup(blockEntity.getBlockPos());
            if (entry != null && entry.bakedOnMatchingAtlas()) {
                cir.setReturnValue(null);
            }
        }
    }
}
