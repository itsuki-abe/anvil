package dev.itsuki.anvil.mixin.offheap;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.offheap.dedup.AnvilOffheapDedupPool;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase$Cache")
public abstract class BlockStateCacheDedupMixin {
    @Shadow
    @Final
    @Mutable
    public VoxelShape collisionShape;

    @Shadow
    @Final
    @Mutable
    private boolean[] faceSturdy;

    @Inject(
        method = "<init>(Lnet/minecraft/world/level/block/state/BlockState;)V",
        at = @At("RETURN")
    )
    private void anvil$dedupCacheFields(BlockState state, CallbackInfo ci) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.OFFHEAP_CORE)) {
            return;
        }
        this.faceSturdy = AnvilOffheapDedupPool.internFaceSturdy(this.faceSturdy);
        this.collisionShape = AnvilOffheapDedupPool.internVoxelShape(this.collisionShape);
    }
}
