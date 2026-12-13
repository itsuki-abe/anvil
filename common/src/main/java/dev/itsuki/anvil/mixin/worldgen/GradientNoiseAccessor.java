package dev.itsuki.anvil.mixin.worldgen;

import net.minecraft.world.level.levelgen.synth.GradientNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(GradientNoise.class)
public interface GradientNoiseAccessor {
    @Accessor("perms")
    byte[] anvilGetPerms();

    @Accessor("offsetX")
    double anvilGetOffsetX();

    @Accessor("offsetY")
    double anvilGetOffsetY();

    @Accessor("offsetZ")
    double anvilGetOffsetZ();
}
