package dev.itsuki.anvil.client.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.ParsedPackOptions;
import dev.itsuki.anvil.client.shader.ir.CompiledShaderGraph;
import dev.itsuki.anvil.client.shader.ir.PackFrontendKind;
import dev.itsuki.anvil.client.shader.ir.PostPassDesc;
import dev.itsuki.anvil.client.shader.ir.ResolutionScale;
import dev.itsuki.anvil.client.shader.ir.ShaderOptionSchema;
import dev.itsuki.anvil.client.shader.ir.ShadowPassDesc;
import dev.itsuki.anvil.client.shader.ir.TextureFormatSpec;
import dev.itsuki.anvil.client.shader.nativepack.AnvilNativePackLoader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

final class AnvilNativeShaderIrTest {
    private static final long MAX_4K_TARGET_BYTES = 120L * 1024L * 1024L;

    @Test
    void builtinNative4kLoadsAndStaysUnder120MbAt4k() throws IOException {
        CompiledShaderGraph ultra = AnvilNativePackLoader.loadBuiltin("ULTRA_FPS_4K", Map.of());
        assertEquals(PackFrontendKind.NATIVE, ultra.frontendKind());
        assertEquals(AnvilNativePackLoader.BUILTIN_NATIVE_4K_ID, ultra.packId());
        assertEquals(3, ultra.targets().size());
        assertEquals(3, ultra.postPasses().size());
        assertNotNull(ultra.finalPass());
        assertNotNull(ultra.shadowPass());
        assertFalse(ultra.shadowPass().enabled());
        assertEquals(Set.of(0), ultra.slotsNeedingDoubleBuffer());

        long ultraVram = ultra.estimateTotalTargetVramBytes(3840, 2160);
        assertTrue(ultraVram > 0L && ultraVram < MAX_4K_TARGET_BYTES, "ULTRA_FPS_4K 4K VRAM too high: " + ultraVram);

        CompiledShaderGraph cinematic = AnvilNativePackLoader.loadBuiltin("CINEMATIC", Map.of());
        assertTrue(cinematic.shadowPass().enabled());
        long cineVram = cinematic.estimateTotalTargetVramBytes(3840, 2160);
        assertTrue(cineVram > ultraVram && cineVram < MAX_4K_TARGET_BYTES, "CINEMATIC 4K VRAM too high: " + cineVram);
    }

    @Test
    void rejectsMoreThanFourMrtOutputsAndInvalidFormat() {
        assertThrows(
            IllegalArgumentException.class,
            () -> new PostPassDesc(
                "too_many_mrt",
                "#version 450\nvoid main(){}",
                "#version 450\nvoid main(){}",
                "v.vsh",
                "f.fsh",
                new int[] { 0, 1, 2, 3, 4 },
                List.of(),
                false,
                true,
                ResolutionScale.full()
            )
        );

        assertThrows(IllegalArgumentException.class, () -> TextureFormatSpec.parseStrict("INVALID_FMT_999"));

        String badJson = """
            {
              "schemaVersion": 1,
              "displayName": "Bad Pack",
              "targets": [
                { "slot": 0, "name": "a", "format": "NO_SUCH_FORMAT", "scale": "FULL" }
              ],
              "passes": []
            }
            """;
        assertThrows(
            IllegalArgumentException.class,
            () -> AnvilNativePackLoader.parseAndCompile("bad", badJson, p -> "", null, Map.of())
        );

        String tooManyOutputsJson = """
            {
              "schemaVersion": 1,
              "displayName": "Bad MRT",
              "targets": [],
              "passes": [
                { "name": "p", "vertex": "a.vsh", "fragment": "a.fsh", "outputs": [0, 1, 2, 3, 4] }
              ]
            }
            """;
        assertThrows(
            IllegalArgumentException.class,
            () -> AnvilNativePackLoader.parseAndCompile(
                "bad_mrt",
                tooManyOutputsJson,
                p -> "#version 450\nvoid main(){}\n",
                null,
                Map.of()
            )
        );
    }

    @Test
    void injectsDefinesAfterVersionDirective() throws IOException {
        CompiledShaderGraph ultra = AnvilNativePackLoader.loadBuiltin("ULTRA_FPS_4K", Map.of());
        String sceneUltra = ultra.postPasses().get(0).fragmentSource();
        assertTrue(sceneUltra.startsWith("#version 450\n#define SHADOW_ENABLED 0\n"));
        assertTrue(sceneUltra.contains("#define TONEMAP_CURVE 1\n"));

        CompiledShaderGraph cinematic = AnvilNativePackLoader.loadBuiltin(
            "CINEMATIC",
            Map.of("BLOOM_STRENGTH", "0.75")
        );
        String finalCine = cinematic.finalPass().fragmentSource();
        assertTrue(finalCine.contains("#define SHADOW_ENABLED 1\n"));
        assertTrue(finalCine.contains("#define TONEMAP_CURVE 2\n"));
        assertTrue(finalCine.contains("#define BLOOM_STRENGTH 0.75\n"));
    }

