package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.server.tick.AnvilHopperCacheAccess;
import dev.itsuki.anvil.server.tick.AnvilHopperSleepTracker;
import dev.itsuki.anvil.server.tick.AnvilVersionedContainer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(HopperBlockEntity.class)
public abstract class HopperBlockEntityMixin implements AnvilHopperCacheAccess {
    @Unique
    private final AnvilHopperSleepTracker anvil$targetFullTracker = new AnvilHopperSleepTracker();

    @Shadow
    private static boolean isFullContainer(Container container, Direction direction) {
        throw new AssertionError();
    }

    @Override
    public boolean anvil$isCachedTargetFull(Container target, int facingOrdinal) {
        if (target instanceof WorldlyContainer || !(target instanceof AnvilVersionedContainer vc)) {
            return false;
        }
        return this.anvil$targetFullTracker.isSleeping(target, vc.anvil$getModCount(), facingOrdinal);
    }

    @Override
    public void anvil$recordTargetFull(Container target, int facingOrdinal) {
        if (target instanceof WorldlyContainer || !(target instanceof AnvilVersionedContainer vc)) {
            this.anvil$targetFullTracker.clear();
            return;
        }
        this.anvil$targetFullTracker.markSleeping(target, vc.anvil$getModCount(), facingOrdinal);
    }

    @Override
    public void anvil$clearTargetFull() {
        this.anvil$targetFullTracker.clear();
    }

    @Redirect(
        method = "ejectItems",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/entity/HopperBlockEntity;isFullContainer(Lnet/minecraft/world/Container;Lnet/minecraft/core/Direction;)Z"
        )
    )
    private static boolean anvil$cachedIsFullContainer(
        Container target,
        Direction direction,
        Level level,
        BlockPos pos,
        HopperBlockEntity hopper
    ) {
        if (!AnvilConfigHolder.get().optimizeHoppers()) {
            return isFullContainer(target, direction);
        }
        AnvilHopperCacheAccess access = (AnvilHopperCacheAccess) hopper;
        int facingOrdinal = direction.ordinal();
        if (access.anvil$isCachedTargetFull(target, facingOrdinal)) {
            return true;
        }
        boolean full = isFullContainer(target, direction);
        if (full) {
            access.anvil$recordTargetFull(target, facingOrdinal);
        } else {
            access.anvil$clearTargetFull();
        }
        return full;
    }
}
