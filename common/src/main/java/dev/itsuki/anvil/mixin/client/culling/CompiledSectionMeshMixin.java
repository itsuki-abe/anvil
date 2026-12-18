package dev.itsuki.anvil.mixin.client.culling;

import dev.itsuki.anvil.client.chunkrender.AnvilCachedLayerSlice;
import dev.itsuki.anvil.client.chunkrender.AnvilSectionResultsBucketAccess;
import dev.itsuki.anvil.client.culling.AnvilAnimatedSpriteTracker;
import dev.itsuki.anvil.client.culling.AnvilCompiledSectionMeshAccess;
import dev.itsuki.anvil.client.culling.CullingLayouts;
import dev.itsuki.anvil.mixin.client.chunkrender.VisibilitySetAccessor;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.util.BitSet;
import java.util.Map;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CompiledSectionMesh.class)
public abstract class CompiledSectionMeshMixin implements AnvilCompiledSectionMeshAccess {
    @Shadow
    @Final
    private Map<ChunkSectionLayer, SectionMesh.SectionDraw> draws;

    @Unique
    private long anvil$visibilityMask;

    @Unique
    private long[] anvil$animatedSpriteWords;

    @Unique
    private int[] anvil$solidBucketCounts;

    @Unique
    private int[] anvil$cutoutBucketCounts;

    @Unique
    private int anvil$renderableLayerMask;

    @Unique
    private AnvilCachedLayerSlice[] anvil$layerSlices;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void anvil$cacheVisibilityAndAnimatedSprites(
        TranslucencyPointOfView translucencyPointOfView,
        SectionCompiler.Results results,
        long compileTaskStartTimeNs,
        CallbackInfo ci
    ) {
        ModuleRegistry reg = ModuleRegistry.global();
        boolean forceFallback = Boolean.getBoolean("anvil.forceJavaFallback");
        boolean chunkRenderAllowed = !forceFallback
            && reg.descriptor(AnvilModuleId.CHUNK_RENDER).state().allowsMixinInjection();
        boolean clientCullingAllowed = !forceFallback
            && reg.descriptor(AnvilModuleId.CLIENT_CULLING).state().allowsMixinInjection();

        if (chunkRenderAllowed) {
            int layerMask = 0;
            if (this.draws != null && !this.draws.isEmpty()) {
                for (ChunkSectionLayer layer : this.draws.keySet()) {
                    layerMask |= (1 << layer.ordinal());
                }
            }
            this.anvil$renderableLayerMask = layerMask;
            if (layerMask != 0) {
                this.anvil$layerSlices = new AnvilCachedLayerSlice[3];
            }
            if (((Object) results) instanceof AnvilSectionResultsBucketAccess bucketResults) {
                this.anvil$solidBucketCounts = bucketResults.anvil$solidBucketCounts();
                this.anvil$cutoutBucketCounts = bucketResults.anvil$cutoutBucketCounts();
            }
        }

        if (clientCullingAllowed) {
            if (results != null && results.visibilitySet != null) {
                BitSet data = null;
                Object visObj = results.visibilitySet;
                if (visObj instanceof VisibilitySetDataAccessor visAcc) {
                    data = visAcc.anvil$getData();
                } else if (visObj instanceof VisibilitySetAccessor chunkVisAcc) {
                    data = chunkVisAcc.anvil$data();
                }
                if (data != null && !data.isEmpty()) {
                    long[] raw = data.toLongArray();
                    this.anvil$visibilityMask = raw.length > 0 ? (raw[0] & CullingLayouts.ANVIL_SEC_VIS_MASK_ALL) : 0L;
                }
            }
            if (results != null && !results.renderedLayers.isEmpty() && !AnvilAnimatedSpriteTracker.isChunkRenderConflictYielded()) {
                AnvilAnimatedSpriteTracker.AtlasUvTable table = AnvilAnimatedSpriteTracker.currentBlocksUvTable();
                if (table != null) {
                    this.anvil$animatedSpriteWords = table.scanMeshBakedQuadTrailers(results.renderedLayers);
                }
            }
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void anvil$onClose(CallbackInfo ci) {
        this.anvil$renderableLayerMask = 0;
        AnvilCachedLayerSlice[] slices = this.anvil$layerSlices;
        if (slices != null) {
            slices[0] = null;
            slices[1] = null;
            slices[2] = null;
        }
    }

    @Inject(method = "setVertexBufferUploaded", at = @At("HEAD"))
    private void anvil$onVertexBufferUploaded(ChunkSectionLayer layer, CallbackInfo ci) {
        if (layer != null) {
            this.anvil$invalidateLayerSlice(layer.ordinal());
        }
    }

    @Inject(method = "setIndexBufferUploaded", at = @At("HEAD"))
    private void anvil$onIndexBufferUploaded(ChunkSectionLayer layer, CallbackInfo ci) {
        if (layer != null) {
            this.anvil$invalidateLayerSlice(layer.ordinal());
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

    @Override
    public int anvil$renderableLayerMask() {
        return this.anvil$renderableLayerMask;
    }

    @Override
    public AnvilCachedLayerSlice[] anvil$cachedLayerSlices() {
        return this.anvil$layerSlices;
    }

    @Override
    public void anvil$invalidateLayerSlice(int layerOrdinal) {
        AnvilCachedLayerSlice[] slices = this.anvil$layerSlices;
        if (slices != null) {
            slices[layerOrdinal] = null;
        }
    }

    @Override
    public void anvil$invalidateAllLayerSlices() {
        AnvilCachedLayerSlice[] slices = this.anvil$layerSlices;
        if (slices != null) {
            slices[0] = null;
            slices[1] = null;
            slices[2] = null;
        }
    }
}
