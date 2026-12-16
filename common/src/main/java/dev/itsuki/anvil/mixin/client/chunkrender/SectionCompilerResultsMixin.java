package dev.itsuki.anvil.mixin.client.chunkrender;

import dev.itsuki.anvil.client.chunkrender.AnvilSectionResultsBucketAccess;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SectionCompiler.Results.class)
public abstract class SectionCompilerResultsMixin implements AnvilSectionResultsBucketAccess {
    @Unique
    private int[] anvil$solidBucketCounts;

    @Unique
    private int[] anvil$cutoutBucketCounts;

    @Override
    public int[] anvil$solidBucketCounts() {
        return this.anvil$solidBucketCounts;
    }

    @Override
    public int[] anvil$cutoutBucketCounts() {
        return this.anvil$cutoutBucketCounts;
    }

    @Override
    public void anvil$setBucketCounts(int[] solid, int[] cutout) {
        this.anvil$solidBucketCounts = solid;
        this.anvil$cutoutBucketCounts = cutout;
    }
}
