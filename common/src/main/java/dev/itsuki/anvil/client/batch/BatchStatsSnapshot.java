package dev.itsuki.anvil.client.batch;

public record BatchStatsSnapshot(
    long quadsPacked,
    long verticesEmitted,
    long pixelsProcessed,
    long simdVectorsEvaluated
) {}
