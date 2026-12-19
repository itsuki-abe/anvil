package dev.itsuki.anvil.client.shader;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.client.shader.ir.CompiledShaderGraph;
import dev.itsuki.anvil.client.shader.ir.ExternalTextureDesc;
import dev.itsuki.anvil.client.shader.ir.PackFrontendKind;
import dev.itsuki.anvil.client.shader.ir.PostPassDesc;
import dev.itsuki.anvil.client.shader.ir.TargetDesc;
import dev.itsuki.anvil.client.shader.ir.ResolutionScale;
import dev.itsuki.anvil.client.shader.ir.TextureFormatSpec;
import dev.itsuki.anvil.client.shader.legacy.AnvilLegacyGraphAnalyzer;
import dev.itsuki.anvil.client.shader.nativepack.AnvilNativePackLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DualFrontendIntegrationTest {
    @Test
    void lowerLegacyToGraphSplits6MrtAndPreservesHistoryAndNoise() {
        String compVsh = "#version 120\n"
            + "varying vec4 texcoord;\n"
            + "void main() { texcoord = gl_MultiTexCoord0; gl_Position = ftransform(); }\n";
        String compFsh = "#version 120\n"
            + "const bool colortex2Clear = false;\n"
            + "uniform sampler2D noisetex;\n"
            + "varying vec4 texcoord;\n"
            + "void main() {\n"
            + "    vec4 n = texture2D(noisetex, texcoord.st);\n"
            + "    gl_FragData[0] = n;\n"
            + "    gl_FragData[1] = n;\n"
            + "    gl_FragData[2] = n;\n"
            + "    gl_FragData[3] = n;\n"
            + "    gl_FragData[4] = n;\n"
            + "    gl_FragData[5] = n;\n"
            + "}\n"
            + "/* DRAWBUFFERS:012345 */\n";
        String finalVsh = "#version 120\n"
            + "varying vec4 texcoord;\n"
            + "void main() { texcoord = gl_MultiTexCoord0; gl_Position = ftransform(); }\n";
        String finalFsh = "#version 120\n"
            + "uniform sampler2D colortex0;\n"
            + "varying vec4 texcoord;\n"
            + "void main() { gl_FragColor = texture2D(colortex0, texcoord.st); }\n";

        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap(
            "synthetic-6mrt",
            null,
            Map.of(
                "shaders/composite.vsh", compVsh.getBytes(StandardCharsets.UTF_8),
                "shaders/composite.fsh", compFsh.getBytes(StandardCharsets.UTF_8),
                "shaders/final.vsh", finalVsh.getBytes(StandardCharsets.UTF_8),
                "shaders/final.fsh", finalFsh.getBytes(StandardCharsets.UTF_8)
            )
        );
        AnvilCompiledShaderpack compiled = AnvilShaderpackLoader.compileSourceV4WithApi(source, null, 0);
        CompiledShaderGraph graph = AnvilShaderPipelineController.lowerLegacyToGraph(source, compiled);

        assertEquals(PackFrontendKind.LEGACY_OPTIFINE, graph.frontendKind());
        TargetDesc color2 = graph.targets().get(2);
        assertFalse(color2.clearEachFrame());
        assertTrue(color2.persistentHistory());

        boolean hasNoise = graph.externalTextures().stream()
            .anyMatch(t -> "noisetex".equals(t.uniformName()) && t.kind() == ExternalTextureDesc.Kind.PROCEDURAL_NOISE_256);
        assertTrue(hasNoise);

        List<PostPassDesc> passes = graph.postPasses();
        assertTrue(passes.size() >= 2);
        for (PostPassDesc p : passes) {
            assertTrue(p.outputTargetSlots().length <= PostPassDesc.MAX_MRT_OUTPUTS);
        }
    }

    @Test
    void unsupportedComputePackProducesReadableReason() {
        String comp = "#version 430\nlayout(local_size_x = 8, local_size_y = 8) in;\nvoid main() {}\n";
        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap(
            "compute-pack",
            null,
            Map.of("shaders/composite.csh", comp.getBytes(StandardCharsets.UTF_8))
        );
        String reason = AnvilLegacyGraphAnalyzer.formatUnsupportedReason(source, null);
        assertNotNull(reason);
        assertFalse(reason.isBlank());
        assertTrue(reason.toLowerCase(java.util.Locale.ROOT).contains("compute"));
    }

    @Test
    void realShaderpacksLowerToValidLegacyIr() throws IOException {
        Path realDir = Path.of("/tmp/real-shaderpacks");
        Assumptions.assumeTrue(Files.isDirectory(realDir));
        String[] packs = {
            "BSL_v10.1.9.zip",
            "ComplementaryReimagined_r5.10.1.zip",
            "SEUS-Renewed-v1.0.1-dry.zip"
        };
        for (String name : packs) {
            Path zip = realDir.resolve(name);
            Assumptions.assumeTrue(Files.isRegularFile(zip));
            AnvilShaderpackSource source = AnvilShaderpackSource.load(zip);
            AnvilCompiledShaderpack compiled = AnvilShaderpackLoader.compileSourceV4WithApi(source, null, 0);
            CompiledShaderGraph graph = AnvilShaderPipelineController.lowerLegacyToGraph(source, compiled);
            assertEquals(PackFrontendKind.LEGACY_OPTIFINE, graph.frontendKind());
            for (PostPassDesc p : graph.postPasses()) {
                assertTrue(p.outputTargetSlots().length <= PostPassDesc.MAX_MRT_OUTPUTS);
            }
        }
    }

    @Test
    void builtinOptionConfigPathIsWindowsSafeAndRoundTripsOverrides(@TempDir Path tempDir) throws IOException {
        Path idPath = AnvilShaderOptionParser.optionConfigPath(tempDir, AnvilNativePackLoader.BUILTIN_NATIVE_4K_ID);
        Path displayPath = AnvilShaderOptionParser.optionConfigPath(tempDir, AnvilNativePackLoader.BUILTIN_NATIVE_4K_DISPLAY);
        assertEquals(tempDir.resolve("shaderpacks").resolve("anvil_native_4k.txt"), idPath);
        assertEquals(idPath, displayPath);
        assertFalse(idPath.getFileName().toString().contains(":"));

        Path customBad = AnvilShaderOptionParser.optionConfigPath(tempDir, "bad:pack<name>?*");
        String badName = customBad.getFileName().toString();
        assertTrue(badName.matches("[^<>:\"/\\\\|?*]+"));

        Files.createDirectories(idPath.getParent());
        Files.writeString(idPath, "SHADOW_ENABLED=1\nTONEMAP_CURVE=FILMIC\n", StandardCharsets.UTF_8);
        Map<String, String> overrides = AnvilShaderOptionParser.loadOverrides(idPath);
        CompiledShaderGraph graph = AnvilNativePackLoader.loadBuiltin(null, overrides);
        assertEquals("1", graph.resolvedStringOptions().get("SHADOW_ENABLED"));
        assertEquals("FILMIC", graph.resolvedStringOptions().get("TONEMAP_CURVE"));
        assertNotNull(graph.shadowPass());
        assertTrue(graph.shadowPass().enabled());
    }

    @Test
    void split6MrtDefersBankFlipUntilFinalSliceAndDoubleBuffersGroup() {
        String compVsh = "#version 120\n"
            + "varying vec4 texcoord;\n"
            + "void main() { texcoord = gl_MultiTexCoord0; gl_Position = ftransform(); }\n";
        String compFsh = "#version 120\n"
            + "uniform sampler2D colortex0;\n"
            + "varying vec4 texcoord;\n"
            + "void main() {\n"
            + "    vec4 c = texture2D(colortex0, texcoord.st);\n"
            + "    gl_FragData[0] = c;\n"
            + "    gl_FragData[1] = c;\n"
            + "    gl_FragData[2] = c;\n"
            + "    gl_FragData[3] = c;\n"
            + "    gl_FragData[4] = c;\n"
            + "    gl_FragData[5] = c;\n"
            + "}\n"
            + "/* DRAWBUFFERS:012345 */\n";
        String finalVsh = "#version 120\n"
            + "varying vec4 texcoord;\n"
            + "void main() { texcoord = gl_MultiTexCoord0; gl_Position = ftransform(); }\n";
        String finalFsh = "#version 120\n"
            + "uniform sampler2D colortex0;\n"
            + "varying vec4 texcoord;\n"
            + "void main() { gl_FragColor = texture2D(colortex0, texcoord.st); }\n";

        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap(
            "synthetic-6mrt-flip",
            null,
            Map.of(
                "shaders/composite.vsh", compVsh.getBytes(StandardCharsets.UTF_8),
                "shaders/composite.fsh", compFsh.getBytes(StandardCharsets.UTF_8),
                "shaders/final.vsh", finalVsh.getBytes(StandardCharsets.UTF_8),
                "shaders/final.fsh", finalFsh.getBytes(StandardCharsets.UTF_8)
            )
        );
        AnvilCompiledShaderpack compiled = AnvilShaderpackLoader.compileSourceV4WithApi(source, null, 0);
        CompiledShaderGraph graph = AnvilShaderPipelineController.lowerLegacyToGraph(source, compiled);
        List<PostPassDesc> passes = graph.postPasses();
        assertEquals(2, passes.size());
        assertTrue(passes.get(0).deferBankFlip());
        assertEquals(0, passes.get(0).flipSlotsAfterPass().length);
        assertFalse(passes.get(1).deferBankFlip());
        assertArrayEquals(new int[] { 0, 1, 2, 3, 4, 5 }, passes.get(1).flipSlotsAfterPass());

        PostPassDesc s0 = new PostPassDesc(
            "g_mrt0", "", "", "", "",
            new int[] { 0, 1, 2, 3 }, List.of(), false, true, ResolutionScale.full(), true, new int[0]
        );
        PostPassDesc s1 = new PostPassDesc(
            "g_mrt1", "", "", "", "",
            new int[] { 4, 5 }, List.of("colortex0"), false, true, ResolutionScale.full(), false, new int[] { 0, 1, 2, 3, 4, 5 }
        );
        CompiledShaderGraph crossSlice = new CompiledShaderGraph(
            "cross-slice",
            "Cross Slice",
            PackFrontendKind.LEGACY_OPTIFINE,
            List.of(new TargetDesc(0, "colortex0", TextureFormatSpec.RGBA8, ResolutionScale.full(), true, false, new float[] { 0f, 0f, 0f, 1f })),
            List.of(),
            null,
            List.of(s0, s1),
            null,
            null,
            Map.of(),
            Map.of()
        );
        assertTrue(crossSlice.slotsNeedingDoubleBuffer().contains(0));
    }
}
