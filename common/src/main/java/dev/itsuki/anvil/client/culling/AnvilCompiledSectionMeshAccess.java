package dev.itsuki.anvil.client.culling;

import dev.itsuki.anvil.client.chunkrender.AnvilCachedLayerSlice;

public interface AnvilCompiledSectionMeshAccess {
    long anvil$visibilityMask();

    long[] anvil$animatedSpriteWords();

    int[] anvil$solidBucketCounts();

    int[] anvil$cutoutBucketCounts();

    int anvil$renderableLayerMask();

    AnvilCachedLayerSlice[] anvil$cachedLayerSlices();

    void anvil$invalidateLayerSlice(int layerOrdinal);

    void anvil$invalidateAllLayerSlices();
}
