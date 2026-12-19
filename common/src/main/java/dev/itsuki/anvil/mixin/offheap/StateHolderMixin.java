package dev.itsuki.anvil.mixin.offheap;

import dev.itsuki.anvil.offheap.AnvilCompactNeighborTable;
import dev.itsuki.anvil.offheap.AnvilCompactStateHolder;
import net.minecraft.world.level.block.state.StateHolder;
import net.minecraft.world.level.block.state.properties.Property;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(StateHolder.class)
public abstract class StateHolderMixin<O, S> implements AnvilCompactStateHolder<S> {
    @Shadow
    private S[][] neighbors;

    @Unique
    private AnvilCompactNeighborTable<S> anvil$compactTable;

    @Unique
    private int anvil$stateIndex;

    @Override
    public void anvil$initCompactTable(AnvilCompactNeighborTable<S> table, int stateIndex) {
        if (this.anvil$compactTable != null) {
            throw new IllegalStateException();
        }
        this.anvil$compactTable = table;
        this.anvil$stateIndex = stateIndex;
    }

    @Override
    public AnvilCompactNeighborTable<S> anvil$getCompactTable() {
        return this.anvil$compactTable;
    }

    @Override
    public int anvil$getStateIndex() {
        return this.anvil$stateIndex;
    }

    @Inject(
        method = "setValueInternal(Lnet/minecraft/world/level/block/state/properties/Property;ILjava/lang/Comparable;)Ljava/lang/Object;",
        at = @At("HEAD"),
        cancellable = true
    )
    private <T extends Comparable<T>> void anvil$setValueInternalCompact(
        Property<T> property,
        int propIndex,
        T value,
        CallbackInfoReturnable<S> cir
    ) {
        if (this.neighbors != null) {
            return;
        }
        AnvilCompactNeighborTable<S> table = this.anvil$compactTable;
        if (table == null) {
            return;
        }
        int valIdx = property.getInternalIndex(value);
        if (valIdx < 0) {
            return;
        }
        cir.setReturnValue(table.lookup(this.anvil$stateIndex, propIndex, valIdx));
    }
}
