package dev.itsuki.anvil.mixin.client.chunkrender;

import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCopy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderSectionRegion.class)
public interface RenderSectionRegionAccessor {
    @Accessor("minSectionX")
    int anvil$minSectionX();

    @Accessor("minSectionY")
    int anvil$minSectionY();

    @Accessor("minSectionZ")
    int anvil$minSectionZ();

    @Accessor("sections")
    SectionCopy[] anvil$sections();
}
