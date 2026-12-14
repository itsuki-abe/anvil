package dev.itsuki.anvil.client.chunkrender;

public record ChunkRenderStatsSnapshot(
    long visgraphsResolved,
    long bfsVoxelsVisited,
    long sortBatchesExecuted,
    long quadsSorted
) {}
