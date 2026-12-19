package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.server.tick.AnvilVersionedContainer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SimpleContainer.class)
public abstract class SimpleContainerMixin implements AnvilVersionedContainer {
    @Unique
    private long anvil$modCount = 0L;

    @Override
    public long anvil$getModCount() {
        return this.anvil$modCount;
    }

    @Override
    public void anvil$incrementModCount() {
        this.anvil$modCount++;
    }

    @Inject(method = "setChanged", at = @At("TAIL"))
    private void anvil$onSetChanged(CallbackInfo ci) {
        this.anvil$modCount++;
    }

    @Inject(method = "setItem", at = @At("TAIL"))
    private void anvil$onSetItem(int slot, ItemStack stack, CallbackInfo ci) {
        this.anvil$modCount++;
    }

    @Inject(method = "removeItem", at = @At("RETURN"))
    private void anvil$onRemoveItem(int slot, int amount, CallbackInfoReturnable<ItemStack> cir) {
        this.anvil$modCount++;
    }

    @Inject(method = "removeItemNoUpdate", at = @At("RETURN"))
    private void anvil$onRemoveItemNoUpdate(int slot, CallbackInfoReturnable<ItemStack> cir) {
        this.anvil$modCount++;
    }

    @Inject(method = "clearContent", at = @At("TAIL"))
    private void anvil$onClearContent(CallbackInfo ci) {
        this.anvil$modCount++;
    }
}
