package dev.itsuki.anvil.mixin.client.culling;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Particle.class)
public interface ParticleAccessor {
    @Accessor("x")
    double anvil$getX();

    @Accessor("y")
    double anvil$getY();

    @Accessor("z")
    double anvil$getZ();
}
