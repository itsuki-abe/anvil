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
        AnvilShaderDirectivesSnapshot directives,
        AnvilShaderProgramLayoutV4Snapshot layoutV4
    ) {
        public PreprocessedStage(
            String path,
            int stageKind,
            String glslSource,
            AnvilShaderDirectivesSnapshot directives
        ) {
            this(path, stageKind, glslSource, directives, null);
        }
    }

    public record SpvStageArtifact(
        String path,
        int stageKind,
        int byteLength,
        int magicLittleEndian,
        AnvilShaderDirectivesSnapshot directives
    ) {}

    public int combinedUnsupportedFeatureFlags() {
        int mask = 0;
        for (PreprocessedStage stage : stages.values()) {
            if (stage.layoutV4() != null) {
                mask |= stage.layoutV4().unsupportedFeatureFlags();
            }
        }
        return mask;
    }
}
