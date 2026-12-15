package dev.itsuki.anvil.client.chunkrender;

import net.minecraft.client.renderer.chunk.CompiledSectionMesh;

public interface AnvilRenderSectionFastAccess {
    int anvil$renderableLayerMask();

    CompiledSectionMesh anvil$compiledMesh();

    AnvilCachedLayerSlice[] anvil$layerSlices();

    int anvil$originX();

    int anvil$originY();

    int anvil$originZ();
}
