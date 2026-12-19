package dev.itsuki.anvil.client.shader;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.renderpearl.api.GpuFormat;
import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.OptionKind;
import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.ParsedPackOptions;
import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.ShaderOption;
import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShaderOptionAndPipelineTest {
    private static final String SLASH = String.valueOf((char) 47);
    private static final String LINE_PREFIX = SLASH + SLASH;

    @AfterEach
    void resetState() {
        System.clearProperty(AnvilShaderPipelineController.SHADERPACK_PROPERTY);
        AnvilConfigHolder.setCurrentForTest(AnvilConfig.defaults());
        AnvilShaderPipelineController.deactivatePack();
    }

    @Test
    void parsesScreensProfilesSlidersLangAndOverrides(@TempDir Path tempDir) throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(
            "shaders/shaders.properties",
            String.join(
                "\n",
                "screen = [LIGHTING] SHADOW_QUALITY BLOOM",
                "screen.LIGHTING = EXPOSURE",
                "sliders = EXPOSURE SHADOW_QUALITY",
                "profile.LOW = SHADOW_QUALITY=1 !BLOOM",
                "profile.HIGH = SHADOW_QUALITY=2 BLOOM EXPOSURE=1.2",
                "colortex0Format = RGBA16F",
                "colortex1Format = RGBA32F",
                "colortex2Format = RGB10_A2",
                "colortex3Format = R11F_G11F_B10F",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/lang/en_us.lang",
            String.join(
                "\n",
                "option.SHADOW_QUALITY=Shadow Quality",
                "option.SHADOW_QUALITY.comment=Controls shadow map quality",
                "option.BLOOM=Bloom",
                "screen.LIGHTING=Lighting",
                "profile.LOW=Low",
                "profile.HIGH=High",
                "value.SHADOW_QUALITY.2=High",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/lang/ja_jp.lang",
            String.join(
                "\n",
                "option.SHADOW_QUALITY=影の品質",
                "option.SHADOW_QUALITY.comment=シャドウマップの品質を設定します",
                "screen.LIGHTING=ライティング",
                "profile.HIGH=高",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/composite.fsh",
            String.join(
                "\n",
                "#version 120",
                "#define SHADOW_QUALITY 1 [0 1 2 3]",
                "#define BLOOM",
                LINE_PREFIX + " #define DOF",
                "const float EXPOSURE = 1.0;",
                "const int colortex4Format = RGBA16F;",
                "void main() { gl_FragColor = vec4(1.0); }",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );

        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap("test-options-pack.zip", null, files);
        ParsedPackOptions parsed = AnvilShaderOptionParser.parse(source);

        assertEquals(List.of("[LIGHTING]", "SHADOW_QUALITY", "BLOOM"), parsed.rootScreenEntries());
        assertEquals(List.of("EXPOSURE"), parsed.subScreens().get("LIGHTING"));
        assertTrue(parsed.sliders().contains("EXPOSURE"));
        assertTrue(parsed.sliders().contains("SHADOW_QUALITY"));

        ShaderOption sq = parsed.options().get("SHADOW_QUALITY");
        assertNotNull(sq);
        assertEquals(OptionKind.INT, sq.kind());
        assertEquals("1", sq.defaultValue());
        assertEquals(List.of("0", "1", "2", "3"), sq.allowedValues());
        assertTrue(sq.slider());

        ShaderOption bloom = parsed.options().get("BLOOM");
        assertNotNull(bloom);
        assertEquals(OptionKind.BOOLEAN, bloom.kind());
        assertEquals("true", bloom.defaultValue());

        ShaderOption dof = parsed.options().get("DOF");
        assertNotNull(dof);
        assertEquals(OptionKind.BOOLEAN, dof.kind());
        assertEquals("false", dof.defaultValue());

        ShaderOption exposure = parsed.options().get("EXPOSURE");
        assertNotNull(exposure);
        assertEquals(OptionKind.FLOAT, exposure.kind());
        assertEquals("1.0", exposure.defaultValue());
        assertFalse(exposure.defineOption());

        assertEquals("Shadow Quality", parsed.label("SHADOW_QUALITY", "en_us"));
        assertEquals("影の品質", parsed.label("SHADOW_QUALITY", "ja_jp"));
        assertEquals("シャドウマップの品質を設定します", parsed.comment("SHADOW_QUALITY", "ja_jp"));
        assertEquals("ライティング", parsed.screenLabel("LIGHTING", "ja_jp"));
        assertEquals("高", parsed.profileLabel("HIGH", "ja_jp"));
        assertEquals("High", parsed.valueLabel("SHADOW_QUALITY", "2", "en_us"));

        assertEquals("Custom", parsed.detectActiveProfile(Map.of()));
        Map<String, String> highMap = Map.of("SHADOW_QUALITY", "2", "BLOOM", "true", "EXPOSURE", "1.2");
        assertEquals("HIGH", parsed.detectActiveProfile(highMap));

        Path txtPath = AnvilShaderOptionParser.optionConfigPath(tempDir, "test-options-pack.zip");
        Map<String, String> saved = new LinkedHashMap<>();
        saved.put("SHADOW_QUALITY", "3");
        saved.put("BLOOM", "false");
        saved.put("DOF", "true");
        saved.put("EXPOSURE", "1.5");
        AnvilShaderOptionParser.saveOverrides(txtPath, saved);
        Map<String, String> reloaded = AnvilShaderOptionParser.loadOverrides(txtPath);
        assertEquals(saved, reloaded);

        AnvilShaderpackSource updated = AnvilShaderOptionParser.applyOverridesToSource(source, parsed, reloaded, true);
        int fshIdx = updated.findFileIndex("shaders/composite.fsh");
        String glsl = updated.readFileDataString(fshIdx);
        assertTrue(glsl.contains("#define SHADOW_QUALITY 3"));
        assertTrue(glsl.contains(LINE_PREFIX + " #define BLOOM"));
        assertTrue(glsl.contains("\n#define DOF\n"));
        assertTrue(glsl.contains("const float EXPOSURE = 1.5;"));
        assertTrue(glsl.contains("#define MC_TEXTURE_FORMAT_LAB_PBR 1"));
        assertTrue(glsl.contains("#define MC_TEXTURE_FORMAT_LAB_PBR_1_3 1"));

        Map<String, String> props = AnvilShaderpackLoader.parsePropertiesJava(source.propertiesUtf8());
        GpuFormat[] formats = AnvilShaderPipelineRenderer.resolveColortexFormats(source, props);
        assertEquals(16, formats.length);
        assertEquals(GpuFormat.RGBA16_FLOAT, formats[0]);
        assertEquals(GpuFormat.RGBA32_FLOAT, formats[1]);
        assertEquals(GpuFormat.RGB10A2_UNORM, formats[2]);
        assertEquals(GpuFormat.RG11B10_FLOAT, formats[3]);
        assertEquals(GpuFormat.RGBA16_FLOAT, formats[4]);
        assertEquals(GpuFormat.RGBA8_UNORM, formats[5]);
        assertEquals(GpuFormat.RGBA8_UNORM, formats[6]);
        assertEquals(GpuFormat.RGBA8_UNORM, formats[7]);
    }

    @Test
    void discoversExpandedPassStagesAndEightColorTargets() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        String vsh = "#version 120\nvoid main() { gl_Position = ftransform(); }\n";
        String fsh = "#version 120\nvoid main() { gl_FragColor = vec4(1.0); }\n";
        for (String stem : List.of("begin", "begin1", "prepare", "deferred", "deferred2", "composite", "composite1", "final")) {
            files.put("shaders/" + stem + ".vsh", vsh.getBytes(StandardCharsets.UTF_8));
            files.put("shaders/" + stem + ".fsh", fsh.getBytes(StandardCharsets.UTF_8));
        }
        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap("stages-pack.zip", null, files);
        AnvilCompiledShaderpack compiled = AnvilShaderpackLoader.compileSourceV4WithApi(source, null, ShaderLayouts.ANVIL_SHADER_FAULT_NONE);

        List<String> discovered = AnvilShaderPipelineRenderer.discoverPassStems(compiled);
        assertEquals(
            List.of(
                "shaders/begin",
                "shaders/begin1",
                "shaders/prepare",
                "shaders/deferred",
                "shaders/deferred2",
                "shaders/composite",
                "shaders/composite1"
            ),
            discovered
        );

        AnvilShaderDirectivesSnapshot eightTargets = new AnvilShaderDirectivesSnapshot(
            8,
            List.of(0, 1, 2, 3, 4, 5, 6, 7),
            0xFF,
            1024,
            0,
            0,
            0,
            120,
            ShaderLayouts.ANVIL_SHADER_FLAG_DIRECTIVE_RENDERTARGETS,
            0
        );
        assertArrayEquals(new int[] { 0, 1, 2, 3, 4, 5, 6, 7 }, AnvilShaderPipelineRenderer.resolveTargetSlots(eightTargets));
    }

    @Test
    void generatesDeterministicNoiseTexture256() {
        byte[] a = AnvilShaderPipelineRenderer.generateDeterministicNoiseRgba(AnvilShaderPipelineRenderer.NOISE_TEXTURE_SIZE);
        byte[] b = AnvilShaderPipelineRenderer.generateDeterministicNoiseRgba(AnvilShaderPipelineRenderer.NOISE_TEXTURE_SIZE);
        assertEquals(256 * 256 * 4, a.length);
        assertArrayEquals(a, b);
        boolean nonZero = false;
        for (byte v : a) {
            if (v != 0) {
                nonZero = true;
                break;
            }
        }
        assertTrue(nonZero);
    }

    @Test
    void honorsConfigAndPropertyOverrideForWorkDetection() {
        AnvilShaderPipelineController.deactivatePack();
        AnvilConfigHolder.setCurrentForTest(AnvilConfig.defaults().toBuilder().shadersEnabled(false).selectedShaderpack("demo.zip").build());
        assertFalse(AnvilShaderPipelineController.hasWorkForFrame());

        AnvilShaderPipelineController.deactivatePack();
        AnvilConfigHolder.setCurrentForTest(AnvilConfig.defaults().toBuilder().shadersEnabled(true).selectedShaderpack("demo.zip").build());
        assertTrue(AnvilShaderPipelineController.hasWorkForFrame());

        AnvilShaderPipelineController.deactivatePack();
        AnvilConfigHolder.setCurrentForTest(AnvilConfig.defaults().toBuilder().shadersEnabled(false).selectedShaderpack("").build());
        System.setProperty(AnvilShaderPipelineController.SHADERPACK_PROPERTY, "override.zip");
        assertTrue(AnvilShaderPipelineController.hasWorkForFrame());
    }
}
