package dev.itsuki.anvil.mixin.lightredstone;

import dev.itsuki.anvil.lightredstone.AnvilRedstoneWireSolver;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.Orientation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RedstoneWireBlock.class)
public abstract class RedstoneWireBlockMixin {
    @Inject(
        method = "neighborChanged(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/redstone/Orientation;Z)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$onNeighborChanged(
        BlockState state,
        Level level,
        BlockPos pos,
        Block fromBlock,
        Orientation orientation,
        boolean movedByPiston,
        CallbackInfo ci
    ) {
        if (!level.isClientSide()
            && fromBlock == (Object) this
            && AnvilRedstoneWireSolver.shouldSkipSolvedWireSelfUpdate(level, pos)
            && state.canSurvive(level, pos)) {
            ci.cancel();
        }
    }
}
