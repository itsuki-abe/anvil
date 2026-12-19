package dev.itsuki.anvil.mixin.offheap;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.offheap.dedup.AnvilOffheapDedupPool;
import net.minecraft.world.level.block.state.StateHolder;
import net.minecraft.world.level.block.state.properties.Property;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(StateHolder.class)
public abstract class StateHolderValuesDedupMixin<O, S> {
    @Shadow
    @Final
    @Mutable
    private Comparable<?>[] propertyValues;

    @Inject(
        method = "<init>(Ljava/lang/Object;[Lnet/minecraft/world/level/block/state/properties/Property;[Ljava/lang/Comparable;)V",
        at = @At("RETURN")
    )
    private void anvil$dedupPropertyValues(O owner, Property<?>[] keys, Comparable<?>[] values, CallbackInfo ci) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.OFFHEAP_CORE)) {
            return;
        }
        this.propertyValues = AnvilOffheapDedupPool.internPropertyValues(this.propertyValues);
    }
}
