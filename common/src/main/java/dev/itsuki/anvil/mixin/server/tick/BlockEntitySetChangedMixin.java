package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.server.tick.AnvilVersionedContainer;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlockEntity.class)
public abstract class BlockEntitySetChangedMixin {
    @Inject(method = "setChanged()V", at = @At("TAIL"))
    private void anvil$onBlockEntitySetChanged(CallbackInfo ci) {
        if ((Object) this instanceof AnvilVersionedContainer vc) {
            vc.anvil$incrementModCount();
        }
    }
}
