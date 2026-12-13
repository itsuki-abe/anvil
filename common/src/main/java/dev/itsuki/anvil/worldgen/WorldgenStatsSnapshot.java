package dev.itsuki.anvil.worldgen;

public record WorldgenStatsSnapshot(
    long volumesEvaluated,
    long columnsEvaluated,
    long simdLanesEvaluated,
    long cellsAccumulated
) {}
