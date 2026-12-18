package dev.itsuki.anvil.mixin.lightredstone;

import net.minecraft.world.level.block.RedstoneWireBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RedstoneWireBlock.class)
public interface RedstoneWireBlockAccessor {
    @Accessor("shouldSignal")
    boolean anvil$isShouldSignal();

    @Accessor("shouldSignal")
    void anvil$setShouldSignal(boolean shouldSignal);
}
