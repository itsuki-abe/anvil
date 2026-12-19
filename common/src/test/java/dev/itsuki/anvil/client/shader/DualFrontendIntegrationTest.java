package dev.itsuki.anvil.client.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.client.shader.ir.CompiledShaderGraph;
import dev.itsuki.anvil.client.shader.ir.ExternalTextureDesc;
import dev.itsuki.anvil.client.shader.ir.PackFrontendKind;
import dev.itsuki.anvil.client.shader.ir.PostPassDesc;
import dev.itsuki.anvil.client.shader.ir.TargetDesc;
import dev.itsuki.anvil.client.shader.legacy.AnvilLegacyGraphAnalyzer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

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
}
