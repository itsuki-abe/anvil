package dev.itsuki.anvil.client.shader;

import java.nio.file.Path;
import java.util.Map;

public record AnvilCompiledShaderpack(
    String packName,
    Path sourcePath,
    Map<String, String> properties,
    Map<String, PreprocessedStage> stages,
    boolean nativePreprocessed
) {
    public record PreprocessedStage(
        String path,
        int stageKind,
        String glslSource,
        AnvilShaderDirectivesSnapshot directives
    ) {}

    public record SpvStageArtifact(
        String path,
        int stageKind,
        int byteLength,
        int magicLittleEndian,
        AnvilShaderDirectivesSnapshot directives
    ) {}
}
