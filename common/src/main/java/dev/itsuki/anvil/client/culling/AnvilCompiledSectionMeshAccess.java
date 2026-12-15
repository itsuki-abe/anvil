package dev.itsuki.anvil.client.culling;

public interface AnvilCompiledSectionMeshAccess {
    long anvil$visibilityMask();

    long[] anvil$animatedSpriteWords();

    int[] anvil$solidBucketCounts();

    int[] anvil$cutoutBucketCounts();
}
