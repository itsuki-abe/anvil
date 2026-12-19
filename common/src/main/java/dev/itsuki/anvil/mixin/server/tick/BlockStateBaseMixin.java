package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.server.tick.AnvilCachedPathTypeAccess;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.pathfinder.PathType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class BlockStateBaseMixin implements AnvilCachedPathTypeAccess {
    @Unique
    private PathType anvil$cachedPathType;

    @Override
    public PathType anvil$getCachedPathType() {
        return this.anvil$cachedPathType;
    }

    @Override
    public void anvil$setCachedPathType(PathType pathType) {
        this.anvil$cachedPathType = pathType;
    }

    @Inject(method = "initCache", at = @At("HEAD"))
    private void anvil$resetPathTypeCache(CallbackInfo ci) {
        this.anvil$cachedPathType = null;
    }
}
