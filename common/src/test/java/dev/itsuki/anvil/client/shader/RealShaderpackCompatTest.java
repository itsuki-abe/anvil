package dev.itsuki.anvil.client.shader;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.PreprocessedStage;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

class RealShaderpackCompatTest {
    private static final Path DIR = Path.of("/tmp/real-shaderpacks");
    private static final List<String> PACKS = List.of(
        "SEUS-Renewed-v1.0.1-dry.zip",
        "BSL_v10.1.9.zip",
        "ComplementaryReimagined_r5.10.1.zip"
    );

    @Test
    void realPacksPreprocessResolveAndCompilePostPassesToSpv(@TempDir Path tempDir) throws Exception {
        Assumptions.assumeTrue(Files.isDirectory(DIR), "real shaderpacks dir not present");
        NativeLoadResult loaded = NativeLoader.load(tempDir, RealShaderpackCompatTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        ShaderNative nativeApi = ShaderNative.bind(loaded.lookup());

        long compiler = Shaderc.shaderc_compiler_initialize();
        long options = Shaderc.shaderc_compile_options_initialize();
        try {
            Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan, Shaderc.shaderc_env_version_vulkan_1_2);
            Shaderc.shaderc_compile_options_set_auto_bind_uniforms(options, true);
            Shaderc.shaderc_compile_options_set_auto_map_locations(options, false);
            Shaderc.shaderc_compile_options_set_optimization_level(options, Shaderc.shaderc_optimization_level_zero);

            int totalFailures = 0;
            for (String packName : PACKS) {
                Path zip = DIR.resolve(packName);
                Assumptions.assumeTrue(Files.isRegularFile(zip), packName + " missing");
                AnvilShaderpackSource source = AnvilShaderpackSource.load(zip);
                AnvilCompiledShaderpack compiled = AnvilShaderpackLoader.compileSourceV4WithApi(
                    source,
                    nativeApi,
                    ShaderLayouts.ANVIL_SHADER_FAULT_NONE
                );
                List<String> stems = AnvilShaderPipelineRenderer.discoverPassStems(compiled);
                String finalStem = AnvilShaderPipelineController.resolveStageStem(compiled, "final");
                System.out.println("=== PACK: " + packName + " | stems=" + stems.size() + " | final=" + finalStem + " ===");
                assertTrue(!stems.isEmpty() || finalStem != null, packName + " has no executable post pass");

                int packOk = 0;
                int packFail = 0;
                for (String stem : stems) {
                    int[] r = checkPair(compiler, options, compiled, stem);
                    packOk += r[0];
                    packFail += r[1];
                }
                if (finalStem != null) {
                    int[] r = checkPair(compiler, options, compiled, finalStem);
                    packOk += r[0];
                    packFail += r[1];
                }
                System.out.println("  SUMMARY " + packName + ": ok=" + packOk + " fail=" + packFail);
                totalFailures += packFail;
            }
            System.out.println("TOTAL_REAL_PACK_SPV_FAILURES=" + totalFailures);
        } finally {
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    private static int[] checkPair(long compiler, long options, AnvilCompiledShaderpack compiled, String stem) {
        int ok = 0;
        int fail = 0;
        for (String ext : new String[] { ".vsh", ".fsh" }) {
            PreprocessedStage stage = compiled.stages().get(stem + ext);
            if (stage == null) {
                continue;
            }
            int kind = ext.equals(".vsh") ? Shaderc.shaderc_vertex_shader : Shaderc.shaderc_fragment_shader;
            int unsupported = stage.layoutV4() != null ? stage.layoutV4().unsupportedFeatureFlags() : 0;
            if (unsupported != 0) {
                System.out.println("  UNSUPPORTED " + stem + ext + " flags=0x" + Integer.toHexString(unsupported));
                fail++;
                continue;
            }
            ByteBuffer src = MemoryUtil.memUTF8(stage.glslSource(), false);
            ByteBuffer name = MemoryUtil.memUTF8(stem + ext, true);
            ByteBuffer entry = MemoryUtil.memUTF8("main", true);
            long res = Shaderc.shaderc_compile_into_spv(compiler, src, kind, name, entry, options);
            try {
                int status = Shaderc.shaderc_result_get_compilation_status(res);
                if (status == Shaderc.shaderc_compilation_status_success) {
                    ok++;
                } else {
                    String err = Shaderc.shaderc_result_get_error_message(res);
                    String first = err == null ? "null" : err.lines().findFirst().orElse("");
                    System.out.println("  FAIL " + stem + ext + " -> " + first);
                    fail++;
                }
            } finally {
                Shaderc.shaderc_result_release(res);
                MemoryUtil.memFree(entry);
                MemoryUtil.memFree(name);
                MemoryUtil.memFree(src);
            }
        }
        return new int[] { ok, fail };
    }
}
