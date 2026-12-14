package dev.itsuki.anvil.client.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.pipeline.GlslCompiler;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.DeviceLimits;
import com.mojang.renderpearl.api.device.DeviceType;
import com.mojang.renderpearl.api.device.HintsAndWorkarounds;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.PreprocessedStage;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.SpvStageArtifact;
import dev.itsuki.anvil.client.shader.AnvilShaderPipelineController.PipelineStatus;
import dev.itsuki.anvil.client.shader.AnvilShaderProgramLayoutV4Snapshot.ReflectedUniformVar;
import dev.itsuki.anvil.client.shader.AnvilShaderpackSource.FileEntrySlice;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import java.io.OutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShaderV4PipelineTest {
    private static final String SLASH = String.valueOf((char) 47);
    private static final String STAR = String.valueOf((char) 42);
    private static final String BLOCK_OPEN = SLASH + STAR;
    private static final String BLOCK_CLOSE = STAR + SLASH;

    @AfterEach
    void resetController() {
        System.clearProperty(AnvilShaderPipelineController.SHADERPACK_PROPERTY);
        AnvilShaderPipelineController.deactivatePack();
        AnvilShaderpackLoader.setFaultMode(ShaderLayouts.ANVIL_SHADER_FAULT_NONE);
    }

    @Test
    void v4ReflectsStd140UniformsLowersFullscreenAndReverseZShadowAndCompilesToSpv(@TempDir Path tempDir) throws Exception {
        ShaderLayouts.verifyLayouts();
        NativeLoadResult loaded = NativeLoader.load(tempDir, ShaderV4PipelineTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        ShaderNative api = ShaderNative.bind(loaded.lookup());

        AnvilShaderpackSource source = buildMultiStageV4Source();
        V4Result compVsh = invokeV4(
            api,
            source,
            source.findFileIndex("shaders/composite.vsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX,
            ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL | ShaderLayouts.ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS
        );
        assertEquals(AnvilLayouts.ANVIL_OK, compVsh.rc());
        assertTrue(compVsh.glsl().contains("gl_VertexIndex"));
        assertFalse(compVsh.glsl().contains(") in "));

        V4Result compFsh = invokeV4(
            api,
            source,
            source.findFileIndex("shaders/composite.fsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
            ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL | ShaderLayouts.ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER
        );
        assertEquals(AnvilLayouts.ANVIL_OK, compFsh.rc());
        assertEquals(0b0101, compFsh.layout().sampledColortexMask());
        assertEquals(0b0001, compFsh.layout().sampledDepthtexMask());
        assertEquals(0b0001, compFsh.layout().sampledShadowtexMask());
        assertEquals(0, compFsh.layout().unsupportedFeatureFlags());
        assertEquals(8, compFsh.layout().uniformVarCount());
        assertEquals(160, compFsh.layout().packUboTotalBytes());

        List<ReflectedUniformVar> vars = compFsh.layout().uniforms();
        assertEquals("sunPosition", vars.get(0).name());
        assertEquals(ShaderLayouts.ANVIL_GLSL_TYPE_VEC3, vars.get(0).glslTypeId());
        assertEquals(0, vars.get(0).std140Offset());
        assertEquals(12, vars.get(0).std140Size());
        assertEquals("viewWidth", vars.get(1).name());
        assertEquals(ShaderLayouts.ANVIL_GLSL_TYPE_FLOAT, vars.get(1).glslTypeId());
        assertEquals(12, vars.get(1).std140Offset());
        assertEquals(4, vars.get(1).std140Size());
        assertEquals("shadowModelView", vars.get(6).name());
        assertEquals(ShaderLayouts.ANVIL_GLSL_TYPE_MAT4, vars.get(6).glslTypeId());
        assertEquals(32, vars.get(6).std140Offset());
        assertEquals(64, vars.get(6).std140Size());
        assertEquals("shadowProjection", vars.get(7).name());
        assertEquals(96, vars.get(7).std140Offset());
        assertEquals(64, vars.get(7).std140Size());
        assertFalse(compFsh.glsl().contains("sampler2DShadow"));
        assertTrue(compFsh.glsl().contains("uniform sampler2D shadowtex0;"));

        V4Result shadowVsh = invokeV4(
            api,
            source,
            source.findFileIndex("shaders/shadow.vsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX,
            ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL | ShaderLayouts.ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS
        );
        assertEquals(AnvilLayouts.ANVIL_OK, shadowVsh.rc());
        assertTrue(shadowVsh.glsl().contains("TerrainVertexBuffer"));
        assertFalse(shadowVsh.glsl().contains(") in "));

        V4Result shadowFsh = invokeV4(
            api,
            source,
            source.findFileIndex("shaders/shadow.fsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
            ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL | ShaderLayouts.ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS
        );
        assertEquals(AnvilLayouts.ANVIL_OK, shadowFsh.rc());
        assertFalse(shadowFsh.glsl().contains(") out "));

        Map<String, byte[]> unsupFiles = new LinkedHashMap<>();
        unsupFiles.put(
            "shaders/geom_unsupported.fsh",
            String.join(
                "\n",
                "#version 330 compatibility",
                "#extension GL_EXT_geometry_shader : require",
                "void main() {",
                "    gl_FragColor = vec4(1.0);",
                "}",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        AnvilShaderpackSource unsupSource = AnvilShaderpackSource.fromMap("v4-unsup", null, unsupFiles);
        V4Result unsup = invokeV4(
            api,
            unsupSource,
            unsupSource.findFileIndex("shaders/geom_unsupported.fsh"),
            ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
            ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL
        );
        assertEquals(AnvilLayouts.ANVIL_OK, unsup.rc());
        assertEquals(ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_GEOMETRY, unsup.layout().unsupportedFeatureFlags());

        DeviceInfo deviceInfo = createTestDeviceInfo();
        try (GlslCompiler compiler = new GlslCompiler()) {
            SpvStageArtifact spvVsh = AnvilShaderpackLoader.compileStageToSpv(
                compiler, deviceInfo, "composite.vsh", ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, compVsh.glsl(), compVsh.directives()
            );
            assertEquals(AnvilShaderpackLoader.SPIRV_MAGIC_LE, spvVsh.magicLittleEndian());

            SpvStageArtifact spvFsh = AnvilShaderpackLoader.compileStageToSpv(
                compiler, deviceInfo, "composite.fsh", ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, compFsh.glsl(), compFsh.directives()
            );
            assertEquals(AnvilShaderpackLoader.SPIRV_MAGIC_LE, spvFsh.magicLittleEndian());

            SpvStageArtifact spvShadowVsh = AnvilShaderpackLoader.compileStageToSpv(
                compiler, deviceInfo, "shadow.vsh", ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, shadowVsh.glsl(), shadowVsh.directives()
            );
            assertEquals(AnvilShaderpackLoader.SPIRV_MAGIC_LE, spvShadowVsh.magicLittleEndian());

            SpvStageArtifact spvShadowFsh = AnvilShaderpackLoader.compileStageToSpv(
                compiler, deviceInfo, "shadow.fsh", ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, shadowFsh.glsl(), shadowFsh.directives()
            );
            assertEquals(AnvilShaderpackLoader.SPIRV_MAGIC_LE, spvShadowFsh.magicLittleEndian());
        }
    }

    @Test
    void javaAndZigV4CompileProduceIdenticalGlslDirectivesAndStd140Layouts(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, ShaderV4PipelineTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        ShaderNative api = ShaderNative.bind(loaded.lookup());

        AnvilShaderpackSource source = buildMultiStageV4Source();
        AnvilCompiledShaderpack javaPack = AnvilShaderpackLoader.compileSourceV4WithApi(
            source,
            null,
            ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );
        AnvilCompiledShaderpack zigPack = AnvilShaderpackLoader.compileSourceV4WithApi(
            source,
            api,
            ShaderLayouts.ANVIL_SHADER_FAULT_NONE
        );

        assertEquals(javaPack.properties(), zigPack.properties());
        assertEquals(javaPack.stages().keySet(), zigPack.stages().keySet());
        assertEquals(0, zigPack.combinedUnsupportedFeatureFlags());

        for (String path : javaPack.stages().keySet()) {
            PreprocessedStage exp = javaPack.stages().get(path);
            PreprocessedStage act = zigPack.stages().get(path);
            assertNotNull(act, path);
            assertEquals(exp.directives(), act.directives(), "Directives mismatch on " + path);
            assertEquals(exp.layoutV4(), act.layoutV4(), "Layout v4 mismatch on " + path);
            assertEquals(exp.glslSource(), act.glslSource(), "GLSL v4 mismatch on " + path);
        }
    }

    @Test
    void controllerCoexistenceLifecycleAndUnsupportedFallback(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, ShaderV4PipelineTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        ModuleRegistry.global().evaluateEarly(modId -> false, key -> null);
        ModuleRegistry.global().activateRuntime(true, "zig native active", true);

        ModuleRegistry probe = new ModuleRegistry();
        probe.evaluateEarly(modId -> false, key -> null);
        probe.activateRuntime(true, "zig native active", true);
        List<String> discoveredMixins = probe.discoverDynamicMixins(
            ShaderV4PipelineTest.class.getClassLoader(),
            null,
            true
        );
        assertNotNull(discoveredMixins);
        assertTrue(discoveredMixins.contains("client.shader.LevelRendererShaderMixin"));
        assertEquals(
            AnvilModuleId.SHADER_PIPELINE,
            ModuleRegistry.resolveMixinOwner("client.shader.LevelRendererShaderMixin")
        );

        assertNull(AnvilShaderPipelineController.activePack());
        assertEquals(PipelineStatus.INACTIVE, AnvilShaderPipelineController.status());

        for (String conflictingMod : List.of("iris", "oculus", "optifine")) {
            ModuleRegistry conflictReg = new ModuleRegistry();
            conflictReg.evaluateEarly(conflictingMod::equals, key -> null);
            conflictReg.activateRuntime(true, "zig native active", true);
            assertEquals(
                PipelineStatus.YIELDED_CONFLICT,
                AnvilShaderPipelineController.evaluateRegistryStatus(conflictReg)
            );
        }

        Path validZip = tempDir.resolve("shaderpacks").resolve("valid-v4.zip");
        writeZipFromSource(validZip, buildMultiStageV4Source());

        System.setProperty(AnvilShaderPipelineController.SHADERPACK_PROPERTY, "valid-v4");
        assertTrue(AnvilShaderPipelineController.hasWorkForFrame());
        AnvilShaderPipelineController.maybeActivateConfiguredProperty(tempDir);
        assertEquals(PipelineStatus.ACTIVE_PACK, AnvilShaderPipelineController.status());
        assertNotNull(AnvilShaderPipelineController.activePack());
        assertEquals("", AnvilShaderPipelineController.fallbackReason());

        AnvilShaderPipelineController.setShadowFaultMode(ShaderLayouts.ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS);
        assertEquals(
            ShaderLayouts.ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS,
            AnvilShaderPipelineController.shadowFaultMode()
        );

        Map<String, byte[]> unsupMap = new LinkedHashMap<>();
        unsupMap.put(
            "shaders/composite.vsh",
            "#version 120\nvoid main() { gl_Position = ftransform(); }\n".getBytes(StandardCharsets.UTF_8)
        );
        unsupMap.put(
            "shaders/composite.gsh",
            "#version 150\nvoid main() { EmitVertex(); EndPrimitive(); }\n".getBytes(StandardCharsets.UTF_8)
        );
        unsupMap.put(
            "shaders/composite.fsh",
            "#version 120\nvoid main() { gl_FragColor = vec4(1.0); }\n".getBytes(StandardCharsets.UTF_8)
        );
        PipelineStatus unsupStatus = AnvilShaderPipelineController.activateSource(
            AnvilShaderpackSource.fromMap("geom-pack", null, unsupMap)
        );
        assertEquals(PipelineStatus.FALLBACK_UNSUPPORTED, unsupStatus);
        assertNull(AnvilShaderPipelineController.activePack());
        assertTrue(AnvilShaderPipelineController.fallbackReason().contains("unsupported_feature_flags"));

        assertEquals(PipelineStatus.ACTIVE_PACK, AnvilShaderPipelineController.activatePack(validZip));
        assertNotNull(AnvilShaderPipelineController.activePack());

        AnvilShaderPipelineController.deactivatePack();
        assertNull(AnvilShaderPipelineController.activePack());
        assertEquals(PipelineStatus.INACTIVE, AnvilShaderPipelineController.status());
        assertEquals(ShaderLayouts.ANVIL_SHADER_FAULT_NONE, AnvilShaderPipelineController.shadowFaultMode());
    }

    @Test
    void yieldsToSodiumAndEmbeddiumChunkRenderConflictWhileKeepingJavaFallbackActive() {
        for (String chunkConflictMod : List.of("sodium", "embeddium")) {
            ModuleRegistry conflictReg = new ModuleRegistry();
            conflictReg.evaluateEarly(chunkConflictMod::equals, key -> null);
            conflictReg.activateRuntime(true, "zig native active", true);
            assertEquals(
                PipelineStatus.YIELDED_CONFLICT,
                AnvilShaderPipelineController.evaluateRegistryStatus(conflictReg),
                "Expected SHADER_PIPELINE to yield when CHUNK_RENDER yields to " + chunkConflictMod
            );
            assertEquals(
                PipelineStatus.YIELDED_CONFLICT,
                AnvilShaderPipelineController.activateSource(buildMultiStageV4Source(), conflictReg)
            );
            assertNull(AnvilShaderPipelineController.activePack());
            assertTrue(AnvilShaderPipelineController.fallbackReason().contains(chunkConflictMod));
        }

        ModuleRegistry disabledChunkReg = new ModuleRegistry();
        disabledChunkReg.evaluateEarly(id -> false, key -> "anvil.module.chunk_render".equals(key) ? "false" : null);
        disabledChunkReg.activateRuntime(true, "zig native active", true);
        assertEquals(PipelineStatus.INACTIVE, AnvilShaderPipelineController.evaluateRegistryStatus(disabledChunkReg));

        ModuleRegistry fallbackChunkReg = new ModuleRegistry();
        fallbackChunkReg.evaluateEarly(id -> false, key -> null);
        fallbackChunkReg.activateRuntime(true, "zig native active", true);
        fallbackChunkReg.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, true);
        assertEquals(PipelineStatus.INACTIVE, AnvilShaderPipelineController.evaluateRegistryStatus(fallbackChunkReg));
        assertEquals(
            PipelineStatus.ACTIVE_PACK,
            AnvilShaderPipelineController.activateSource(buildMultiStageV4Source(), fallbackChunkReg)
        );
        assertNotNull(AnvilShaderPipelineController.activePack());
        AnvilShaderPipelineController.deactivatePack();
    }

    private static AnvilShaderpackSource buildMultiStageV4Source() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(
            "shaders/shaders.properties",
            "shadowMapResolution=1024\nshadowDistance=128.0\nsunPathRotation=-35.0\n".getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/lib/shadow.glsl",
            String.join(
                "\n",
                "uniform sampler2DShadow shadowtex0;",
                "float evalShadow(vec3 sc) {",
                "    return shadow2D(shadowtex0, sc).r;",
                "}",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/shadow.vsh",
            String.join(
                "\n",
                "#version 120",
                "varying vec2 texcoord;",
                "void main() {",
                "    texcoord = gl_MultiTexCoord0.xy;",
                "    gl_Position = ftransform();",
                "}",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/shadow.fsh",
            String.join(
                "\n",
                "#version 120",
                "#include \"/lib/shadow.glsl\"",
                "uniform sampler2D texture;",
                "varying vec2 texcoord;",
                "void main() {",
                "    vec4 s = texture2D(texture, texcoord);",
                "    if (s.a < 0.1) discard;",
                "    gl_FragColor = s;",
                "}",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/composite.vsh",
            String.join(
                "\n",
                "#version 120",
                "attribute vec4 mc_Entity;",
                "varying vec2 texcoord;",
                "void main() {",
                "    texcoord = gl_MultiTexCoord0.xy + mc_Entity.xy * 0.0;",
                "    gl_Position = ftransform();",
                "}",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/composite.fsh",
            String.join(
                "\n",
                "#version 120",
                "#include \"/lib/shadow.glsl\"",
                "uniform sampler2D colortex0;",
                "uniform sampler2D colortex2;",
                "uniform sampler2D depthtex0;",
                "uniform vec3 sunPosition;",
                "uniform float viewWidth;",
                "uniform float viewHeight;",
                "uniform float near;",
                "uniform float far;",
                "uniform float rainStrength;",
                "uniform mat4 shadowModelView;",
                "uniform mat4 shadowProjection;",
                "varying vec2 texcoord;",
                BLOCK_OPEN + " RENDERTARGETS: 0,1 " + BLOCK_CLOSE,
                "void main() {",
                "    vec4 c0 = texture2D(colortex0, texcoord) + texture2D(colortex2, texcoord) * 0.0;",
                "    float depth = texture2D(depthtex0, texcoord).r;",
                "    vec4 clip = vec4(texcoord * 2.0 - 1.0, depth, 1.0);",
                "    vec4 viewPos = anvil_GbufferProjectionInverse * clip;",
                "    viewPos /= max(abs(viewPos.w), 1e-6);",
                "    vec3 worldRel = (anvil_GbufferModelViewInverse * vec4(viewPos.xyz, 1.0)).xyz;",
                "    vec4 sc = anvil_ShadowModelViewProjection * vec4(worldRel, 1.0);",
                "    float vis = evalShadow(vec3(sc.xy * 0.5 + 0.5, sc.z));",
                "    float uSum = viewWidth + viewHeight + near + far + rainStrength;",
                "    vec4 sp = shadowProjection * (shadowModelView * vec4(sunPosition, 1.0));",
                "    gl_FragData[0] = vec4(c0.rgb * mix(0.35, 1.0, vis) + sp.rgb * (uSum * 0.0), 1.0);",
                "    gl_FragData[1] = vec4(depth, vis, 0.0, 1.0);",
                "}",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/final.vsh",
            String.join(
                "\n",
                "#version 120",
                "varying vec2 texcoord;",
                "void main() {",
                "    texcoord = gl_MultiTexCoord0.xy;",
                "    gl_Position = ftransform();",
                "}",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/final.fsh",
            String.join(
                "\n",
                "#version 120",
                "uniform sampler2D gcolor;",
                "uniform sampler2D gdepth;",
                "uniform int worldTime;",
                "uniform vec2 screenScale[2];",
                "varying vec2 texcoord;",
                "void main() {",
                "    vec4 c = texture2D(gcolor, texcoord);",
                "    vec4 d = texture2D(gdepth, texcoord);",
                "    gl_FragColor = vec4(c.rgb + d.rgb * 0.0 + vec3(float(worldTime) * 0.0 + screenScale[0].x * 0.0), 1.0);",
                "}",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        return AnvilShaderpackSource.fromMap("v4-test", null, files);
    }

    private static void writeZipFromSource(Path zipPath, AnvilShaderpackSource source) throws Exception {
        Files.createDirectories(zipPath.getParent());
        try (OutputStream os = Files.newOutputStream(zipPath);
             ZipOutputStream zos = new ZipOutputStream(os)) {
            if (source.propertiesUtf8().length > 0) {
                zos.putNextEntry(new ZipEntry("shaders/shaders.properties"));
                zos.write(source.propertiesUtf8());
                zos.closeEntry();
            }
            for (int i = 0; i < source.files().size(); i++) {
                String p = source.files().get(i).path();
                if ("shaders/shaders.properties".equals(p)) {
                    continue;
                }
                zos.putNextEntry(new ZipEntry(p));
                zos.write(source.readFileDataString(i).getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
    }

    private record V4Result(
        int rc,
        String glsl,
        AnvilShaderDirectivesSnapshot directives,
        AnvilShaderProgramLayoutV4Snapshot layout
    ) {}

    private static V4Result invokeV4(
        ShaderNative api,
        AnvilShaderpackSource source,
        int entryIndex,
        int stageKind,
        int flags
    ) {
        byte[] blob = source.blobUtf8();
        List<FileEntrySlice> files = source.files();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment blobSeg = arena.allocate(Math.max(16, blob.length), 8L);
            if (blob.length > 0) {
                MemorySegment.copy(blob, 0, blobSeg, ValueLayout.JAVA_BYTE, 0L, blob.length);
            }
            MemorySegment filesSeg = arena.allocate(ShaderLayouts.FILE_ENTRY_LAYOUT, files.size());
            long stride = ShaderLayouts.FILE_ENTRY_LAYOUT.byteSize();
            for (int i = 0; i < files.size(); i++) {
                FileEntrySlice f = files.get(i);
                long base = i * stride;
                filesSeg.set(ValueLayout.JAVA_INT, base, f.pathOffset());
                filesSeg.set(ValueLayout.JAVA_INT, base + 4L, f.pathLen());
                filesSeg.set(ValueLayout.JAVA_INT, base + 8L, f.dataOffset());
                filesSeg.set(ValueLayout.JAVA_INT, base + 12L, f.dataLen());
            }
            MemorySegment cfgSeg = arena.allocate(ShaderLayouts.PREPROCESS_CONFIG_LAYOUT);
            cfgSeg.set(ValueLayout.JAVA_INT, 0L, entryIndex);
            cfgSeg.set(ValueLayout.JAVA_INT, 4L, stageKind);
            cfgSeg.set(ValueLayout.JAVA_INT, 8L, 32);
            cfgSeg.set(ValueLayout.JAVA_INT, 12L, 450);
            cfgSeg.set(ValueLayout.JAVA_INT, 16L, flags);
            cfgSeg.set(ValueLayout.JAVA_INT, 20L, ShaderLayouts.ANVIL_SHADER_FAULT_NONE);

            int outCap = 32768;
            int uniCap = 64;
            int namesCap = 2048;
            MemorySegment outSeg = arena.allocate(outCap, 8L);
            MemorySegment outLenSeg = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment dirSeg = arena.allocate(ShaderLayouts.DIRECTIVES_LAYOUT);
            MemorySegment layoutSeg = arena.allocate(ShaderLayouts.PROGRAM_LAYOUT_V4);
            MemorySegment uniSeg = arena.allocate(ShaderLayouts.UNIFORM_VAR_LAYOUT, uniCap);
            MemorySegment namesSeg = arena.allocate(namesCap, 8L);
            MemorySegment statsSeg = arena.allocate(ShaderLayouts.SHADER_STATS_LAYOUT);

            int rc = api.preprocessGlslV4Raw(
                blobSeg, blob.length, filesSeg, files.size(), cfgSeg,
                outSeg, outCap, outLenSeg, dirSeg, layoutSeg,
                uniSeg, uniCap, namesSeg, namesCap, statsSeg
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                return new V4Result(rc, "", null, null);
            }
            int outLen = outLenSeg.get(ValueLayout.JAVA_INT, 0L);
            byte[] glslBytes = new byte[outLen];
            MemorySegment.copy(outSeg, ValueLayout.JAVA_BYTE, 0L, glslBytes, 0, outLen);
            return new V4Result(
                rc,
                new String(glslBytes, StandardCharsets.UTF_8),
                ShaderNative.readDirectives(dirSeg),
                ShaderNative.readLayoutV4(layoutSeg, uniSeg, namesSeg, namesCap)
            );
        }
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
}
