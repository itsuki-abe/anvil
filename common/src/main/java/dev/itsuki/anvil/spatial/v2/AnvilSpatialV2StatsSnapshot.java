package dev.itsuki.anvil.spatial.v2;

public record AnvilSpatialV2StatsSnapshot(
    long movementsEvaluated,
    long axisSweepsEvaluated,
    long shapesVisited,
    long boxesTested,
    long simdVectorsEvaluated,
    long activeSimdLevel
) {
    public static final AnvilSpatialV2StatsSnapshot ZERO = new AnvilSpatialV2StatsSnapshot(0L, 0L, 0L, 0L, 0L, 0L);

    public AnvilSpatialV2StatsSnapshot add(AnvilSpatialV2StatsSnapshot other) {
        return new AnvilSpatialV2StatsSnapshot(
            this.movementsEvaluated + other.movementsEvaluated,
            this.axisSweepsEvaluated + other.axisSweepsEvaluated,
            this.shapesVisited + other.shapesVisited,
            this.boxesTested + other.boxesTested,
            this.simdVectorsEvaluated + other.simdVectorsEvaluated,
            other.activeSimdLevel
        );
    }
}
