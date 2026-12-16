package dev.itsuki.anvil.client.chunkrender;

import java.util.List;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.world.level.block.entity.BlockEntity;

public interface AnvilRenderSectionFastAccess {
    record Snapshot(
        int renderableLayerMask,
        CompiledSectionMesh compiledMesh,
        AnvilCachedLayerSlice[] layerSlices,
        List<BlockEntity> renderableBlockEntities
    ) {
        public static final Snapshot EMPTY = new Snapshot(0, null, null, null);
    }

    Snapshot anvil$snapshot();

    int anvil$renderableLayerMask();

    CompiledSectionMesh anvil$compiledMesh();

    AnvilCachedLayerSlice[] anvil$layerSlices();

    List<BlockEntity> anvil$renderableBlockEntities();

    int anvil$originX();

    int anvil$originY();

    int anvil$originZ();
}
