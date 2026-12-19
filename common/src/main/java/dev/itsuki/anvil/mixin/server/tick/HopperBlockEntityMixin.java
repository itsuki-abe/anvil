package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.server.tick.AnvilHopperCacheAccess;
import dev.itsuki.anvil.server.tick.AnvilHopperSleepTracker;
import dev.itsuki.anvil.server.tick.AnvilVersionedContainer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(HopperBlockEntity.class)
public abstract class HopperBlockEntityMixin implements AnvilHopperCacheAccess {
    @Unique
    private static final int[] ANVIL_EMPTY_SLOTS = new int[0];

    @Unique
    private final AnvilHopperSleepTracker anvil$targetFullTracker = new AnvilHopperSleepTracker();

    @Unique
    private final AnvilHopperSleepTracker anvil$sourceEmptyTracker = new AnvilHopperSleepTracker();

    @Shadow
    private static boolean isFullContainer(Container container, Direction direction) {
        throw new AssertionError();
    }

    @Shadow
    private static int[] getSlots(Container container, Direction direction) {
        throw new AssertionError();
    }

    @Unique
    private static int anvil$sourcePosHash(Hopper hopper) {
        long packed = BlockPos.asLong(
            (int) Math.floor(hopper.getLevelX()),
            (int) Math.floor(hopper.getLevelY() + 1.0D),
            (int) Math.floor(hopper.getLevelZ())
        );
        return (int) (packed ^ (packed >>> 32));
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

    @Override
    public boolean anvil$isCachedSourceEmpty(Container source, int posHash) {
        if (source instanceof WorldlyContainer || !(source instanceof BlockEntity) || !(source instanceof AnvilVersionedContainer vc)) {
            return false;
        }
        return this.anvil$sourceEmptyTracker.isSleeping(source, vc.anvil$getModCount(), posHash);
    }

    @Override
    public void anvil$recordSourceEmpty(Container source, int posHash) {
        if (source instanceof WorldlyContainer || !(source instanceof BlockEntity) || !(source instanceof AnvilVersionedContainer vc)) {
            this.anvil$sourceEmptyTracker.clear();
            return;
        }
        this.anvil$sourceEmptyTracker.markSleeping(source, vc.anvil$getModCount(), posHash);
    }

    @Override
    public void anvil$clearSourceEmpty() {
        this.anvil$sourceEmptyTracker.clear();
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
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.ENTITY_SPATIAL) || !AnvilConfigHolder.get().optimizeHoppers()) {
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

    @Redirect(
        method = "suckInItems",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/entity/HopperBlockEntity;getSlots(Lnet/minecraft/world/Container;Lnet/minecraft/core/Direction;)[I"
        )
    )
    private static int[] anvil$cachedSourceSlots(
        Container source,
        Direction direction,
        Level level,
        Hopper hopper
    ) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.ENTITY_SPATIAL) || !AnvilConfigHolder.get().optimizeHoppers() || !(hopper instanceof HopperBlockEntity)) {
            return getSlots(source, direction);
        }
        AnvilHopperCacheAccess access = (AnvilHopperCacheAccess) hopper;
        int posHash = anvil$sourcePosHash(hopper);
        if (access.anvil$isCachedSourceEmpty(source, posHash)) {
            return ANVIL_EMPTY_SLOTS;
        }
        if (source instanceof BlockEntity && !(source instanceof WorldlyContainer) && source instanceof AnvilVersionedContainer) {
            if (source.isEmpty()) {
                access.anvil$recordSourceEmpty(source, posHash);
                return ANVIL_EMPTY_SLOTS;
            }
            access.anvil$clearSourceEmpty();
        }
        return getSlots(source, direction);
    }

    @Inject(method = "suckInItems", at = @At("RETURN"))
    private static void anvil$clearSourceCacheOnTransfer(Level level, Hopper hopper, CallbackInfoReturnable<Boolean> cir) {
        if (Boolean.TRUE.equals(cir.getReturnValue()) && hopper instanceof AnvilHopperCacheAccess access) {
            access.anvil$clearSourceEmpty();
        }
    }
}
