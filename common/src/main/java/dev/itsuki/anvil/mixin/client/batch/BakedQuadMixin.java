package dev.itsuki.anvil.mixin.client.batch;

import dev.itsuki.anvil.client.batch.AnvilBakedQuadTemplateAccess;
import dev.itsuki.anvil.client.batch.AnvilBatchPacker;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(BakedQuad.class)
public abstract class BakedQuadMixin implements AnvilBakedQuadTemplateAccess {
    @Unique
    private long[] anvil$quadTemplate;

    @Override
    public long[] anvil$getOrBuildQuadTemplate() {
        long[] cached = this.anvil$quadTemplate;
        if (cached == null) {
            cached = AnvilBatchPacker.buildQuadTemplate((BakedQuad) (Object) this);
            this.anvil$quadTemplate = cached;
        }
        return cached;
    }
}
