package dev.itsuki.anvil.client.chunkrender;

public record TerrainMesherStatsSnapshot(
    long sectionsCompiled,
    long quadsInput,
    long quadsCulled,
    long quadsEmitted,
    long aoQuadsLit,
    long simdBatchesEvaluated
) {}
