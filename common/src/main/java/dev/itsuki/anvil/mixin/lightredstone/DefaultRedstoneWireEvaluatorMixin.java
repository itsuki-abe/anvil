package dev.itsuki.anvil.mixin.lightredstone;

import dev.itsuki.anvil.lightredstone.AnvilRedstoneWireSolver;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.DefaultRedstoneWireEvaluator;
import net.minecraft.world.level.redstone.Orientation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(DefaultRedstoneWireEvaluator.class)
public abstract class DefaultRedstoneWireEvaluatorMixin {
    @Inject(
        method = "updatePowerStrength(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/redstone/Orientation;Z)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$onUpdatePowerStrength(
        Level level,
        BlockPos pos,
        BlockState state,
        Orientation orientation,
        boolean shapeUpdateWiresAroundInitialPosition,
        CallbackInfo ci
    ) {
        if ((Object) this.getClass() != DefaultRedstoneWireEvaluator.class) {
            return;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.LIGHTING_REDSTONE)) {
            return;
        }
        RedstoneWireBlock wireBlock = ((RedstoneWireEvaluatorAccessor) this).anvil$getWireBlock();
        if (wireBlock == null || wireBlock.getClass() != RedstoneWireBlock.class) {
            return;
        }
        if (AnvilRedstoneWireSolver.tryUpdatePowerStrength(level, pos, state, wireBlock)) {
            ci.cancel();
        }
    }
}
