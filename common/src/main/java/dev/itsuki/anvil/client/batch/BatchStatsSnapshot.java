package dev.itsuki.anvil.client.batch;

public record BatchStatsSnapshot(
    long quadsPacked,
    long verticesEmitted,
    long pixelsProcessed,
    long simdVectorsEvaluated
) {
    public BatchStatsSnapshot minus(BatchStatsSnapshot baseline) {
        return new BatchStatsSnapshot(
            this.quadsPacked - baseline.quadsPacked,
            this.verticesEmitted - baseline.verticesEmitted,
            this.pixelsProcessed - baseline.pixelsProcessed,
            this.simdVectorsEvaluated - baseline.simdVectorsEvaluated
        );
    }
}
