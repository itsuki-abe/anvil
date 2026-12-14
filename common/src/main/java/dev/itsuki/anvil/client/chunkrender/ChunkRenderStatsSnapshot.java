package dev.itsuki.anvil.client.chunkrender;

public record ChunkRenderStatsSnapshot(
    long visgraphsResolved,
    long bfsVoxelsVisited,
    long sortBatchesExecuted,
    long quadsSorted
) {
    public static final ChunkRenderStatsSnapshot ZERO = new ChunkRenderStatsSnapshot(0L, 0L, 0L, 0L);

    public ChunkRenderStatsSnapshot add(ChunkRenderStatsSnapshot other) {
        return new ChunkRenderStatsSnapshot(
            this.visgraphsResolved + other.visgraphsResolved,
            this.bfsVoxelsVisited + other.bfsVoxelsVisited,
            this.sortBatchesExecuted + other.sortBatchesExecuted,
            this.quadsSorted + other.quadsSorted
        );
    }
}
