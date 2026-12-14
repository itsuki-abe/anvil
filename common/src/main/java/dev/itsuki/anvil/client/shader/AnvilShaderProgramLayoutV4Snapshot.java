package dev.itsuki.anvil.client.shader;

import java.util.List;

public record AnvilShaderProgramLayoutV4Snapshot(
    int packUboTotalBytes,
    int uniformVarCount,
    int sampledColortexMask,
    int sampledDepthtexMask,
    int sampledShadowtexMask,
    int unsupportedFeatureFlags,
    List<ReflectedUniformVar> uniforms
) {
    public record ReflectedUniformVar(
        String name,
        int glslTypeId,
        int std140Offset,
        int std140Size,
        int arrayCount
    ) {}
}
