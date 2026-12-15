package dev.itsuki.anvil.mixin.client.chunkrender;

import dev.itsuki.anvil.client.chunkrender.AnvilCachedLayerSlice;
import dev.itsuki.anvil.client.chunkrender.AnvilRenderSectionEpochs;
import dev.itsuki.anvil.client.chunkrender.AnvilRenderSectionFastAccess;
import dev.itsuki.anvil.client.culling.AnvilCompiledSectionMeshAccess;
import java.util.List;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class RenderSectionMixin implements AnvilRenderSectionFastAccess {
    @Unique
    private int anvil$renderableLayerMask;

    @Unique
    private CompiledSectionMesh anvil$compiledMesh;

    @Unique
    private AnvilCachedLayerSlice[] anvil$layerSlices;

    @Unique
    private List<BlockEntity> anvil$renderableBlockEntities;

    @Unique
    private int anvil$originX;

    @Unique
    private int anvil$originY;

    @Unique
    private int anvil$originZ;

    @Inject(method = "setSectionNode", at = @At("TAIL"))
    private void anvil$cacheSectionOrigin(long sectionNode, CallbackInfo ci) {
        this.anvil$originX = SectionPos.sectionToBlockCoord(SectionPos.x(sectionNode));
        this.anvil$originY = SectionPos.sectionToBlockCoord(SectionPos.y(sectionNode));
        this.anvil$originZ = SectionPos.sectionToBlockCoord(SectionPos.z(sectionNode));
        AnvilRenderSectionEpochs.bumpMeshEpoch();
    }

    @Inject(method = "setSectionMesh", at = @At("HEAD"))
    private void anvil$cacheSectionMeshFastFields(SectionMesh mesh, CallbackInfoReturnable<SectionMesh> cir) {
        if (mesh instanceof CompiledSectionMesh compiled && mesh instanceof AnvilCompiledSectionMeshAccess acc) {
            int mask = acc.anvil$renderableLayerMask();
            this.anvil$compiledMesh = compiled;
            this.anvil$layerSlices = acc.anvil$cachedLayerSlices();
            this.anvil$renderableLayerMask = mask;
            List<BlockEntity> blockEntities = compiled.getRenderableBlockEntities();
            this.anvil$renderableBlockEntities = (blockEntities != null && !blockEntities.isEmpty()) ? blockEntities : null;
        } else {
            this.anvil$renderableLayerMask = 0;
            this.anvil$compiledMesh = null;
            this.anvil$layerSlices = null;
            List<BlockEntity> blockEntities = mesh != null ? mesh.getRenderableBlockEntities() : null;
            this.anvil$renderableBlockEntities = (blockEntities != null && !blockEntities.isEmpty()) ? blockEntities : null;
        }
        AnvilRenderSectionEpochs.bumpMeshEpoch();
    }

    @Inject(method = "reset", at = @At("HEAD"))
    private void anvil$clearSectionMeshFastFields(CallbackInfo ci) {
        this.anvil$renderableLayerMask = 0;
        this.anvil$compiledMesh = null;
        this.anvil$layerSlices = null;
        this.anvil$renderableBlockEntities = null;
        AnvilRenderSectionEpochs.bumpMeshEpoch();
    }

    @Override
    public int anvil$renderableLayerMask() {
        return this.anvil$renderableLayerMask;
    }

    @Override
    public CompiledSectionMesh anvil$compiledMesh() {
        return this.anvil$compiledMesh;
    }

    @Override
    public AnvilCachedLayerSlice[] anvil$layerSlices() {
        return this.anvil$layerSlices;
    }

    @Override
    public List<BlockEntity> anvil$renderableBlockEntities() {
        return this.anvil$renderableBlockEntities;
    }

    @Override
    public int anvil$originX() {
        return this.anvil$originX;
    }

    @Override
    public int anvil$originY() {
        return this.anvil$originY;
    }

    @Override
    public int anvil$originZ() {
        return this.anvil$originZ;
    }
}
