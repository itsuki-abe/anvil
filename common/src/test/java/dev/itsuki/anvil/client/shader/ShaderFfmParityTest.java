package dev.itsuki.anvil.client.shader;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.pipeline.GlslCompiler;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.DeviceLimits;
import com.mojang.renderpearl.api.device.DeviceType;
import com.mojang.renderpearl.api.device.HintsAndWorkarounds;
import com.mojang.renderpearl.util.ShaderCompileException;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.PreprocessedStage;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.SpvStageArtifact;
import dev.itsuki.anvil.client.shader.AnvilShaderpackLoader.NativePreprocessAttempt;
import dev.itsuki.anvil.client.shader.AnvilShaderpackLoader.PreprocessOutcome;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.ModuleState;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShaderFfmParityTest {
    private static final String SLASH = String.valueOf((char) 47);
    private static final String STAR = String.valueOf((char) 42);
    private static final String BLOCK_OPEN = SLASH + STAR;
    private static final String BLOCK_CLOSE = STAR + SLASH;
    private static final String LINE_COMMENT = SLASH + SLASH;

    @Test
    void propertiesParserZeroDiffParityContinuationsCommentsAndCapacityErrors(@TempDir Path tempDir) {
        ShaderLayouts.verifyLayouts();
        NativeLoadResult loaded = NativeLoader.load(tempDir, ShaderFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        ShaderNative api = ShaderNative.bind(loaded.lookup());

        String propsText = String.join(
            "\r\n",
            "# OptiFine and Iris pack settings",
            "",
            "  shadowMapResolution = 2048  ",
            "shadowDistance=128.0",
            "sunPathRotation = -35.0",
            "ambientOcclusionLevel=0.8",
            "profile.HIGH=SHADOWS \\",
            "  BLOOM \\",
            "\tSSR",
            "   # indented comment",
            "screen.LIGHTING : [SHADOWS BLOOM]",
            ""
        );
        byte[] utf8 = propsText.getBytes(StandardCharsets.UTF_8);

        Map<String, String> expected = AnvilShaderpackLoader.parsePropertiesJava(utf8);
        Map<String, String> actual = AnvilShaderpackLoader.parsePropertiesNative(api, utf8);
        assertEquals(expected, actual);
        assertEquals("2048", actual.get("shadowMapResolution"));
        assertEquals("SHADOWS BLOOM SSR", actual.get("profile.HIGH"));
        assertEquals("[SHADOWS BLOOM]", actual.get("screen.LIGHTING"));

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment inSeg = arena.allocate(utf8.length);
            MemorySegment.copy(utf8, 0, inSeg, ValueLayout.JAVA_BYTE, 0L, utf8.length);
            MemorySegment tinyNorm = arena.allocate(8L);
            MemorySegment largeNorm = arena.allocate(512L);
            MemorySegment tinySpans = arena.allocate(ShaderLayouts.PROPERTY_SPAN_LAYOUT, 2L);
            MemorySegment largeSpans = arena.allocate(ShaderLayouts.PROPERTY_SPAN_LAYOUT, 16L);
            MemorySegment outNormLen = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment outSpansCount = arena.allocate(ValueLayout.JAVA_INT);

            int rcSmallNorm = api.parsePropertiesRaw(inSeg, utf8.length, tinyNorm, 8, outNormLen, largeSpans, 16, outSpansCount);
            assertEquals(AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL, rcSmallNorm);

            int rcSmallSpans = api.parsePropertiesRaw(inSeg, utf8.length, largeNorm, 512, outNormLen, tinySpans, 2, outSpansCount);
            assertEquals(AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL, rcSmallSpans);

            int rcNull = api.parsePropertiesRaw(MemorySegment.NULL, 4, largeNorm, 512, outNormLen, largeSpans, 16, outSpansCount);
            assertEquals(AnvilLayouts.ANVIL_ERR_INVALID_ARG, rcNull);
        }
    }

    @Test
    void glslPreprocessorZeroDiffLiveShadercSpvAndFaultControls(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, ShaderFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        ShaderNative api = ShaderNative.bind(loaded.lookup());

        Path zipPack = createRichZipPack(tempDir.resolve("rich-pack.zip"));
        Path dirPack = createDirectoryPack(tempDir.resolve("dir-pack"));

        AnvilShaderpackSource zipSource = AnvilShaderpackSource.load(zipPack);
        AnvilShaderpackSource dirSource = AnvilShaderpackSource.load(dirPack);

        AnvilCompiledShaderpack javaZip = AnvilShaderpackLoader.compileSourceWithApi(
            zipSource,
            null,
            ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        AnvilCompiledShaderpack nativeZip = AnvilShaderpackLoader.compileSourceWithApi(
            zipSource,
            api,
            ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        AnvilCompiledShaderpack nativeZipRepeat = AnvilShaderpackLoader.compileSourceWithApi(
            zipSource,
            api,
            ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        assertEquals(nativeZip.properties(), nativeZipRepeat.properties());
        assertEquals(nativeZip.stages(), nativeZipRepeat.stages());
        assertEquals(javaZip.properties(), nativeZip.properties());
        assertEquals(javaZip.stages().keySet(), nativeZip.stages().keySet());
        for (String stagePath : javaZip.stages().keySet()) {
            PreprocessedStage expStage = javaZip.stages().get(stagePath);
            PreprocessedStage actStage = nativeZip.stages().get(stagePath);
            assertEquals(expStage.directives(), actStage.directives(), stagePath);
            assertEquals(expStage.glslSource(), actStage.glslSource(), stagePath);
        }

        PreprocessedStage terrainFsh = nativeZip.stages().get("shaders/gbuffers_terrain.fsh");
        assertEquals(3, terrainFsh.directives().drawbuffersCount());
        assertEquals(List.of(0, 1, 3), terrainFsh.directives().renderTargets());
        assertEquals(0b1011, terrainFsh.directives().rendertargetsMask());
        assertEquals(2048, terrainFsh.directives().shadowMapResolution());
        assertEquals(128.0f, terrainFsh.directives().shadowDistance());
        assertEquals(-35.0f, terrainFsh.directives().sunPathRotation());
        assertEquals(0.8f, terrainFsh.directives().ambientOcclusionLevel());
        assertTrue(terrainFsh.directives().shadowHardwareFiltering());
        assertTrue(terrainFsh.directives().hasRenderTargetsDirective());
        assertTrue(terrainFsh.directives().legacyLowered());
        assertEquals(120, terrainFsh.directives().detectedSourceVersion());
        assertEquals(2, terrainFsh.directives().includesResolved());
        assertEquals(zipSource.sourcePath(), nativeZip.sourcePath());

        AnvilCompiledShaderpack javaDir = AnvilShaderpackLoader.compileSourceWithApi(
            dirSource,
            null,
            ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        AnvilCompiledShaderpack nativeDir = AnvilShaderpackLoader.compileSourceWithApi(
            dirSource,
            api,
            ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        assertEquals(javaDir.properties(), nativeDir.properties());
        for (String stagePath : javaDir.stages().keySet()) {
            assertEquals(
                javaDir.stages().get(stagePath).directives(),
                nativeDir.stages().get(stagePath).directives()
            );
            assertEquals(
                javaDir.stages().get(stagePath).glslSource(),
                nativeDir.stages().get(stagePath).glslSource()
            );
        }

        DeviceInfo deviceInfo = createTestDeviceInfo();
        try (GlslCompiler compiler = new GlslCompiler()) {
            List<SpvStageArtifact> zipSpv = AnvilShaderpackLoader.compilePackToSpv(nativeZip, compiler, deviceInfo);
            assertEquals(nativeZip.stages().size(), zipSpv.size());
            for (SpvStageArtifact art : zipSpv) {
                assertEquals(AnvilShaderpackLoader.SPIRV_MAGIC_LE, art.magicLittleEndian());
                assertTrue(art.byteLength() >= 64);
            }

            List<SpvStageArtifact> dirSpv = AnvilShaderpackLoader.compilePackToSpv(nativeDir, compiler, deviceInfo);
            assertEquals(nativeDir.stages().size(), dirSpv.size());
            for (SpvStageArtifact art : dirSpv) {
                assertEquals(AnvilShaderpackLoader.SPIRV_MAGIC_LE, art.magicLittleEndian());
            }

            int fshIdx = zipSource.findFileIndex("shaders/gbuffers_terrain.fsh");
            PreprocessOutcome faultSkipInc = AnvilShaderpackLoader.preprocessGlslNative(
                api,
                zipSource,
                fshIdx,
                ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
                32,
                450,
                ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL,
                ShaderLayouts.ANVIL_SHADER_FAULT_SKIP_INCLUDES
            );
            assertEquals(0, faultSkipInc.directives().includesResolved());
            assertThrows(
                ShaderCompileException.class,
                () -> AnvilShaderpackLoader.compileStageToSpv(
                    compiler,
                    deviceInfo,
                    "fault_skip_includes.fsh",
                    ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
                    faultSkipInc.glslSource(),
                    faultSkipInc.directives()
                )
            );

            PreprocessOutcome faultDropRt = AnvilShaderpackLoader.preprocessGlslNative(
                api,
                zipSource,
                fshIdx,
                ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
                32,
                450,
                ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL,
                ShaderLayouts.ANVIL_SHADER_FAULT_DROP_RENDERTARGETS
            );
            assertFalse(faultDropRt.directives().hasRenderTargetsDirective());
            assertEquals(0, faultDropRt.directives().drawbuffersCount());
            assertEquals(0, faultDropRt.directives().rendertargetsMask());
        }

        verifyIncludeCycleMissingIncludeAndBufferTooSmall(api);
    }

    @Test
    void shadowCascadeCullerZeroDiffAcross12PlanesRadialCutoffAndFaultControl(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, ShaderFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        ShaderNative api = ShaderNative.bind(loaded.lookup());

        double camX = 128.5;
        double camY = 66.0;
        double camZ = -256.25;
        double maxDistSq = 96.0 * 96.0;

        float[] planes12 = new float[] {
            1.0f, 0.0f, 0.0f, 64.0f,
            -1.0f, 0.0f, 0.0f, 64.0f,
            0.0f, 1.0f, 0.0f, 48.0f,
            0.0f, -1.0f, 0.0f, 80.0f,
            0.0f, 0.0f, 1.0f, 64.0f,
            0.0f, 0.0f, -1.0f, 64.0f,
            0.70710677f, 0.0f, 0.70710677f, 52.0f,
            -0.70710677f, 0.0f, 0.70710677f, 52.0f,
            0.0f, 0.70710677f, 0.70710677f, 56.0f,
            0.0f, -0.70710677f, 0.70710677f, 56.0f,
            0.57735026f, 0.57735026f, -0.57735026f, 70.0f,
            -0.57735026f, -0.57735026f, 0.57735026f, 70.0f
        };

        Random rng = new Random(0xA471_2640_5EAD_BEEFL);
        for (int count : new int[] { 0, 1, 3, 4, 7, 8, 15, 16, 31, 517 }) {
            double[] minX = new double[count];
            double[] minY = new double[count];
            double[] minZ = new double[count];
            double[] maxX = new double[count];
            double[] maxY = new double[count];
            double[] maxZ = new double[count];

            for (int i = 0; i < count; i++) {
                double cx = camX + (rng.nextDouble() * 220.0 - 110.0);
                double cy = camY + (rng.nextDouble() * 140.0 - 70.0);
                double cz = camZ + (rng.nextDouble() * 220.0 - 110.0);
                double hx = 0.25 + rng.nextDouble() * 4.0;
                double hy = 0.5 + rng.nextDouble() * 6.0;
                double hz = 0.25 + rng.nextDouble() * 4.0;
                minX[i] = cx - hx;
                minY[i] = cy - hy;
                minZ[i] = cz - hz;
                maxX[i] = cx + hx;
                maxY[i] = cy + hy;
                maxZ[i] = cz + hz;
                if (i == 5) {
                    minX[i] = Double.NaN;
                } else if (i == 9) {
                    minY[i] = maxY[i] + 1.0;
                }
            }

            for (int planeCount : new int[] { 1, 6, 9, 12 }) {
                byte[] expectedFlags = new byte[count];
                byte[] nativeFlags = new byte[count];
                Arrays.fill(nativeFlags, (byte) 7);

                int expEmitted = AnvilShadowCullBridge.cullShadowCascadeJava(
                    camX, camY, camZ, maxDistSq, planes12, planeCount,
                    ShaderLayouts.ANVIL_SHADER_FAULT_NONE,
                    minX, minY, minZ, maxX, maxY, maxZ, count, expectedFlags
                );
                int rc = AnvilShadowCullBridge.cullShadowCascadeNative(
                    api, camX, camY, camZ, maxDistSq, planes12, planeCount,
                    ShaderLayouts.ANVIL_SHADER_FAULT_NONE,
                    minX, minY, minZ, maxX, maxY, maxZ, count, nativeFlags
                );
                assertEquals(AnvilLayouts.ANVIL_OK, rc);
                assertArrayEquals(expectedFlags, nativeFlags, "count=" + count + " planes=" + planeCount);

                int natEmitted = 0;
                for (byte b : nativeFlags) {
                    if (b != 0) {
                        natEmitted++;
                    }
                }
                assertEquals(expEmitted, natEmitted);
            }

            if (count >= 31) {
                byte[] faultFlags = new byte[count];
                Arrays.fill(faultFlags, (byte) 1);
                int rcFault = AnvilShadowCullBridge.cullShadowCascadeNative(
                    api, camX, camY, camZ, maxDistSq, planes12, 12,
                    ShaderLayouts.ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS,
                    minX, minY, minZ, maxX, maxY, maxZ, count, faultFlags
                );
                assertEquals(AnvilLayouts.ANVIL_OK, rcFault);
                for (int i = 0; i < count; i++) {
                    assertEquals(0, faultFlags[i]);
                }
            }
        }
    }

    @Test
    void moduleRegistryYieldsToIrisOculusOptifineAndDiscoversClientShaderMixins() {
        for (String conflictMod : List.of("iris", "oculus", "optifine")) {
            ModuleRegistry reg = new ModuleRegistry();
            reg.evaluateEarly(conflictMod::equals, key -> null);
            reg.activateRuntime(true, "zig native active", true);
            assertEquals(ModuleState.YIELDED_CONFLICT, reg.state(AnvilModuleId.SHADER_PIPELINE));
            assertFalse(reg.shouldApplyMixin("dev.itsuki.anvil.mixin.client.shader.ShaderManagerMixin", true));
            assertFalse(reg.shouldApplyMixin("dev.itsuki.anvil.mixin.client.shader.GlslCompilerMixin", true));
        }

        ModuleRegistry activeClient = new ModuleRegistry();
        activeClient.evaluateEarly(mod -> false, key -> null);
        activeClient.activateRuntime(true, "zig native active", true);
        assertEquals(ModuleState.ACTIVE_NATIVE, activeClient.state(AnvilModuleId.SHADER_PIPELINE));
        List<String> clientMixins = activeClient.discoverDynamicMixins(
            ModuleRegistry.class.getClassLoader(),
            ModuleRegistry.class,
            true
        );
        assertTrue(clientMixins.contains("client.shader.ShaderManagerMixin"));
        assertTrue(clientMixins.contains("client.shader.GlslCompilerMixin"));
    }

    @Test
    void unboundVanillaTerrainShaderPreservesSampleNearestAndRgssUntouched() {
        String vanillaTerrainSnippet =
            "vec4 color = (UseRgss == 1 ? sampleRGSS(Sampler0, texCoord0, 1.0f / TextureSize) : sampleNearest(Sampler0, texCoord0, 1.0f / TextureSize)) * vertexColor;";
        String adapted = AnvilShaderpackLoader.maybeAdaptBoundPackSource(vanillaTerrainSnippet);
        assertEquals(vanillaTerrainSnippet, adapted);
    }

    private static void verifyIncludeCycleMissingIncludeAndBufferTooSmall(ShaderNative api) {
        Map<String, byte[]> cycleMap = new LinkedHashMap<>();
        cycleMap.put("shaders/a.glsl", "#include \"/b.glsl\"\n".getBytes(StandardCharsets.UTF_8));
        cycleMap.put("shaders/b.glsl", "#include \"./a.glsl\"\n".getBytes(StandardCharsets.UTF_8));
        cycleMap.put("shaders/gbuffers_basic.vsh", "#version 120\n#include \"/a.glsl\"\nvoid main() { gl_Position = ftransform(); }\n".getBytes(StandardCharsets.UTF_8));
        AnvilShaderpackSource cycleSource = AnvilShaderpackSource.fromMap("cycle", null, cycleMap);
        int cycleEntry = cycleSource.findFileIndex("shaders/gbuffers_basic.vsh");

        NativePreprocessAttempt cycleAttempt = AnvilShaderpackLoader.tryPreprocessGlslNative(
            api, cycleSource, cycleEntry, ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, 32, 450,
            ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL, ShaderLayouts.ANVIL_SHADER_FAULT_NONE, 4096
        );
        assertEquals(AnvilLayouts.ANVIL_ERR_INVALID_ARG, cycleAttempt.rc());

        Map<String, byte[]> missingMap = new LinkedHashMap<>();
        missingMap.put("shaders/gbuffers_basic.fsh", "#version 120\n#include \"/does_not_exist.glsl\"\nvoid main() { gl_FragColor = vec4(1.0); }\n".getBytes(StandardCharsets.UTF_8));
        AnvilShaderpackSource missingSource = AnvilShaderpackSource.fromMap("missing", null, missingMap);
        NativePreprocessAttempt missingAttempt = AnvilShaderpackLoader.tryPreprocessGlslNative(
            api, missingSource, 0, ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, 32, 450,
            ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL, ShaderLayouts.ANVIL_SHADER_FAULT_NONE, 4096
        );
        assertEquals(AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED, missingAttempt.rc());

        Map<String, byte[]> smallBufMap = new LinkedHashMap<>();
        smallBufMap.put("shaders/gbuffers_basic.fsh", "#version 120\nvoid main() { gl_FragColor = vec4(1.0); }\n".getBytes(StandardCharsets.UTF_8));
        AnvilShaderpackSource smallBufSource = AnvilShaderpackSource.fromMap("small", null, smallBufMap);
        NativePreprocessAttempt smallAttempt = AnvilShaderpackLoader.tryPreprocessGlslNative(
            api, smallBufSource, 0, ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, 32, 450,
            ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL, ShaderLayouts.ANVIL_SHADER_FAULT_NONE, 16
        );
        assertEquals(AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL, smallAttempt.rc());
    }

    private static Path createRichZipPack(Path zipPath) throws IOException {
        String props = String.join(
            "\n",
            "# Test Zip Pack",
            "shadowMapResolution=2048",
            "shadowDistance=128.0",
            "sunPathRotation=-35.0",
            "ambientOcclusionLevel=0.8",
            "profile.HIGH=SHADOWS \\",
            "  BLOOM",
            ""
        );
        String mathGlsl = String.join(
            "\n",
            LINE_COMMENT + " math helper",
            "float anvilSaturate(float v) {",
            "    return clamp(v, 0.0, 1.0);",
            "}",
            ""
        );
        String lightingGlsl = String.join(
            "\n",
            "#include \"../common/math.glsl\"",
            "uniform float sunAngle;",
            "vec3 anvilApplyLighting(vec3 color, float strength) {",
            "    return color * anvilSaturate(strength + sunAngle * 0.0);",
            "}",
            ""
        );
        String vsh = String.join(
            "\n",
            "#version 120",
            "attribute vec4 mc_Entity;",
            "varying vec2 texcoord;",
            "flat varying vec4 vTint;",
            "void main() {",
            "    texcoord = gl_MultiTexCoord0.xy;",
            "    vTint = gl_Color + mc_Entity * 0.0;",
            "    gl_Position = ftransform();",
            "}",
            ""
        );
        String fsh = String.join(
            "\n",
            "#version 120",
            "#include \"/lib/lighting.glsl\"",
            "uniform sampler2D texture;",
            "uniform sampler2DShadow shadowtex0;",
            "uniform vec3 sunPosition;",
            "flat varying vec4 vTint;",
            "varying vec2 texcoord;",
            BLOCK_OPEN + " RENDERTARGETS: 0,1,3 " + BLOCK_CLOSE,
            "const int shadowMapResolution = 2048;",
            "const float shadowDistance = 128.0;",
            "const float sunPathRotation = -35.0;",
            "const float ambientOcclusionLevel = 0.8;",
            "const bool shadowHardwareFiltering = true;",
            "void main() {",
            "    vec4 sampleColor = texture2D(texture, texcoord) * vTint;",
            "    float sh = shadow2D(shadowtex0, vec3(texcoord, 0.5)).r;",
            "    gl_FragData[0] = vec4(anvilApplyLighting(sampleColor.rgb, sh) + sunPosition * 0.0, sampleColor.a);",
            "    gl_FragData[1] = vec4(0.5, 0.5, 1.0, 1.0);",
            "    gl_FragData[2] = vec4(1.0, 0.0, 0.0, 1.0);",
            "}",
            ""
        );

        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath), StandardCharsets.UTF_8)) {
            putEntry(zos, "shaders/shaders.properties", props);
            putEntry(zos, "shaders/common/math.glsl", mathGlsl);
            putEntry(zos, "shaders/lib/lighting.glsl", lightingGlsl);
            putEntry(zos, "shaders/gbuffers_terrain.vsh", vsh);
            putEntry(zos, "shaders/gbuffers_terrain.fsh", fsh);
        }
        return zipPath;
    }

    private static Path createDirectoryPack(Path dirPath) throws IOException {
        Path shadersDir = dirPath.resolve("shaders");
        Path libDir = shadersDir.resolve("lib");
        Files.createDirectories(libDir);
        Files.writeString(shadersDir.resolve("shaders.properties"), "shadowMapResolution=1024\n", StandardCharsets.UTF_8);
        Files.writeString(libDir.resolve("tonemap.glsl"), "vec3 tonemap(vec3 c) { return c / (c + vec3(1.0)); }\n", StandardCharsets.UTF_8);
        Files.writeString(
            shadersDir.resolve("final.vsh"),
            "#version 330 compatibility\nvarying vec2 texcoord;\nvoid main() { texcoord = gl_MultiTexCoord0.xy; gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex; }\n",
            StandardCharsets.UTF_8
        );
        Files.writeString(
            shadersDir.resolve("final.fsh"),
            String.join(
                "\n",
                "#version 330 compatibility",
                "#include \"./lib/tonemap.glsl\"",
                "uniform sampler2D colortex0;",
                "uniform float exposure = 1.0;",
                "varying vec2 texcoord;",
                BLOCK_OPEN + " DRAWBUFFERS: 0 " + BLOCK_CLOSE,
                "void main() {",
                "    vec4 c = texture2DLod(colortex0, texcoord, 0.0);",
                "    gl_FragColor = vec4(tonemap(c.rgb * exposure), c.a);",
                "}",
                ""
            ),
            StandardCharsets.UTF_8
        );
        return dirPath;
    }

    private static void putEntry(ZipOutputStream zos, String name, String text) throws IOException {
        ZipEntry ze = new ZipEntry(name);
        ze.setTime(0L);
        zos.putNextEntry(ze);
        zos.write(text.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static DeviceInfo createTestDeviceInfo() {
        return new DeviceInfo(
            "AnvilTestVulkan",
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

    private static final class Arrays {
        static void fill(byte[] arr, byte val) {
            java.util.Arrays.fill(arr, val);
        }
    }
}