    @Test
    void resolutionScaleClampsToAtLeastOnePixel() {
        assertEquals(1, ResolutionScale.half().resolveWidth(1));
        assertEquals(1, ResolutionScale.quarter().resolveHeight(1));
        assertEquals(1920, ResolutionScale.half().resolveWidth(3840));
        assertEquals(1080, ResolutionScale.half().resolveHeight(2160));
        assertEquals(960, ResolutionScale.quarter().resolveWidth(3840));
        assertEquals(540, ResolutionScale.quarter().resolveHeight(2160));
        assertEquals(480, ResolutionScale.eighth().resolveWidth(3840));
        assertEquals(270, ResolutionScale.eighth().resolveHeight(2160));
    }

    @Test
    void legacyOptionsConvertToCanonicalSchema() {
        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap(
            "legacy_test",
            Path.of("legacy_test"),
            Map.of(
                "shaders/shaders.properties",
                "profile.LOW=SHADOW_ENABLE=false\n".getBytes(StandardCharsets.UTF_8),
                "shaders/final.fsh",
                "#define SHADOW_ENABLE true\nvoid main() {}\n".getBytes(StandardCharsets.UTF_8)
            )
        );
        ParsedPackOptions parsed = AnvilShaderOptionParser.parse(source);
        ShaderOptionSchema schema = ShaderOptionSchema.fromLegacyOptions(parsed);
        assertNotNull(schema.find("SHADOW_ENABLE"));
        assertTrue(schema.presets().containsKey("LOW"));
        assertEquals(1.0f, schema.resolveFloatValues("", Map.of("SHADOW_ENABLE", "true")).get("SHADOW_ENABLE"));
        assertEquals(0.0f, schema.resolveFloatValues("LOW", Map.of()).get("SHADOW_ENABLE"));
    }

    @Test
    void allBuiltinNative4kStagesCompileStrictVulkan12Spirv() throws IOException {
        long compiler = Shaderc.shaderc_compiler_initialize();
        long options = Shaderc.shaderc_compile_options_initialize();
        assertTrue(compiler != 0L && options != 0L);
        try {
            Shaderc.shaderc_compile_options_set_target_env(
                options,
                Shaderc.shaderc_target_env_vulkan,
                Shaderc.shaderc_env_version_vulkan_1_2
            );
            Shaderc.shaderc_compile_options_set_auto_bind_uniforms(options, false);
            Shaderc.shaderc_compile_options_set_auto_map_locations(options, false);

            for (String preset : List.of("ULTRA_FPS_4K", "BALANCED", "CINEMATIC")) {
                CompiledShaderGraph graph = AnvilNativePackLoader.loadBuiltin(preset, Map.of());
                ShadowPassDesc shadow = graph.shadowPass();
                if (shadow != null && shadow.enabled()) {
                    compileStrict(compiler, options, shadow.vertexSource(), Shaderc.shaderc_vertex_shader, preset + ":shadow.vsh");
                    compileStrict(compiler, options, shadow.fragmentSource(), Shaderc.shaderc_fragment_shader, preset + ":shadow.fsh");
                }
                for (PostPassDesc pass : graph.postPasses()) {
                    compileStrict(compiler, options, pass.vertexSource(), Shaderc.shaderc_vertex_shader, preset + ":" + pass.name() + ".vsh");
                    compileStrict(compiler, options, pass.fragmentSource(), Shaderc.shaderc_fragment_shader, preset + ":" + pass.name() + ".fsh");
                }
                PostPassDesc fin = graph.finalPass();
                assertNotNull(fin);
                compileStrict(compiler, options, fin.vertexSource(), Shaderc.shaderc_vertex_shader, preset + ":final.vsh");
                compileStrict(compiler, options, fin.fragmentSource(), Shaderc.shaderc_fragment_shader, preset + ":final.fsh");
            }
        } finally {
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    private static void compileStrict(long compiler, long options, String source, int kind, String label) {
        ByteBuffer srcBuf = MemoryUtil.memUTF8(source, false);
        ByteBuffer nameBuf = MemoryUtil.memUTF8(label, true);
        ByteBuffer entryBuf = MemoryUtil.memUTF8("main", true);
        long res = Shaderc.shaderc_compile_into_spv(compiler, srcBuf, kind, nameBuf, entryBuf, options);
        try {
            int status = Shaderc.shaderc_result_get_compilation_status(res);
            assertEquals(
                Shaderc.shaderc_compilation_status_success,
                status,
                () -> label + " failed: " + Shaderc.shaderc_result_get_error_message(res)
            );
        } finally {
            Shaderc.shaderc_result_release(res);
            MemoryUtil.memFree(entryBuf);
            MemoryUtil.memFree(nameBuf);
            MemoryUtil.memFree(srcBuf);
        }
    }
}
