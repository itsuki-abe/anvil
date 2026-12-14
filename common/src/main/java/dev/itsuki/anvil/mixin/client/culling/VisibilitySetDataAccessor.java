package dev.itsuki.anvil.mixin.client.culling;

import java.util.BitSet;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(VisibilitySet.class)
public interface VisibilitySetDataAccessor {
    @Accessor("data")
    BitSet anvil$getData();
}
