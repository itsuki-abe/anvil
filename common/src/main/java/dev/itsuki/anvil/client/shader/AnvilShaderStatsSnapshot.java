package dev.itsuki.anvil.client.shader;

public record AnvilShaderStatsSnapshot(
    long shadersPreprocessed,
    long bytesScanned,
    long includesExpanded,
    long shadowCandidatesTested,
    long shadowCastersEmitted
) {}
