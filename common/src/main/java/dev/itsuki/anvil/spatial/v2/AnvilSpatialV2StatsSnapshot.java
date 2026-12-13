package dev.itsuki.anvil.spatial.v2;

public record AnvilSpatialV2StatsSnapshot(
    long movementsEvaluated,
    long axisSweepsEvaluated,
    long shapesVisited,
    long boxesTested,
    long simdVectorsEvaluated,
    long activeSimdLevel
) {
}
