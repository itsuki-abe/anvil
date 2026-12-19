package dev.itsuki.anvil.client.shader.legacy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.PreprocessedStage;
import dev.itsuki.anvil.client.shader.AnvilShaderDirectivesSnapshot;
import dev.itsuki.anvil.client.shader.AnvilShaderProgramLayoutV4Snapshot;
import dev.itsuki.anvil.client.shader.AnvilShaderpackSource;
import dev.itsuki.anvil.client.shader.ShaderLayouts;
import dev.itsuki.anvil.client.shader.legacy.AnvilCustomTextureLoader.CustomTextureBinding;
import dev.itsuki.anvil.client.shader.legacy.AnvilCustomTextureLoader.RgbaTextureData;
import dev.itsuki.anvil.client.shader.legacy.AnvilLegacyGraphAnalyzer.ColorFormat;
import dev.itsuki.anvil.client.shader.legacy.AnvilLegacyGraphAnalyzer.GraphAnalysis;
import dev.itsuki.anvil.client.shader.legacy.AnvilLegacyGraphAnalyzer.ResolutionScale;
import dev.itsuki.anvil.client.shader.legacy.AnvilMrtSplitter.MrtSlice;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.util.shaderc.Shaderc;

class LegacyFrontendIrTest {
    private static final String DUMMY_VERT = """
        #version 450
        void main() {
            gl_Position = vec4(0.0, 0.0, 0.0, 1.0);
        }
        """;

