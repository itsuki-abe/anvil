package dev.itsuki.anvil.mixin.worldgen;

import net.minecraft.world.level.levelgen.synth.SmearedPerlinNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SmearedPerlinNoise.class)
public interface SmearedPerlinNoiseAccessor {
    @Accessor("fudgeYScale")
    double anvilGetFudgeYScale();
}
