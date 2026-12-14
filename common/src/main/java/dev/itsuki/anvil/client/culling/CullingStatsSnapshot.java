package dev.itsuki.anvil.client.culling;

public record CullingStatsSnapshot(
    long batchesExecuted,
    long candidatesTested,
    long frustumPassed,
    long occlusionCulled,
    long ddaRaysCast,
    long simdVectorsEvaluated
) {
    public static final CullingStatsSnapshot ZERO = new CullingStatsSnapshot(0L, 0L, 0L, 0L, 0L, 0L);

    public CullingStatsSnapshot plus(CullingStatsSnapshot other) {
        return new CullingStatsSnapshot(
            this.batchesExecuted + other.batchesExecuted,
            this.candidatesTested + other.candidatesTested,
            this.frustumPassed + other.frustumPassed,
            this.occlusionCulled + other.occlusionCulled,
            this.ddaRaysCast + other.ddaRaysCast,
            this.simdVectorsEvaluated + other.simdVectorsEvaluated
        );
    }

    public CullingStatsSnapshot minus(CullingStatsSnapshot baseline) {
        return new CullingStatsSnapshot(
            this.batchesExecuted - baseline.batchesExecuted,
            this.candidatesTested - baseline.candidatesTested,
            this.frustumPassed - baseline.frustumPassed,
            this.occlusionCulled - baseline.occlusionCulled,
            this.ddaRaysCast - baseline.ddaRaysCast,
            this.simdVectorsEvaluated - baseline.simdVectorsEvaluated
        );
    }
}