    private static String buildMrtFrag(int count) {
        StringBuilder sb = new StringBuilder();
        sb.append("#version 450\n");
        for (int i = 0; i < count; i++) {
            sb.append("layout(location = ").append(i).append(") out vec4 anvil_fragData").append(i).append(";\n");
        }
        sb.append("void main() {\n");
        for (int i = 0; i < count; i++) {
            sb.append("    anvil_fragData").append(i).append(" = vec4(")
                .append(i).append(".0 * 0.1, 0.2, 0.3, 1.0);\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static void compileFragmentWithShaderc(String glsl) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        long options = Shaderc.shaderc_compile_options_initialize();
        try {
            Shaderc.shaderc_compile_options_set_auto_map_locations(options, false);
            long result = Shaderc.shaderc_compile_into_spv(
                compiler,
                glsl,
                Shaderc.shaderc_glsl_fragment_shader,
                "mrt_slice.frag",
                "main",
                options
            );
            try {
                int status = Shaderc.shaderc_result_get_compilation_status(result);
                String err = Shaderc.shaderc_result_get_error_message(result);
                assertEquals(Shaderc.shaderc_compilation_status_success, status, "Shaderc failed: " + err);
                ByteBuffer bytes = Shaderc.shaderc_result_get_bytes(result);
                assertNotNull(bytes);
                assertTrue(bytes.remaining() >= 20);
                int magic = bytes.order(ByteOrder.LITTLE_ENDIAN).getInt(bytes.position());
                assertEquals(0x07230203, magic);
            } finally {
                Shaderc.shaderc_result_release(result);
            }
        } finally {
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    @Test
    void mrtSplitterLeavesFourOrFewerTargetsUnchanged() {
        String frag = buildMrtFrag(4);
        int[] slots = {0, 1, 2, 3};
        List<MrtSlice> slices = AnvilMrtSplitter.split(DUMMY_VERT, frag, slots);
        assertEquals(1, slices.size());
        assertArrayEquals(slots, slices.get(0).targetSlots());
        assertEquals(frag, slices.get(0).fragmentGlsl());
    }

    @Test
    void mrtSplitterSplitsSixAndEightTargetsIntoValidSpirvSlices() {
        int[] sixSlots = {0, 1, 2, 3, 4, 5};
        List<MrtSlice> sixSlices = AnvilMrtSplitter.split(DUMMY_VERT, buildMrtFrag(6), sixSlots);
        assertEquals(2, sixSlices.size());
        assertArrayEquals(new int[]{0, 1, 2, 3}, sixSlices.get(0).targetSlots());
        assertArrayEquals(new int[]{4, 5}, sixSlices.get(1).targetSlots());
        for (MrtSlice slice : sixSlices) {
            compileFragmentWithShaderc(slice.fragmentGlsl());
        }

        int[] eightSlots = {0, 1, 2, 3, 4, 5, 6, 7};
        List<MrtSlice> eightSlices = AnvilMrtSplitter.split(DUMMY_VERT, buildMrtFrag(8), eightSlots);
        assertEquals(2, eightSlices.size());
        assertArrayEquals(new int[]{0, 1, 2, 3}, eightSlices.get(0).targetSlots());
        assertArrayEquals(new int[]{4, 5, 6, 7}, eightSlices.get(1).targetSlots());
        assertTrue(eightSlices.get(0).fragmentGlsl().contains("layout(location = 3) out vec4 anvil_fragData3;"));
        assertTrue(eightSlices.get(0).fragmentGlsl().contains("\nvec4 anvil_fragData4;"));
        assertTrue(eightSlices.get(1).fragmentGlsl().contains("layout(location = 0) out vec4 anvil_fragData4;"));
        assertTrue(eightSlices.get(1).fragmentGlsl().contains("layout(location = 3) out vec4 anvil_fragData7;"));
        for (MrtSlice slice : eightSlices) {
            compileFragmentWithShaderc(slice.fragmentGlsl());
        }
    }

    @Test
    void customTextureLoaderGeneratesDeterministicNoiseAndClampsResolution() {
        assertEquals(256, AnvilCustomTextureLoader.resolveNoiseResolution(Map.of()));
        assertEquals(16, AnvilCustomTextureLoader.resolveNoiseResolution(Map.of("noiseTextureResolution", "4")));
        assertEquals(1024, AnvilCustomTextureLoader.resolveNoiseResolution(Map.of("noiseTextureResolution", "4096")));
        assertEquals(512, AnvilCustomTextureLoader.resolveNoiseResolution(Map.of("noiseTextureResolution", "512")));

        RgbaTextureData a = AnvilCustomTextureLoader.generateNoiseTexture(256);
        RgbaTextureData b = AnvilCustomTextureLoader.generateNoiseTexture(256);
        assertEquals(256, a.width());
        assertEquals(256, a.height());
        assertEquals(256 * 256 * 4, a.rgbaBytes().length);
        assertArrayEquals(a.rgbaBytes(), b.rgbaBytes());
        assertTrue(a.blur());
        assertFalse(a.clamp());

        int rMatchesG = 0;
        byte[] bytes = a.rgbaBytes();
        for (int i = 0; i < 256 * 256; i++) {
            if (bytes[i * 4] == bytes[i * 4 + 1]) {
                rMatchesG++;
            }
        }
        assertTrue(rMatchesG < 2000, "R and G channels must be uncorrelated, matches=" + rMatchesG);
    }

    @Test
    void customTextureLoaderDecodesPngAndMcmetaFromZip(@TempDir Path tempDir) throws IOException {
        BufferedImage img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 0xFFFF0000);
        img.setRGB(1, 0, 0xFF00FF00);
        img.setRGB(0, 1, 0xFF0000FF);
        img.setRGB(1, 1, 0x80FFFFFF);
        ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "png", pngOut));

        Path zipPath = tempDir.resolve("custom_pack.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
            zos.putNextEntry(new ZipEntry("shaders/tex/lut.png"));
            zos.write(pngOut.toByteArray());
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("shaders/tex/lut.png.mcmeta"));
            zos.write("{\"texture\":{\"blur\":true,\"clamp\":true}}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        Map<String, String> props = Map.of(
            "texture.composite.colortex7", "tex/lut.png",
            "customTexture.myNoise", "tex/lut.png"
        );
        List<CustomTextureBinding> bindings = AnvilCustomTextureLoader.parseTextureBindings(props);
        assertEquals(2, bindings.size());

        Map<String, RgbaTextureData> loaded = AnvilCustomTextureLoader.loadFromZipOrDir(zipPath, props);
        assertTrue(loaded.containsKey("colortex7"));
        assertTrue(loaded.containsKey("myNoise"));
        RgbaTextureData tex = loaded.get("colortex7");
        assertEquals(2, tex.width());
        assertEquals(2, tex.height());
        assertTrue(tex.blur());
        assertTrue(tex.clamp());
        assertEquals((byte) 0xFF, tex.rgbaBytes()[0]);
        assertEquals((byte) 0x00, tex.rgbaBytes()[1]);
        assertEquals((byte) 0x00, tex.rgbaBytes()[2]);
        assertEquals((byte) 0xFF, tex.rgbaBytes()[3]);
    }

    @Test
    void legacyGraphAnalyzerExtractsFormatsHistoryScalesAndDiagnostics() {
        AnvilShaderDirectivesSnapshot gbufDir = new AnvilShaderDirectivesSnapshot(
            2, List.of(0, 1), 0b0011, 2048,
            Float.floatToRawIntBits(128.0F), 0, 0, 120, 0, 0
        );
        AnvilShaderProgramLayoutV4Snapshot gbufLayout = new AnvilShaderProgramLayoutV4Snapshot(
            0, 0, 0b0100, 0, 0, 0, List.of()
        );
        PreprocessedStage gbuf = new PreprocessedStage(
            "shaders/gbuffers_terrain.fsh",
            ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
            "const int colortex0Format = RGBA16F;\nconst bool colortex3Clear = false;\n",
            gbufDir,
            gbufLayout
        );

        AnvilShaderDirectivesSnapshot compDir = new AnvilShaderDirectivesSnapshot(
            1, List.of(0), 0b0001, 2048,
            Float.floatToRawIntBits(128.0F), 0, 0, 120, 0, 0
        );
        AnvilShaderProgramLayoutV4Snapshot compLayout = new AnvilShaderProgramLayoutV4Snapshot(
            0, 0, 0b0011, 0, 0, ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_COMPUTE, List.of()
        );
        PreprocessedStage comp = new PreprocessedStage(
            "shaders/composite.fsh",
            ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
            "void main() {}",
            compDir,
            compLayout
        );

        Map<String, PreprocessedStage> stages = new LinkedHashMap<>();
        stages.put(gbuf.path(), gbuf);
        stages.put(comp.path(), comp);

        Map<String, String> props = Map.of(
            "colortex1Format", "R11F_G11F_B10F",
            "scale.deferred", "0.5",
            "scale.composite2", "0.25"
        );
        AnvilCompiledShaderpack compiled = new AnvilCompiledShaderpack("test", null, props, stages, false);

        GraphAnalysis analysis = AnvilLegacyGraphAnalyzer.analyze(compiled, props);
        assertEquals(ColorFormat.RGBA16F, analysis.colorTargets()[0].format());
        assertEquals(ColorFormat.RG11B10F, analysis.colorTargets()[1].format());
        assertFalse(analysis.colorTargets()[3].clearEachFrame());
        assertTrue(analysis.colorTargets()[0].persistentHistory());
        assertFalse(analysis.colorTargets()[1].persistentHistory());
        assertTrue(analysis.colorTargets()[2].persistentHistory());
        assertTrue(analysis.colorTargets()[3].persistentHistory());
        assertEquals(ResolutionScale.HALF, analysis.passScales().get("deferred"));
        assertEquals(ResolutionScale.QUARTER, analysis.passScales().get("composite2"));

        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap(
            "compute_pack.zip",
            null,
            Map.of("shaders/deferred.csh", "#version 430\nvoid main() {}".getBytes(StandardCharsets.UTF_8))
        );
        String msg = AnvilLegacyGraphAnalyzer.formatUnsupportedReason(source, compiled);
        assertTrue(msg.contains("shaders/deferred.csh"), "Expected offending file in: " + msg);
        assertTrue(msg.contains("RenderPearl"), "Expected RenderPearl explanation in: " + msg);
    }

    @Test
    void inspectsRealShaderpackCorpusIfPresent() throws IOException {
        Path corpus = Path.of("/tmp/real-shaderpacks");
        assumeTrue(Files.isDirectory(corpus), "Real shaderpack corpus not present");
        String[] packs = {
            "BSL_v10.1.9.zip",
            "ComplementaryReimagined_r5.10.1.zip",
            "SEUS-Renewed-v1.0.1-dry.zip"
        };
        int loadedCount = 0;
        for (String packName : packs) {
            Path p = corpus.resolve(packName);
            if (!Files.isRegularFile(p)) {
                continue;
            }
            AnvilShaderpackSource source = AnvilShaderpackSource.load(p);
            assertNotNull(source);
            assertFalse(source.files().isEmpty(), packName + " had no shader files");
            loadedCount++;
        }
        assertTrue(loadedCount >= 1, "Expected at least one real shaderpack in /tmp/real-shaderpacks");
    }
}
