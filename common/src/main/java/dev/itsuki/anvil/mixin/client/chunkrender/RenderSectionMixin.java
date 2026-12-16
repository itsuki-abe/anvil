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
    private volatile Snapshot anvil$snapshot = Snapshot.EMPTY;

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

    @Inject(method = "setSectionMesh", at = @At("RETURN"))
    private void anvil$cacheSectionMeshFastFields(SectionMesh mesh, CallbackInfoReturnable<SectionMesh> cir) {
        Snapshot next;
        if (mesh instanceof CompiledSectionMesh compiled && mesh instanceof AnvilCompiledSectionMeshAccess acc) {
            int mask = acc.anvil$renderableLayerMask();
            List<BlockEntity> blockEntities = compiled.getRenderableBlockEntities();
            List<BlockEntity> nonEmptyBes = (blockEntities != null && !blockEntities.isEmpty()) ? blockEntities : null;
            next = new Snapshot(mask, compiled, acc.anvil$cachedLayerSlices(), nonEmptyBes);
        } else {
            List<BlockEntity> blockEntities = mesh != null ? mesh.getRenderableBlockEntities() : null;
            List<BlockEntity> nonEmptyBes = (blockEntities != null && !blockEntities.isEmpty()) ? blockEntities : null;
            next = nonEmptyBes == null ? Snapshot.EMPTY : new Snapshot(0, null, null, nonEmptyBes);
        }
        this.anvil$snapshot = next;
        AnvilRenderSectionEpochs.bumpMeshEpoch();
    }

    @Inject(method = "reset", at = @At("RETURN"))
    private void anvil$clearSectionMeshFastFields(CallbackInfo ci) {
        this.anvil$snapshot = Snapshot.EMPTY;
        AnvilRenderSectionEpochs.bumpMeshEpoch();
    }

    @Override
    public Snapshot anvil$snapshot() {
        return this.anvil$snapshot;
    }

    @Override
    public int anvil$renderableLayerMask() {
        return this.anvil$snapshot.renderableLayerMask();
    }

    @Override
    public CompiledSectionMesh anvil$compiledMesh() {
        return this.anvil$snapshot.compiledMesh();
    }

    @Override
    public AnvilCachedLayerSlice[] anvil$layerSlices() {
        return this.anvil$snapshot.layerSlices();
    }

    @Override
    public List<BlockEntity> anvil$renderableBlockEntities() {
        return this.anvil$snapshot.renderableBlockEntities();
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
