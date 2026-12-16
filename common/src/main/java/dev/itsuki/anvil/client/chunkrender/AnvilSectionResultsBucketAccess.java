package dev.itsuki.anvil.client.chunkrender;

public interface AnvilSectionResultsBucketAccess {
    int[] anvil$solidBucketCounts();

    int[] anvil$cutoutBucketCounts();

    void anvil$setBucketCounts(int[] solid, int[] cutout);
}
