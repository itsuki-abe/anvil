package dev.itsuki.anvil.mixin.client.culling;

import dev.itsuki.anvil.client.chunkrender.AnvilSectionResultsBucketAccess;
import dev.itsuki.anvil.client.culling.AnvilAnimatedSpriteTracker;
import dev.itsuki.anvil.client.culling.AnvilCompiledSectionMeshAccess;
import dev.itsuki.anvil.client.culling.CullingLayouts;
import java.util.BitSet;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CompiledSectionMesh.class)
public abstract class CompiledSectionMeshMixin implements AnvilCompiledSectionMeshAccess {
    @Unique
    private long anvil$visibilityMask;

    @Unique
    private long[] anvil$animatedSpriteWords;

    @Unique
    private int[] anvil$solidBucketCounts;

    @Unique
    private int[] anvil$cutoutBucketCounts;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void anvil$cacheVisibilityAndAnimatedSprites(
        TranslucencyPointOfView translucencyPointOfView,
        SectionCompiler.Results results,
        long compileTaskStartTimeNs,
        CallbackInfo ci
    ) {
        if (results != null && results.visibilitySet != null) {
            BitSet data = ((VisibilitySetDataAccessor) results.visibilitySet).anvil$getData();
            if (data != null && !data.isEmpty()) {
                long[] raw = data.toLongArray();
                this.anvil$visibilityMask = raw.length > 0 ? (raw[0] & CullingLayouts.ANVIL_SEC_VIS_MASK_ALL) : 0L;
            }
        }
        if (((Object) results) instanceof AnvilSectionResultsBucketAccess bucketResults) {
            this.anvil$solidBucketCounts = bucketResults.anvil$solidBucketCounts();
            this.anvil$cutoutBucketCounts = bucketResults.anvil$cutoutBucketCounts();
        }
        if (results != null && !results.renderedLayers.isEmpty() && !AnvilAnimatedSpriteTracker.isChunkRenderConflictYielded()) {
            AnvilAnimatedSpriteTracker.AtlasUvTable table = AnvilAnimatedSpriteTracker.currentBlocksUvTable();
            if (table != null) {
                this.anvil$animatedSpriteWords = table.scanMeshBakedQuadTrailers(results.renderedLayers);
            }
        }
    }

    @Override
    public long anvil$visibilityMask() {
        return this.anvil$visibilityMask;
    }

    @Override
    public long[] anvil$animatedSpriteWords() {
        return this.anvil$animatedSpriteWords;
    }

    @Override
    public int[] anvil$solidBucketCounts() {
        return this.anvil$solidBucketCounts;
    }

    @Override
    public int[] anvil$cutoutBucketCounts() {
        return this.anvil$cutoutBucketCounts;
    }
}
