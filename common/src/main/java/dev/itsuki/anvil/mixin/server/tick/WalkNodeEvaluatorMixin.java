package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.server.tick.AnvilCachedPathTypeAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(WalkNodeEvaluator.class)
public abstract class WalkNodeEvaluatorMixin {
    @Inject(method = "getPathTypeFromState", at = @At("HEAD"), cancellable = true)
    private static void anvil$readCachedPathType(BlockGetter level, BlockPos pos, CallbackInfoReturnable<PathType> cir) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.ENTITY_SPATIAL) || !AnvilConfigHolder.get().optimizeMobAiAndPoi()) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        PathType cached = ((AnvilCachedPathTypeAccess) state).anvil$getCachedPathType();
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "getPathTypeFromState", at = @At("RETURN"))
    private static void anvil$writeCachedPathType(BlockGetter level, BlockPos pos, CallbackInfoReturnable<PathType> cir) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.ENTITY_SPATIAL) || !AnvilConfigHolder.get().optimizeMobAiAndPoi()) {
            return;
        }
        PathType computed = cir.getReturnValue();
        if (computed != null) {
            BlockState state = level.getBlockState(pos);
            ((AnvilCachedPathTypeAccess) state).anvil$setCachedPathType(computed);
        }
    }
}
