package dev.itsuki.anvil.client.shader;

import java.util.List;

public record AnvilShaderDirectivesSnapshot(
    int drawbuffersCount,
    List<Integer> renderTargets,
    int rendertargetsMask,
    int shadowMapResolution,
    int shadowDistanceF32Bits,
    int sunPathRotationF32Bits,
    int ambientOcclusionLevelF32Bits,
    int detectedSourceVersion,
    int directiveFlags,
    int includesResolved
) {
    public float shadowDistance() {
        return Float.intBitsToFloat(shadowDistanceF32Bits);
    }

    public float sunPathRotation() {
        return Float.intBitsToFloat(sunPathRotationF32Bits);
    }

    public float ambientOcclusionLevel() {
        return Float.intBitsToFloat(ambientOcclusionLevelF32Bits);
    }

    public boolean hasRenderTargetsDirective() {
        return (directiveFlags & ShaderLayouts.ANVIL_SHADER_FLAG_DIRECTIVE_RENDERTARGETS) != 0;
    }

    public boolean hasDrawbuffersDirective() {
        return (directiveFlags & ShaderLayouts.ANVIL_SHADER_FLAG_DIRECTIVE_DRAWBUFFERS) != 0;
    }

    public boolean shadowHardwareFiltering() {
        return (directiveFlags & ShaderLayouts.ANVIL_SHADER_FLAG_SHADOW_HW_FILTERING) != 0;
    }

    public boolean legacyLowered() {
        return (directiveFlags & ShaderLayouts.ANVIL_SHADER_FLAG_LEGACY_LOWERED) != 0;
    }
}
