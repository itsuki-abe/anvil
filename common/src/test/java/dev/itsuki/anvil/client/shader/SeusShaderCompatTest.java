package dev.itsuki.anvil.client.shader;

import com.mojang.blaze3d.pipeline.GlslCompiler;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.DeviceLimits;
import com.mojang.renderpearl.api.device.DeviceType;
import com.mojang.renderpearl.api.device.HintsAndWorkarounds;
import java.util.Set;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.PreprocessedStage;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.SpvStageArtifact;
import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.ParsedPackOptions;
import dev.itsuki.anvil.client.shader.AnvilShaderPipelineController.PipelineStatus;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeusShaderCompatTest {
    private static final String BLOCK_OPEN = Character.toString((char) 47) + Character.toString((char) 42);
    private static final String BLOCK_CLOSE = Character.toString((char) 42) + Character.toString((char) 47);

    @AfterEach
    void cleanup() {
        AnvilShaderPipelineController.deactivatePack();
    }

    @Test
    void seusRenewedPreprocessesAndCompilesToSpirvViaShaderc(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, SeusShaderCompatTest.class.getClassLoader());
        ShaderNative api = ShaderNative.bind(loaded.lookup());
        assertNotNull(api, "Expected native libanvil to be loaded");

        StringBuilder bigInc = new StringBuilder(220 * 1024);
        for (int i = 0; i < 160; i++) {
            bigInc.append("uniform float u_seus_").append(i).append(";\r\n");
        }
        int padIdx = 0;
        while (bigInc.length() < 205 * 1024) {
            bigInc.append("float seus_helper_").append(padIdx++).append("(float v) { return v * 1.0001 + 0.0002; }\r\n");
        }

        String cfg = "#define ENABLE_CLOUDS 1\r\n"
            + "#define QUALITY 3\r\n"
            + "#define OLD_FLAG 1\r\n"
            + "#undef OLD_FLAG\r\n";

        String compositeVsh = "#version 120\r\n"
            + "#include \"/lib/cfg.glsl\"\r\n"
            + "attribute vec4 mc_Entity, at_tangent;\r\n"
            + "varying vec4 texcoord, lmcoord;\r\n"
            + "void main() {\r\n"
            + "    texcoord = gl_TextureMatrix[0] * gl_MultiTexCoord0 + mc_Entity * 0.0 + at_tangent * 0.0;\r\n"
            + "    lmcoord = gl_MultiTexCoord1 + gl_MultiTexCoord2 * 0.0 + gl_MultiTexCoord3 * 0.0;\r\n"
            + "    gl_TexCoord[0] = texcoord;\r\n"
            + "    gl_Position = gl_ProjectionMatrixInverse * gl_ModelViewMatrixInverse * ftransform();\r\n"
            + "}\r\n";

        String compositeFsh = "#version 120\r\n"
            + "#include \"/lib/cfg.glsl\"\r\n"
            + "#include \"/lib/big.glsl\"\r\n"
            + "#if 0\r\n"
            + "#include \"/lib/missing_dead.glsl\"\r\n"
            + "void deadCompute() { imageStore(img0, ivec2(0), vec4(1.0)); }\r\n"
            + "#endif\r\n"
            + "#ifdef OLD_FLAG\r\n"
            + "void deadGeom() { EmitVertex(); }\r\n"
            + "#endif\r\n"
            + "#if defined(ENABLE_CLOUDS) && QUALITY >= 2\r\n"
            + "uniform sampler2DShadow shadowtex0;\r\n"
            + "#else\r\n"
            + "#include \"/lib/also_missing.glsl\"\r\n"
            + "#endif\r\n"
            + "varying vec4 texcoord, lmcoord;\r\n"
            + BLOCK_OPEN + " DRAWBUFFERS:035 " + BLOCK_CLOSE + "\r\n"
            + "void main() {\r\n"
            + "    float s = shadow2DProj(shadowtex0, vec4(gl_TexCoord[0].xy, 0.5, 1.0)).r;\r\n"
            + "    float sl = shadow2DProjLod(shadowtex0, vec4(texcoord.xy, 0.5, 1.0), 0.0).r;\r\n"
            + "    vec4 c = vec4(s + sl + seus_helper_0(u_seus_0 + u_seus_159), 0.0, 0.0, 1.0) + lmcoord * 0.0;\r\n"
            + "    gl_FragData[0] = c;\r\n"
            + "    gl_FragData[3] = c;\r\n"
            + "    gl_FragData[5] = c;\r\n"
            + "}\r\n";

        String finalVsh = "#version 120\r\n"
            + "varying vec2 texcoord;\r\n"
            + "void main() {\r\n"
            + "    texcoord = gl_MultiTexCoord0.xy;\r\n"
            + "    gl_Position = ftransform();\r\n"
            + "}\r\n";

        String finalFsh = "#version 120\r\n"
            + "uniform sampler2D colortex0;\r\n"
            + "varying vec2 texcoord;\r\n"
            + "void main() {\r\n"
            + "    gl_FragColor = texture2D(colortex0, texcoord);\r\n"
            + "}\r\n";

        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("shaders/lib/cfg.glsl", cfg.getBytes(StandardCharsets.UTF_8));
        files.put("shaders/lib/big.glsl", bigInc.toString().getBytes(StandardCharsets.UTF_8));
        files.put("shaders/composite.vsh", compositeVsh.getBytes(StandardCharsets.UTF_8));
        files.put("shaders/composite.fsh", compositeFsh.getBytes(StandardCharsets.UTF_8));
        files.put("shaders/final.vsh", finalVsh.getBytes(StandardCharsets.UTF_8));
        files.put("shaders/final.fsh", finalFsh.getBytes(StandardCharsets.UTF_8));

        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap("SEUS-Renewed-v1.0.1.zip", null, files);
        AnvilCompiledShaderpack compiled = AnvilShaderpackLoader.compileSourceV4WithApi(
            source,
            api,
            ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );

        assertTrue(compiled.nativePreprocessed());
        PreprocessedStage compFsh = compiled.stages().get("shaders/composite.fsh");
        assertNotNull(compFsh);
        assertEquals(160, compFsh.layoutV4().uniformVarCount());
        assertEquals(0, compFsh.layoutV4().unsupportedFeatureFlags());
        assertTrue(compFsh.glslSource().contains("layout(location = 0) out vec4 anvil_fragData0;"));
        assertTrue(compFsh.glslSource().contains("layout(location = 1) out vec4 anvil_fragData3;"));
        assertTrue(compFsh.glslSource().contains("layout(location = 2) out vec4 anvil_fragData5;"));
        assertFalse(compFsh.glslSource().contains("deadCompute"));
        assertFalse(compFsh.glslSource().contains("deadGeom"));

        DeviceInfo deviceInfo = createTestDeviceInfo();
        try (GlslCompiler compiler = new GlslCompiler()) {
            List<SpvStageArtifact> artifacts = AnvilShaderpackLoader.compilePackToSpv(compiled, compiler, deviceInfo);
            assertEquals(4, artifacts.size());
            for (SpvStageArtifact art : artifacts) {
                assertTrue(art.byteLength() > 20, "SPIR-V output too small for " + art.path());
            }
        }
    }

    @Test
    void seusPtgiUnusedComputeAndOtherDimensionFilesDoNotBlockActivation(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, SeusShaderCompatTest.class.getClassLoader());
        ShaderNative api = ShaderNative.bind(loaded.lookup());
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(
            "shaders/composite.vsh",
            "#version 120\nvarying vec2 texcoord;\nvoid main() { texcoord = gl_MultiTexCoord0.xy; gl_Position = ftransform(); }\n"
                .getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/composite.fsh",
            ("#version 120\n"
                + "#ifdef ENABLE_PTGI_COMPUTE\n"
                + "#include \"/lib/ptgi_missing.glsl\"\n"
                + "void ptgiMain() { imageStore(uImg, ivec2(0), vec4(1.0)); }\n"
                + "#endif\n"
                + "uniform sampler2D colortex0;\n"
                + "varying vec2 texcoord;\n"
                + "void main() { gl_FragColor = texture2D(colortex0, texcoord); }\n").getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/shadowcomp.csh",
            "#version 430\nlayout(local_size_x = 8) in;\nvoid main() {}\n".getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/world-1/composite.gsh",
            "#version 150\nvoid main() { EmitVertex(); EndPrimitive(); }\n".getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/final.vsh",
            "#version 120\nvarying vec2 texcoord;\nvoid main() { texcoord = gl_MultiTexCoord0.xy; gl_Position = ftransform(); }\n"
                .getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/final.fsh",
            "#version 120\nuniform sampler2D colortex0;\nvarying vec2 texcoord;\nvoid main() { gl_FragColor = texture2D(colortex0, texcoord); }\n"
                .getBytes(StandardCharsets.UTF_8)
        );

        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap("SEUS-PTGI-HRR.zip", null, files);
        AnvilCompiledShaderpack compiled = AnvilShaderpackLoader.compileSourceV4WithApi(source, api, ShaderLayouts.ANVIL_SHADER_FAULT_NONE);
        assertNotNull(compiled);
        assertEquals(4, compiled.stages().size());
        assertFalse(compiled.stages().containsKey("shaders/shadowcomp.csh"));
        assertFalse(compiled.stages().containsKey("shaders/world-1/composite.gsh"));
        assertEquals(0, compiled.combinedUnsupportedFeatureFlags());

        DeviceInfo deviceInfo = createTestDeviceInfo();
        try (GlslCompiler compiler = new GlslCompiler()) {
            List<SpvStageArtifact> artifacts = AnvilShaderpackLoader.compilePackToSpv(
                compiled,
                compiler,
                deviceInfo
            );
            assertEquals(4, artifacts.size());
        }
    }

    @Test
    void unzippedSingleWrapperDirectoryAndOptionParsingCacheWork(@TempDir Path tempDir) throws IOException {
        Path shadersDir = tempDir.resolve("SEUS-Renewed-v1.0.1").resolve("shaders");
        Files.createDirectories(shadersDir);
        Files.writeString(
            shadersDir.resolve("shaders.properties"),
            "screen = SHADOW_QUALITY\n"
        );
        Files.writeString(
            shadersDir.resolve("composite.vsh"),
            "#version 120\n#define SHADOW_QUALITY 2 [1 2 3]\nvoid main() { gl_Position = ftransform(); }\n"
        );
        Files.writeString(
            shadersDir.resolve("composite.fsh"),
            "#version 120\nvoid main() { gl_FragColor = vec4(1.0); }\n"
        );

        AnvilShaderpackSource source = AnvilShaderpackSource.load(tempDir);
        assertTrue(source.findFileIndex("shaders/composite.vsh") >= 0);
        assertTrue(source.findFileIndex("shaders/composite.fsh") >= 0);

        ParsedPackOptions first = AnvilShaderOptionParser.parse(source);
        ParsedPackOptions second = AnvilShaderOptionParser.parse(source);
        assertSame(first, second);
        assertTrue(first.options().containsKey("SHADOW_QUALITY"));
    }


    @Test
    void varyingOrderIndependenceAndCrossStageReconciliationCompileToSpirv(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, SeusShaderCompatTest.class.getClassLoader());
        ShaderNative api = ShaderNative.bind(loaded.lookup());
        String vsh = ""
            + "#version 120\n"
            + "varying vec4 texcoord;\n"
            + "varying vec2 lmCoord;\n"
            + "varying vec3 upVector;\n"
            + "varying vec3 extraUnused;\n"
            + "void main() {\n"
            + "    texcoord = gl_MultiTexCoord0;\n"
            + "    lmCoord = gl_MultiTexCoord1.xy;\n"
            + "    upVector = vec3(0.0, 1.0, 0.0);\n"
            + "    extraUnused = vec3(1.0);\n"
            + "    gl_Position = ftransform();\n"
            + "}\n";
        String fsh = ""
            + "#version 120\n"
            + "varying vec3 upVector;\n"
            + "varying vec2 lmCoord;\n"
            + "varying vec4 texcoord;\n"
            + "void main() {\n"
            + "    gl_FragColor = vec4(texcoord.xy + lmCoord, upVector.y, 1.0);\n"
            + "}\n";

        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("shaders/composite.vsh", vsh.getBytes(StandardCharsets.UTF_8));
        files.put("shaders/composite.fsh", fsh.getBytes(StandardCharsets.UTF_8));
        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap("varying-order-probe", null, files);
        int flags = ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL
            | ShaderLayouts.ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS
            | ShaderLayouts.ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER;

        AnvilShaderpackLoader.PreprocessOutcomeV4 vsNative = AnvilShaderpackLoader.preprocessGlslV4Native(
            api, source, source.findFileIndex("shaders/composite.vsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, 32, 450, flags, ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        AnvilShaderpackLoader.PreprocessOutcomeV4 vsJava = AnvilShaderpackLoader.preprocessGlslV4Java(
            source, source.findFileIndex("shaders/composite.vsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, 32, 450, flags, ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        AnvilShaderpackLoader.PreprocessOutcomeV4 fsNative = AnvilShaderpackLoader.preprocessGlslV4Native(
            api, source, source.findFileIndex("shaders/composite.fsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, 32, 450, flags, ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        AnvilShaderpackLoader.PreprocessOutcomeV4 fsJava = AnvilShaderpackLoader.preprocessGlslV4Java(
            source, source.findFileIndex("shaders/composite.fsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, 32, 450, flags, ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );

        assertEquals(vsJava.glslSource(), vsNative.glslSource());
        assertEquals(fsJava.glslSource(), fsNative.glslSource());

        int vsTex = findVaryingLocation(vsNative.glslSource(), "out", "texcoord");
        int fsTex = findVaryingLocation(fsNative.glslSource(), "in", "texcoord");
        int vsLm = findVaryingLocation(vsNative.glslSource(), "out", "lmCoord");
        int fsLm = findVaryingLocation(fsNative.glslSource(), "in", "lmCoord");
        int vsUp = findVaryingLocation(vsNative.glslSource(), "out", "upVector");
        int fsUp = findVaryingLocation(fsNative.glslSource(), "in", "upVector");

        assertEquals(0, vsTex);
        assertEquals(0, fsTex);
        assertTrue(vsLm >= 8 && vsLm < 24);
        assertTrue(vsUp >= 8 && vsUp < 24);
        assertTrue(fsLm >= 8 && fsLm < 24);
        assertTrue(fsUp >= 8 && fsUp < 24);
        assertTrue(vsLm != vsUp);
        assertTrue(fsLm != fsUp);

        Map<String, byte[]> symFiles = new LinkedHashMap<>();
        symFiles.put("shaders/composite.vsh", vsh.replace("varying vec3 extraUnused;\n", "").replace("    extraUnused = vec3(1.0);\n", "").getBytes(StandardCharsets.UTF_8));
        symFiles.put("shaders/composite.fsh", fsh.getBytes(StandardCharsets.UTF_8));
        AnvilShaderpackSource symSource = AnvilShaderpackSource.fromMap("varying-order-sym", null, symFiles);
        AnvilShaderpackLoader.PreprocessOutcomeV4 symVs = AnvilShaderpackLoader.preprocessGlslV4Native(
            api, symSource, symSource.findFileIndex("shaders/composite.vsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, 32, 450, flags, ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        AnvilShaderpackLoader.PreprocessOutcomeV4 symFs = AnvilShaderpackLoader.preprocessGlslV4Native(
            api, symSource, symSource.findFileIndex("shaders/composite.fsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, 32, 450, flags, ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        assertEquals(
            findVaryingLocation(symVs.glslSource(), "out", "lmCoord"),
            findVaryingLocation(symFs.glslSource(), "in", "lmCoord")
        );
        assertEquals(
            findVaryingLocation(symVs.glslSource(), "out", "upVector"),
            findVaryingLocation(symFs.glslSource(), "in", "upVector")
        );

        AnvilShaderpackLoader.LinkedStageGlsl linked = AnvilShaderpackLoader.reconcileLinkedStageInterfaces(
            vsNative.glslSource(),
            fsNative.glslSource()
        );
        assertEquals(findVaryingLocation(linked.vertexGlsl(), "out", "lmCoord"), findVaryingLocation(linked.fragmentGlsl(), "in", "lmCoord"));
        assertEquals(findVaryingLocation(linked.vertexGlsl(), "out", "upVector"), findVaryingLocation(linked.fragmentGlsl(), "in", "upVector"));

        DeviceInfo deviceInfo = createTestDeviceInfo();
        try (GlslCompiler compiler = new GlslCompiler()) {
            SpvStageArtifact vsSpv = AnvilShaderpackLoader.compileStageToSpv(
                compiler, deviceInfo, "shaders/composite.vsh",
                ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, linked.vertexGlsl(), vsNative.directives()
            );
            SpvStageArtifact fsSpv = AnvilShaderpackLoader.compileStageToSpv(
                compiler, deviceInfo, "shaders/composite.fsh",
                ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, linked.fragmentGlsl(), fsNative.directives()
            );
            assertTrue(vsSpv.byteLength() > 20);
            assertTrue(fsSpv.byteLength() > 20);
        }
    }

    @Test
    void glTexCoordMissingFromVertexIsInjectedAndCompilesToSpirv(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, SeusShaderCompatTest.class.getClassLoader());
        ShaderNative api = ShaderNative.bind(loaded.lookup());
        String vsh = ""
            + "#version 120\n"
            + "varying vec4 texcoord;\n"
            + "void main() {\n"
            + "    texcoord = gl_MultiTexCoord0;\n"
            + "    gl_Position = ftransform();\n"
            + "}\n";
        String fsh = ""
            + "#version 120\n"
            + "void main() {\n"
            + "    gl_FragColor = vec4(gl_TexCoord[0].st, 0.0, 1.0);\n"
            + "}\n";

        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("shaders/composite.vsh", vsh.getBytes(StandardCharsets.UTF_8));
        files.put("shaders/composite.fsh", fsh.getBytes(StandardCharsets.UTF_8));
        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap("texcoord-inject-probe", null, files);
        int flags = ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL
            | ShaderLayouts.ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS
            | ShaderLayouts.ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER;

        AnvilShaderpackLoader.PreprocessOutcomeV4 vs = AnvilShaderpackLoader.preprocessGlslV4Native(
            api, source, source.findFileIndex("shaders/composite.vsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, 32, 450, flags, ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        AnvilShaderpackLoader.PreprocessOutcomeV4 fs = AnvilShaderpackLoader.preprocessGlslV4Native(
            api, source, source.findFileIndex("shaders/composite.fsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, 32, 450, flags, ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );

        assertFalse(vs.glslSource().contains("anvil_TexCoord"));
        assertTrue(fs.glslSource().contains("anvil_TexCoord"));

        AnvilShaderpackLoader.LinkedStageGlsl linked = AnvilShaderpackLoader.reconcileLinkedStageInterfaces(
            vs.glslSource(),
            fs.glslSource()
        );
        int vsLoc = findVaryingLocation(linked.vertexGlsl(), "out", "anvil_TexCoord");
        int fsLoc = findVaryingLocation(linked.fragmentGlsl(), "in", "anvil_TexCoord");
        assertTrue(vsLoc >= 0);
        assertEquals(vsLoc, fsLoc);

        DeviceInfo deviceInfo = createTestDeviceInfo();
        try (GlslCompiler compiler = new GlslCompiler()) {
            SpvStageArtifact vsSpv = AnvilShaderpackLoader.compileStageToSpv(
                compiler, deviceInfo, "shaders/composite.vsh",
                ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, linked.vertexGlsl(), vs.directives()
            );
            SpvStageArtifact fsSpv = AnvilShaderpackLoader.compileStageToSpv(
                compiler, deviceInfo, "shaders/composite.fsh",
                ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, linked.fragmentGlsl(), fs.directives()
            );
            assertTrue(vsSpv.byteLength() > 20);
            assertTrue(fsSpv.byteLength() > 20);
        }
    }

    private static int findVaryingLocation(String glsl, String dir, String name) {
        Pattern p = Pattern.compile("layout\\(location\\s*=\\s*(\\d+)\\)\\s+" + Pattern.quote(dir) + "\\s+\\S+\\s+" + Pattern.quote(name) + "(?:\\[\\d+\\])?;");
        Matcher m = p.matcher(glsl);
        assertTrue(m.find(), "Missing " + dir + " varying " + name + " in:\n" + glsl);
        return Integer.parseInt(m.group(1));
    }

    private static DeviceInfo createTestDeviceInfo() {
        return new DeviceInfo(
            "AnvilSeusTestVulkan",
            "Anvil",
            "1.0",
            true,
            "Vulkan",
            1.0f,
            new DeviceLimits(16, 256, 16384, 1024L * 1024L * 1024L, 4096, 4096, 65536),
            new DeviceFeatures(false, true, true, false, false, true, true, true, true),
            Set.of(),
            new HintsAndWorkarounds(false, false, false, false),
            DeviceType.CPU
        );
    }
}
