package dev.itsuki.anvil.client.chunkrender;

import java.util.List;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.world.level.block.entity.BlockEntity;

public interface AnvilRenderSectionFastAccess {
    int anvil$renderableLayerMask();

    CompiledSectionMesh anvil$compiledMesh();

    AnvilCachedLayerSlice[] anvil$layerSlices();

    List<BlockEntity> anvil$renderableBlockEntities();

    int anvil$originX();

    int anvil$originY();

    int anvil$originZ();
}
