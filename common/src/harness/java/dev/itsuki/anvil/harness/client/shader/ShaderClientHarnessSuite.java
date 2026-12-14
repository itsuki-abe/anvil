package dev.itsuki.anvil.harness.client.shader;

import com.mojang.blaze3d.pipeline.GlslCompiler;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.util.ShaderCompileException;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.PreprocessedStage;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.SpvStageArtifact;
import dev.itsuki.anvil.client.shader.AnvilShaderDirectivesSnapshot;
import dev.itsuki.anvil.client.shader.AnvilShaderStatsSnapshot;
import dev.itsuki.anvil.client.shader.AnvilShaderpackLoader;
import dev.itsuki.anvil.client.shader.AnvilShaderpackLoader.PreprocessOutcome;
import dev.itsuki.anvil.client.shader.AnvilShaderpackSource;
import dev.itsuki.anvil.client.shader.AnvilShadowCullBridge;
import dev.itsuki.anvil.client.shader.ShaderLayouts;
import dev.itsuki.anvil.client.shader.ShaderNative;
import dev.itsuki.anvil.harness.client.ClientSliceSuite;
import dev.itsuki.anvil.harness.client.DeterministicClientScene;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator.ParityMetrics;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ShaderClientHarnessSuite implements ClientSliceSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilHarness-client-shader");

    private static final int WARMUP_PAIRS = 3;
    private static final int MEASURED_PAIRS = 7;
    private static final int BENCH_PACK_REPEATS = 8;
    private static final int BENCH_SHADOW_PASSES = 64;
    private static final int BENCH_SHADOW_CANDIDATES = 2048;

    private static final String SLASH = String.valueOf((char) 47);
    private static final String STAR = String.valueOf((char) 42);
    private static final String BLOCK_OPEN = SLASH + STAR;
    private static final String BLOCK_CLOSE = STAR + SLASH;

    @Override
    public String sliceName() {
        return "shader";
    }

    @Override
    public AnvilModuleId moduleId() {
        return AnvilModuleId.SHADER_PIPELINE;
    }

    @Override
    public void verifyAndBenchmark(Context context) throws Exception {
        ModuleRegistry registry = ModuleRegistry.global();
        registry.setForceFallbackOverride(false);
        registry.setModuleDispatchFallbackOverride(AnvilModuleId.SHADER_PIPELINE, false);
        AnvilShaderpackLoader.setFaultMode(ShaderLayouts.ANVIL_SHADER_FAULT_NONE);
        AnvilShadowCullBridge.setFaultMode(ShaderLayouts.ANVIL_SHADER_FAULT_NONE);

        if (!registry.isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE)) {
            throw new AssertionError("Expected SHADER_PIPELINE to be ACTIVE_NATIVE");
        }
        ShaderNative nativeApi = ShaderNative.globalOrNull();
        if (nativeApi == null) {
            throw new AssertionError("Expected ShaderNative.globalOrNull() != null");
        }

        NativeImage nativeShot = null;
        ParityMetrics parity;
        ParityMetrics negPixel;
        try {
            context.invalidateAndAwaitChunks(2);
            nativeShot = context.captureScreenshot("shader-active-native");
            parity = ScreenshotParityValidator.assertExactParity(
                context.vanillaReferenceScreenshot(),
                nativeShot,
                "shader-" + context.requestedBackend()
            );
            negPixel = ScreenshotParityValidator.verifySinglePixelMutationNegativeControl(nativeShot);
        } finally {
            if (nativeShot != null && !nativeShot.isClosed()) {
                nativeShot.close();
            }
        }

        LiveVerificationOutcome liveOutcome = context.computeOnClient(mc -> {
            try {
                DeviceInfo liveDeviceInfo = RenderSystem.getDevice().getDeviceInfo();
                Path packZip = context.scene().syntheticShaderpackZip();
                if (packZip == null || !Files.isRegularFile(packZip)) {
                    throw new AssertionError("Missing staged synthetic shaderpack zip: " + packZip);
                }

                Path packDir = packZip.getParent();
                List<AnvilCompiledShaderpack> discovered = AnvilShaderpackLoader.discoverAndRefreshCache(packDir);
                boolean foundStaged = false;
                for (AnvilCompiledShaderpack p : discovered) {
                    if ("anvil-test-pack.zip".equals(p.packName())) {
                        foundStaged = true;
                        break;
                    }
                }
                if (!foundStaged) {
                    throw new AssertionError("AnvilShaderpackLoader did not discover anvil-test-pack.zip in " + packDir);
                }

                AnvilShaderpackSource stagedSource = AnvilShaderpackSource.load(packZip);
                AnvilCompiledShaderpack javaPack = AnvilShaderpackLoader.compileSourceWithApi(
                    stagedSource,
                    null,
                    ShaderLayouts.ANVIL_SHADER_FAULT_NONE
                );
                AnvilCompiledShaderpack zigPack = AnvilShaderpackLoader.compileSourceWithApi(
                    stagedSource,
                    nativeApi,
                    ShaderLayouts.ANVIL_SHADER_FAULT_NONE
                );

                if (!javaPack.properties().equals(zigPack.properties())) {
                    throw new AssertionError("Properties parity mismatch: " + javaPack.properties() + " vs " + zigPack.properties());
                }
                if (!"2048".equals(zigPack.properties().get("shadowMapResolution"))
                    || !"SHADOWS BLOOM".equals(zigPack.properties().get("profile.HIGH"))) {
                    throw new AssertionError("Unexpected parsed shaders.properties: " + zigPack.properties());
                }

                for (String stagePath : javaPack.stages().keySet()) {
                    PreprocessedStage exp = javaPack.stages().get(stagePath);
                    PreprocessedStage act = zigPack.stages().get(stagePath);
                    if (act == null || !exp.directives().equals(act.directives()) || !exp.glslSource().equals(act.glslSource())) {
                        throw new AssertionError("Preprocessed GLSL parity mismatch on " + stagePath);
                    }
                }

                PreprocessedStage terrainFsh = zigPack.stages().get("shaders/gbuffers_terrain.fsh");
                if (terrainFsh == null) {
                    throw new AssertionError("Missing shaders/gbuffers_terrain.fsh in compiled pack");
                }
                AnvilShaderDirectivesSnapshot fshDir = terrainFsh.directives();
                if (fshDir.drawbuffersCount() != 3
                    || !List.of(0, 1, 3).equals(fshDir.renderTargets())
                    || fshDir.rendertargetsMask() != 0b1011
                    || fshDir.shadowMapResolution() != 2048
                    || fshDir.includesResolved() != 1
                    || !fshDir.hasRenderTargetsDirective()
                    || !fshDir.legacyLowered()) {
                    throw new AssertionError("Unexpected directives for gbuffers_terrain.fsh: " + fshDir);
                }

                int spvCompiled = 0;
                int faultsPassed = 0;
                int fshIndex = stagedSource.findFileIndex("shaders/gbuffers_terrain.fsh");

                try (GlslCompiler compiler = new GlslCompiler()) {
                    List<SpvStageArtifact> spvStages = AnvilShaderpackLoader.compilePackToSpv(zigPack, compiler, liveDeviceInfo);
                    if (spvStages.size() < 2) {
                        throw new AssertionError("Expected >= 2 compiled SPIR-V stages, got " + spvStages.size());
                    }
                    for (SpvStageArtifact art : spvStages) {
                        if (art.magicLittleEndian() != AnvilShaderpackLoader.SPIRV_MAGIC_LE || art.byteLength() < 64) {
                            throw new AssertionError("Invalid SPIR-V artifact: " + art);
                        }
                        spvCompiled++;
                    }

                    long invBefore = AnvilShaderpackLoader.totalCompilerInvocations();
                    SpvStageArtifact mixinArt = AnvilShaderpackLoader.compileRawWithBoundPack(
                        compiler,
                        liveDeviceInfo,
                        stagedSource,
                        fshIndex,
                        ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
                        ShaderLayouts.ANVIL_SHADER_FAULT_NONE
                    );
                    long invAfter = AnvilShaderpackLoader.totalCompilerInvocations();
                    if (mixinArt.magicLittleEndian() != AnvilShaderpackLoader.SPIRV_MAGIC_LE || invAfter <= invBefore) {
                        throw new AssertionError("GlslCompilerMixin bound-pack compilation check failed");
                    }
                    spvCompiled++;

                    PreprocessOutcome skipIncludesOut = AnvilShaderpackLoader.preprocessGlslNative(
                        nativeApi,
                        stagedSource,
                        fshIndex,
                        ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
                        32,
                        450,
                        ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL,
                        ShaderLayouts.ANVIL_SHADER_FAULT_SKIP_INCLUDES
                    );
                    boolean threwOnUnresolved = false;
                    try {
                        AnvilShaderpackLoader.compileStageToSpv(
                            compiler,
                            liveDeviceInfo,
                            "fault-skip-includes.fsh",
                            ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
                            skipIncludesOut.glslSource(),
                            skipIncludesOut.directives()
                        );
                    } catch (ShaderCompileException expected) {
                        threwOnUnresolved = true;
                    }
                    if (!threwOnUnresolved) {
                        throw new AssertionError("ANVIL_SHADER_FAULT_SKIP_INCLUDES did not trigger ShaderCompileException");
                    }
                    faultsPassed++;

                    PreprocessOutcome dropRtOut = AnvilShaderpackLoader.preprocessGlslNative(
                        nativeApi,
                        stagedSource,
                        fshIndex,
                        ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT,
                        32,
                        450,
                        ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL,
                        ShaderLayouts.ANVIL_SHADER_FAULT_DROP_RENDERTARGETS
                    );
                    if (dropRtOut.directives().equals(fshDir)
                        || dropRtOut.directives().hasRenderTargetsDirective()
                        || dropRtOut.directives().drawbuffersCount() != 0) {
                        throw new AssertionError("ANVIL_SHADER_FAULT_DROP_RENDERTARGETS was not caught by directive oracle");
                    }
                    faultsPassed++;
                }

                ShadowCorpus liveShadowCorpus = buildShadowCorpusFromClientWorld(mc, context.scene(), BENCH_SHADOW_CANDIDATES);
                byte[] javaFlags = new byte[liveShadowCorpus.count];
                byte[] zigFlags = new byte[liveShadowCorpus.count];
                int javaCasters = AnvilShadowCullBridge.cullShadowCascadeJava(
                    DeterministicClientScene.CAMERA_X,
                    DeterministicClientScene.CAMERA_EYE_Y,
                    DeterministicClientScene.CAMERA_Z,
                    128.0 * 128.0,
                    liveShadowCorpus.planes12,
                    12,
                    ShaderLayouts.ANVIL_SHADER_FAULT_NONE,
                    liveShadowCorpus.minX,
                    liveShadowCorpus.minY,
                    liveShadowCorpus.minZ,
                    liveShadowCorpus.maxX,
                    liveShadowCorpus.maxY,
                    liveShadowCorpus.maxZ,
                    liveShadowCorpus.count,
                    javaFlags
                );
                int rcCull = AnvilShadowCullBridge.cullShadowCascadeNative(
                    nativeApi,
                    DeterministicClientScene.CAMERA_X,
                    DeterministicClientScene.CAMERA_EYE_Y,
                    DeterministicClientScene.CAMERA_Z,
                    128.0 * 128.0,
                    liveShadowCorpus.planes12,
                    12,
                    ShaderLayouts.ANVIL_SHADER_FAULT_NONE,
                    liveShadowCorpus.minX,
                    liveShadowCorpus.minY,
                    liveShadowCorpus.minZ,
                    liveShadowCorpus.maxX,
                    liveShadowCorpus.maxY,
                    liveShadowCorpus.maxZ,
                    liveShadowCorpus.count,
                    zigFlags
                );
                if (rcCull != AnvilLayouts.ANVIL_OK || javaCasters <= 0 || !Arrays.equals(javaFlags, zigFlags)) {
                    throw new AssertionError("Shadow cascade parity failed: rc=" + rcCull + " javaCasters=" + javaCasters);
                }

                byte[] faultFlags = new byte[liveShadowCorpus.count];
                Arrays.fill(faultFlags, (byte) 1);
                int rcFaultCull = AnvilShadowCullBridge.cullShadowCascadeNative(
                    nativeApi,
                    DeterministicClientScene.CAMERA_X,
                    DeterministicClientScene.CAMERA_EYE_Y,
                    DeterministicClientScene.CAMERA_Z,
                    128.0 * 128.0,
                    liveShadowCorpus.planes12,
                    12,
                    ShaderLayouts.ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS,
                    liveShadowCorpus.minX,
                    liveShadowCorpus.minY,
                    liveShadowCorpus.minZ,
                    liveShadowCorpus.maxX,
                    liveShadowCorpus.maxY,
                    liveShadowCorpus.maxZ,
                    liveShadowCorpus.count,
                    faultFlags
                );
                if (rcFaultCull != AnvilLayouts.ANVIL_OK || Arrays.equals(javaFlags, faultFlags)) {
                    throw new AssertionError("ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS was not caught by shadow parity oracle");
                }
                for (byte b : faultFlags) {
                    if (b != 0) {
                        throw new AssertionError("Expected zeroed caster flags under CULL_ALL_SHADOW_CASTERS");
                    }
                }
                faultsPassed++;

                return new LiveVerificationOutcome(spvCompiled, faultsPassed, liveShadowCorpus);
            } finally {
                AnvilShaderpackLoader.setFaultMode(ShaderLayouts.ANVIL_SHADER_FAULT_NONE);
                AnvilShadowCullBridge.setFaultMode(ShaderLayouts.ANVIL_SHADER_FAULT_NONE);
            }
        });

        AnvilShaderpackSource benchPack = buildBenchmarkPackCorpus();
        ShadowCorpus shadowCorpus = liveOutcome.shadowCorpus();

        double[] fallbackSamples = new double[MEASURED_PAIRS];
        double[] nativeSamples = new double[MEASURED_PAIRS];
        int errorCount = 0;
        boolean checksumMatched = true;
        long verifiedChecksum = 0L;

        for (int pair = 0; pair < WARMUP_PAIRS + MEASURED_PAIRS; pair++) {
            if (pair == WARMUP_PAIRS) {
                AnvilShaderpackLoader.resetStats();
            }
            boolean reverse = (pair & 1) == 1;
            TimedPassResult fbRes;
            TimedPassResult natRes;
            if (!reverse) {
                fbRes = runBenchmarkPass(null, benchPack, shadowCorpus);
                natRes = runBenchmarkPass(nativeApi, benchPack, shadowCorpus);
            } else {
                natRes = runBenchmarkPass(nativeApi, benchPack, shadowCorpus);
                fbRes = runBenchmarkPass(null, benchPack, shadowCorpus);
            }
            if (fbRes.error() || natRes.error() || fbRes.checksum() != natRes.checksum()) {
                errorCount++;
                checksumMatched = false;
            }
            if (pair >= WARMUP_PAIRS) {
                int idx = pair - WARMUP_PAIRS;
                fallbackSamples[idx] = fbRes.elapsedMs();
                nativeSamples[idx] = natRes.elapsedMs();
                verifiedChecksum = natRes.checksum();
            }
        }

        registry.setForceFallbackOverride(false);
        registry.setModuleDispatchFallbackOverride(AnvilModuleId.SHADER_PIPELINE, false);
        AnvilShaderpackLoader.setFaultMode(ShaderLayouts.ANVIL_SHADER_FAULT_NONE);
        AnvilShadowCullBridge.setFaultMode(ShaderLayouts.ANVIL_SHADER_FAULT_NONE);

        AnvilShaderStatsSnapshot measuredStats = AnvilShaderpackLoader.snapshotStats();
        if (errorCount != 0 || !checksumMatched) {
            throw new AssertionError("Shader benchmark parity failed: errors=" + errorCount + " checksumMatched=" + checksumMatched);
        }
        if (measuredStats.shadersPreprocessed() <= 0L
            || measuredStats.bytesScanned() <= 0L
            || measuredStats.includesExpanded() <= 0L
            || measuredStats.shadowCandidatesTested() <= 0L
            || measuredStats.shadowCastersEmitted() <= 0L) {
            throw new AssertionError("Expected positive native work counters in ShaderClientHarnessSuite: " + measuredStats);
        }

        double fbMedian = median(fallbackSamples);
        double fbMin = min(fallbackSamples);
        double fbMax = max(fallbackSamples);
        double natMedian = median(nativeSamples);
        double natMin = min(nativeSamples);
        double natMax = max(nativeSamples);
        double ratio = natMedian > 0.0 ? round4(fbMedian / natMedian) : 1.0;

        Path outPath = context.reportPath(sliceName());
        if (outPath.getParent() != null) {
            Files.createDirectories(outPath.getParent());
        }

        String checksumHex = String.format(Locale.ROOT, "%016x", verifiedChecksum);
        String json = "{\n"
            + "  \"slice\": \"shader\",\n"
            + "  \"loader\": \"fabric\",\n"
            + "  \"backend\": \"" + escapeJson(context.requestedBackend()) + "\",\n"
            + "  \"active_backend\": \"" + escapeJson(context.activeBackendName()) + "\",\n"
            + "  \"device_name\": \"" + escapeJson(context.deviceName()) + "\",\n"
            + "  \"driver_info\": \"" + escapeJson(context.driverInfo()) + "\",\n"
            + "  \"error_count\": " + errorCount + ",\n"
            + "  \"checksum_matched\": " + checksumMatched + ",\n"
            + "  \"structural_checksum_hex\": \"" + checksumHex + "\",\n"
            + "  \"screenshot_width\": " + parity.width() + ",\n"
            + "  \"screenshot_height\": " + parity.height() + ",\n"
            + "  \"screenshot_mse\": " + formatDouble(parity.mse()) + ",\n"
            + "  \"negative_control_mse\": " + formatDouble(negPixel.mse()) + ",\n"
            + "  \"fault_controls_passed\": " + liveOutcome.faultControlsPassed() + ",\n"
            + "  \"warmup_pairs\": " + WARMUP_PAIRS + ",\n"
            + "  \"measured_pairs\": " + MEASURED_PAIRS + ",\n"
            + "  \"fallback_java_ms\": {\n"
            + "    \"median\": " + formatDouble(round4(fbMedian)) + ",\n"
            + "    \"min\": " + formatDouble(round4(fbMin)) + ",\n"
            + "    \"max\": " + formatDouble(round4(fbMax)) + ",\n"
            + "    \"samples\": " + formatArray(fallbackSamples) + "\n"
            + "  },\n"
            + "  \"active_native_ms\": {\n"
            + "    \"median\": " + formatDouble(round4(natMedian)) + ",\n"
            + "    \"min\": " + formatDouble(round4(natMin)) + ",\n"
            + "    \"max\": " + formatDouble(round4(natMax)) + ",\n"
            + "    \"samples\": " + formatArray(nativeSamples) + "\n"
            + "  },\n"
            + "  \"speedup_ratio\": " + formatDouble(ratio) + ",\n"
            + "  \"work_counters\": {\n"
            + "    \"shaders_preprocessed\": " + measuredStats.shadersPreprocessed() + ",\n"
            + "    \"bytes_scanned\": " + measuredStats.bytesScanned() + ",\n"
            + "    \"includes_expanded\": " + measuredStats.includesExpanded() + ",\n"
            + "    \"shadow_candidates_tested\": " + measuredStats.shadowCandidatesTested() + ",\n"
            + "    \"shadow_casters_emitted\": " + measuredStats.shadowCastersEmitted() + ",\n"
            + "    \"spv_modules_compiled\": " + liveOutcome.spvModulesCompiled() + ",\n"
            + "    \"pixels_verified\": " + parity.totalPixels() + "\n"
            + "  }\n"
            + "}\n";

        writeAtomically(outPath, json);
        LOGGER.info(
            "ShaderClientHarnessSuite passed on {} ({}): mse={}, faults={}, Java={}ms -> Zig={}ms ({}x)",
            context.requestedBackend(),
            context.deviceName(),
            parity.mse(),
            liveOutcome.faultControlsPassed(),
            round4(fbMedian),
            round4(natMedian),
            ratio
        );
    }

    private record LiveVerificationOutcome(
        int spvModulesCompiled,
        int faultControlsPassed,
        ShadowCorpus shadowCorpus
    ) {}

    private record ShadowCorpus(
        int count,
        double[] minX,
        double[] minY,
        double[] minZ,
        double[] maxX,
        double[] maxY,
        double[] maxZ,
        float[] planes12
    ) {}

    private record TimedPassResult(double elapsedMs, long checksum, boolean error) {}

    private static TimedPassResult runBenchmarkPass(
        ShaderNative nativeApiOrNull,
        AnvilShaderpackSource benchPack,
        ShadowCorpus shadowCorpus
    ) {
        byte[] flags = new byte[shadowCorpus.count];
        long hash = 0xcbf29ce484222325L;
        boolean err = false;

        long t0 = System.nanoTime();
        try {
            for (int r = 0; r < BENCH_PACK_REPEATS; r++) {
                AnvilCompiledShaderpack compiled = AnvilShaderpackLoader.compileSourceWithApi(
                    benchPack,
                    nativeApiOrNull,
                    ShaderLayouts.ANVIL_SHADER_FAULT_NONE
                );
                hash = mixHash(hash, compiled.properties().size());
                for (Map.Entry<String, String> pe : compiled.properties().entrySet()) {
                    hash = mixHash(hash, pe.getKey().hashCode());
                    hash = mixHash(hash, pe.getValue().hashCode());
                }
                for (PreprocessedStage st : compiled.stages().values()) {
                    hash = mixHash(hash, st.glslSource().length());
                    hash = mixHash(hash, st.glslSource().hashCode());
                    hash = mixHash(hash, st.directives().rendertargetsMask());
                    hash = mixHash(hash, st.directives().directiveFlags());
                    hash = mixHash(hash, st.directives().includesResolved());
                }
            }

            for (int p = 0; p < BENCH_SHADOW_PASSES; p++) {
                double camShift = (p & 7) * 0.25;
                int emitted;
                if (nativeApiOrNull != null) {
                    int rc = AnvilShadowCullBridge.cullShadowCascadeNative(
                        nativeApiOrNull,
                        DeterministicClientScene.CAMERA_X + camShift,
                        DeterministicClientScene.CAMERA_EYE_Y,
                        DeterministicClientScene.CAMERA_Z - camShift,
                        128.0 * 128.0,
                        shadowCorpus.planes12,
                        12,
                        ShaderLayouts.ANVIL_SHADER_FAULT_NONE,
                        shadowCorpus.minX,
                        shadowCorpus.minY,
                        shadowCorpus.minZ,
                        shadowCorpus.maxX,
                        shadowCorpus.maxY,
                        shadowCorpus.maxZ,
                        shadowCorpus.count,
                        flags
                    );
                    if (rc != AnvilLayouts.ANVIL_OK) {
                        err = true;
                        break;
                    }
                    emitted = 0;
                    for (int i = 0; i < shadowCorpus.count; i++) {
                        if (flags[i] != 0) {
                            emitted++;
                        }
                    }
                } else {
                    emitted = AnvilShadowCullBridge.cullShadowCascadeJava(
                        DeterministicClientScene.CAMERA_X + camShift,
                        DeterministicClientScene.CAMERA_EYE_Y,
                        DeterministicClientScene.CAMERA_Z - camShift,
                        128.0 * 128.0,
                        shadowCorpus.planes12,
                        12,
                        ShaderLayouts.ANVIL_SHADER_FAULT_NONE,
                        shadowCorpus.minX,
                        shadowCorpus.minY,
                        shadowCorpus.minZ,
                        shadowCorpus.maxX,
                        shadowCorpus.maxY,
                        shadowCorpus.maxZ,
                        shadowCorpus.count,
                        flags
                    );
                }
                hash = mixHash(hash, emitted);
                for (int i = 0; i < shadowCorpus.count; i += 16) {
                    hash = mixHash(hash, flags[i]);
                }
            }
        } catch (RuntimeException ex) {
            err = true;
        }
        long elapsedNs = System.nanoTime() - t0;
        return new TimedPassResult((double) elapsedNs / 1_000_000.0, hash, err);
    }

    private static long mixHash(long h, long val) {
        long x = h ^ val;
        return x * 0x100000001b3L;
    }

    private static ShadowCorpus buildShadowCorpusFromClientWorld(
        net.minecraft.client.Minecraft mc,
        DeterministicClientScene.SceneInfo scene,
        int targetCount
    ) {
        List<AABB> boxes = new ArrayList<>(targetCount);
        if (mc.level != null) {
            for (Entity entity : mc.level.entitiesForRendering()) {
                boxes.add(entity.getBoundingBox());
                if (boxes.size() >= targetCount) {
                    break;
                }
            }
        }
        for (BlockPos pos : scene.foregroundChestPositions()) {
            if (boxes.size() < targetCount) {
                boxes.add(new AABB(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0));
            }
        }
        for (BlockPos pos : scene.occludedChestPositions()) {
            if (boxes.size() < targetCount) {
                boxes.add(new AABB(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0));
            }
        }

        Random rng = new Random(0x2640_54AD_0C11_BEEFL);
        while (boxes.size() < targetCount) {
            double cx = DeterministicClientScene.CAMERA_X + (rng.nextDouble() * 240.0 - 120.0);
            double cy = DeterministicClientScene.CAMERA_EYE_Y + (rng.nextDouble() * 120.0 - 60.0);
            double cz = DeterministicClientScene.CAMERA_Z + (rng.nextDouble() * 240.0 - 120.0);
            double hx = 0.3 + rng.nextDouble() * 3.5;
            double hy = 0.5 + rng.nextDouble() * 4.5;
            double hz = 0.3 + rng.nextDouble() * 3.5;
            boxes.add(new AABB(cx - hx, cy - hy, cz - hz, cx + hx, cy + hy, cz + hz));
        }

        int n = boxes.size();
        double[] minX = new double[n];
        double[] minY = new double[n];
        double[] minZ = new double[n];
        double[] maxX = new double[n];
        double[] maxY = new double[n];
        double[] maxZ = new double[n];
        for (int i = 0; i < n; i++) {
            AABB b = boxes.get(i);
            minX[i] = b.minX;
            minY[i] = b.minY;
            minZ[i] = b.minZ;
            maxX[i] = b.maxX;
            maxY[i] = b.maxY;
            maxZ[i] = b.maxZ;
        }

        float[] planes12 = new float[] {
            1.0f, 0.0f, 0.0f, 80.0f,
            -1.0f, 0.0f, 0.0f, 80.0f,
            0.0f, 1.0f, 0.0f, 64.0f,
            0.0f, -1.0f, 0.0f, 96.0f,
            0.0f, 0.0f, 1.0f, 80.0f,
            0.0f, 0.0f, -1.0f, 80.0f,
            0.70710677f, 0.0f, 0.70710677f, 72.0f,
            -0.70710677f, 0.0f, 0.70710677f, 72.0f,
            0.0f, 0.70710677f, 0.70710677f, 72.0f,
            0.0f, -0.70710677f, 0.70710677f, 72.0f,
            0.57735026f, 0.57735026f, -0.57735026f, 88.0f,
            -0.57735026f, -0.57735026f, 0.57735026f, 88.0f
        };

        return new ShadowCorpus(n, minX, minY, minZ, maxX, maxY, maxZ, planes12);
    }

    private static AnvilShaderpackSource buildBenchmarkPackCorpus() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        String props = String.join(
            "\n",
            "# Benchmark Iris Pack",
            "shadowMapResolution=2048",
            "shadowDistance=128.0",
            "sunPathRotation=-35.0",
            "ambientOcclusionLevel=0.8",
            "profile.LOW=SHADOWS",
            "profile.MEDIUM=SHADOWS \\",
            "  BLOOM \\",
            "  TAA",
            "profile.HIGH=SHADOWS \\",
            "  BLOOM \\",
            "  TAA \\",
            "  VL_CLOUDS \\",
            "  SSR",
            "screen=[SHADOWS LIGHTING ATMOSPHERE POST]",
            "sliders=shadowDistance sunPathRotation ambientOcclusionLevel",
            ""
        );
        files.put("shaders/shaders.properties", props.getBytes(StandardCharsets.UTF_8));

        String commonMath = String.join(
            "\n",
            "float anvilFastSaturate(float x) { return clamp(x, 0.0, 1.0); }",
            "vec3 anvilGammaToLinear(vec3 c) { return pow(max(c, vec3(0.0)), vec3(2.2)); }",
            "vec3 anvilLinearToGamma(vec3 c) { return pow(max(c, vec3(0.0)), vec3(1.0 / 2.2)); }",
            ""
        );
        String shadowLib = String.join(
            "\n",
            "#include \"/lib/math.glsl\"",
            "uniform sampler2DShadow shadowtex0;",
            "uniform float shadowLightStrength;",
            "float anvilEvalShadow(vec3 shadowPos) {",
            "    float tap = shadow2D(shadowtex0, shadowPos).r;",
            "    return mix(0.25, 1.0, anvilFastSaturate(tap + shadowLightStrength * 0.0));",
            "}",
            ""
        );
        String brdfLib = String.join(
            "\n",
            "#include \"./shadow.glsl\"",
            "uniform vec3 sunPosition;",
            "uniform vec3 skyColor;",
            "vec3 anvilShadeSurface(vec3 albedo, vec3 normal, vec3 shadowPos) {",
            "    vec3 l = normalize(sunPosition + vec3(0.001));",
            "    float ndotl = anvilFastSaturate(dot(normal, l));",
            "    float vis = anvilEvalShadow(shadowPos);",
            "    return anvilGammaToLinear(albedo) * (skyColor * 0.25 + vec3(ndotl * vis));",
            "}",
            ""
        );
        files.put("shaders/lib/math.glsl", commonMath.getBytes(StandardCharsets.UTF_8));
        files.put("shaders/lib/shadow.glsl", shadowLib.getBytes(StandardCharsets.UTF_8));
        files.put("shaders/lib/brdf.glsl", brdfLib.getBytes(StandardCharsets.UTF_8));

        String[] programs = new String[] {
            "gbuffers_basic",
            "gbuffers_textured",
            "gbuffers_terrain",
            "gbuffers_entities",
            "gbuffers_water",
            "shadow",
            "composite",
            "final"
        };

        for (int idx = 0; idx < programs.length; idx++) {
            String prog = programs[idx];
            String vsh = String.join(
                "\n",
                "#version 120",
                "attribute vec4 mc_Entity;",
                "attribute vec2 mc_midTexCoord;",
                "varying vec2 texcoord;",
                "varying vec2 lmcoord;",
                "varying vec3 vNormal;",
                "flat varying vec4 vColor;",
                "void main() {",
                "    texcoord = gl_MultiTexCoord0.xy;",
                "    lmcoord = gl_MultiTexCoord1.xy + mc_midTexCoord * 0.0;",
                "    vNormal = normalize(gl_NormalMatrix * gl_Normal);",
                "    vColor = gl_Color + mc_Entity * 0.0;",
                "    gl_Position = ftransform();",
                "}",
                ""
            );
            String fsh = String.join(
                "\n",
                "#version 120",
                "#include \"/lib/brdf.glsl\"",
                "uniform sampler2D texture;",
                "uniform sampler2D lightmap;",
                "uniform float exposure;",
                "varying vec2 texcoord;",
                "varying vec2 lmcoord;",
                "varying vec3 vNormal;",
                "flat varying vec4 vColor;",
                BLOCK_OPEN + " RENDERTARGETS: 0,1,3 " + BLOCK_CLOSE,
                "const int shadowMapResolution = 2048;",
                "const float shadowDistance = 128.0;",
                "const float sunPathRotation = -35.0;",
                "const float ambientOcclusionLevel = 0.8;",
                "const bool shadowHardwareFiltering = true;",
                "void main() {",
                "    vec4 baseSample = texture2D(texture, texcoord) * vColor;",
                "    vec4 lmSample = texture2DLod(lightmap, lmcoord, 0.0);",
                "    vec3 lit = anvilShadeSurface(baseSample.rgb * lmSample.rgb, normalize(vNormal), vec3(texcoord, 0.5));",
                "    gl_FragData[0] = vec4(anvilLinearToGamma(lit * max(exposure, 1.0)), baseSample.a);",
                "    gl_FragData[1] = vec4(normalize(vNormal) * 0.5 + 0.5, 1.0);",
                "    gl_FragData[2] = vec4(lmcoord, float(" + idx + ") * 0.1, 1.0);",
                "}",
                ""
            );
            files.put("shaders/" + prog + ".vsh", vsh.getBytes(StandardCharsets.UTF_8));
            files.put("shaders/" + prog + ".fsh", fsh.getBytes(StandardCharsets.UTF_8));
        }
        return AnvilShaderpackSource.fromMap("anvil-bench-pack", null, files);
    }

    private static void writeAtomically(Path target, String content) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private static double median(double[] values) {
        double[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        return copy[copy.length / 2];
    }

    private static double min(double[] values) {
        double m = values[0];
        for (int i = 1; i < values.length; i++) {
            if (values[i] < m) {
                m = values[i];
            }
        }
        return m;
    }

    private static double max(double[] values) {
        double m = values[0];
        for (int i = 1; i < values.length; i++) {
            if (values[i] > m) {
                m = values[i];
            }
        }
        return m;
    }

    private static double round4(double v) {
        return Math.round(v * 10_000.0) / 10_000.0;
    }

    private static String formatDouble(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static String formatArray(double[] values) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(formatDouble(round4(values[i])));
        }
        sb.append("]");
        return sb.toString();
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
