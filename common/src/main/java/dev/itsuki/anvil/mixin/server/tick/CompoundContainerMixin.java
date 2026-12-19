package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.server.tick.AnvilVersionedContainer;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(CompoundContainer.class)
public abstract class CompoundContainerMixin implements AnvilVersionedContainer {
    @Shadow
    @Final
    private Container container1;

    @Shadow
    @Final
    private Container container2;

    @Override
    public long anvil$getModCount() {
        if (this.container1 instanceof AnvilVersionedContainer v1 && this.container2 instanceof AnvilVersionedContainer v2) {
            long c1 = v1.anvil$getModCount();
            long c2 = v2.anvil$getModCount();
            if (c1 >= 0L && c2 >= 0L) {
                return (c1 * 31L + c2) & Long.MAX_VALUE;
            }
        }
        return -1L;
    }

    @Override
    public void anvil$incrementModCount() {
        if (this.container1 instanceof AnvilVersionedContainer v1) {
            v1.anvil$incrementModCount();
        }
        if (this.container2 instanceof AnvilVersionedContainer v2) {
            v2.anvil$incrementModCount();
        }
    }
}
