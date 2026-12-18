package dev.itsuki.anvil.mixin.lightredstone;

import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.redstone.RedstoneWireEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RedstoneWireEvaluator.class)
public interface RedstoneWireEvaluatorAccessor {
    @Accessor("wireBlock")
    RedstoneWireBlock anvil$getWireBlock();
}
