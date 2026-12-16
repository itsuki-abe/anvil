package dev.itsuki.anvil.client.shader;

import dev.itsuki.anvil.client.chunkrender.AnvilChunkRenderBridge;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;

public final class AnvilTerrainShaderOptimizer {
    private static final String TERRAIN_SAMPLE_EXPR =
        "(UseRgss == 1 ? sampleRGSS(Sampler0, texCoord0, 1.0f / TextureSize) : sampleNearest(Sampler0, texCoord0, 1.0f / TextureSize))";
    private static final String FAST_TERRAIN_SAMPLE_EXPR = "texture(Sampler0, texCoord0)";

    private static final String TERRAIN_FOG_BLOCK =
        "    float environmentalBackgroundValue = smoothstep(ENVIRONMENTAL_BACKGROUND_BLEND_START, 1.0, environmentalValue);\n"
        + "\n"
        + "    float fogValue = max(environmentalValue, renderDistanceValue);\n"
        + "\n"
        + "    float backgroundFogValue = max(environmentalBackgroundValue, renderDistanceValue);\n"
        + "\n"
        + "    if (backgroundFogValue > 0.0 || chunkVisibility < 1.0) {\n"
        + "        #ifdef IMPROVED_FOG\n"
        + "        vec3 backgroundColor = sampleBackgroundColor(ivec2(gl_FragCoord.xy));\n"
        + "        vec3 targetColor = mix(FogColor.rgb, backgroundColor, backgroundFogValue);\n"
        + "        #else\n"
        + "        vec3 backgroundColor = FogColor.rgb;\n"
        + "        vec3 targetColor = backgroundColor;\n"
        + "        #endif\n"
        + "        vec3 foggedColor = mix(color.rgb, targetColor, fogValue);\n"
        + "        vec3 foggedFadedColor = mix(backgroundColor, foggedColor, chunkVisibility);\n"
        + "        color = vec4(foggedFadedColor, color.a);\n"
        + "    } else {\n"
        + "        color.rgb = mix(color.rgb, FogColor.rgb, fogValue);\n"
        + "    }";

    private static final String FAST_TERRAIN_FOG_BLOCK =
        "    float fogValue = max(environmentalValue, renderDistanceValue);\n"
        + "    if (fogValue > 0.0 || chunkVisibility < 1.0) {\n"
        + "        float environmentalBackgroundValue = smoothstep(ENVIRONMENTAL_BACKGROUND_BLEND_START, 1.0, environmentalValue);\n"
        + "        float backgroundFogValue = max(environmentalBackgroundValue, renderDistanceValue);\n"
        + "        if (backgroundFogValue > 0.0 || chunkVisibility < 1.0) {\n"
        + "            #ifdef IMPROVED_FOG\n"
        + "            vec3 backgroundColor = sampleBackgroundColor(ivec2(gl_FragCoord.xy));\n"
        + "            vec3 targetColor = mix(FogColor.rgb, backgroundColor, backgroundFogValue);\n"
        + "            #else\n"
        + "            vec3 backgroundColor = FogColor.rgb;\n"
        + "            vec3 targetColor = backgroundColor;\n"
        + "            #endif\n"
        + "            vec3 foggedColor = mix(color.rgb, targetColor, fogValue);\n"
        + "            vec3 foggedFadedColor = mix(backgroundColor, foggedColor, chunkVisibility);\n"
        + "            color = vec4(foggedFadedColor, color.a);\n"
        + "        } else {\n"
        + "            color.rgb = mix(color.rgb, FogColor.rgb, fogValue);\n"
        + "        }\n"
        + "    }";

    private static final String TERRAIN_VSH_MVP =
        "gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);";
    private static final String FAST_TERRAIN_VSH_MVP =
        "gl_Position = ProjMat * (ModelViewMat * vec4(pos, 1.0));";

    private static final String TERRAIN_VSH_VIS =
        "    float dist = length(pos);\n"
        + "    chunkVisibility = mix(1.0, ChunkVisibility, clamp((dist - chunkFullyVisibleRange) / chunkFullyVisibleRange, 0.0, 1.0));";
    private static final String FAST_TERRAIN_VSH_VIS =
        "    chunkVisibility = (ChunkVisibility >= 1.0) ? 1.0 : mix(1.0, ChunkVisibility, clamp((sphericalVertexDistance - chunkFullyVisibleRange) / chunkFullyVisibleRange, 0.0, 1.0));";

    private AnvilTerrainShaderOptimizer() {}

    public static String optimizeIfApplicable(String source) {
        if (source == null || source.isEmpty()) {
            return source;
        }
        if (AnvilChunkRenderBridge.isStrictParity()) {
            return source;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER)) {
            return source;
        }
        String out = source;
        if (out.contains(TERRAIN_SAMPLE_EXPR)) {
            out = out.replace(TERRAIN_SAMPLE_EXPR, FAST_TERRAIN_SAMPLE_EXPR);
            if (out.contains(TERRAIN_FOG_BLOCK)) {
                out = out.replace(TERRAIN_FOG_BLOCK, FAST_TERRAIN_FOG_BLOCK);
            }
        }
        if (out.contains(TERRAIN_VSH_MVP)) {
            out = out.replace(TERRAIN_VSH_MVP, FAST_TERRAIN_VSH_MVP);
        }
        int visIdx = out.indexOf(TERRAIN_VSH_VIS);
        if (visIdx >= 0
            && out.contains("sphericalVertexDistance = ")
            && !out.substring(visIdx + TERRAIN_VSH_VIS.length()).contains("dist")) {
            out = out.replace(TERRAIN_VSH_VIS, FAST_TERRAIN_VSH_VIS);
        }
        return out;
    }
}
