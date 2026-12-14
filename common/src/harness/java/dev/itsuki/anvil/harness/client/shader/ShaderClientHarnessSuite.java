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
import dev.itsuki.anvil.client.shader.AnvilShaderPipelineController;
import dev.itsuki.anvil.client.shader.AnvilShaderPipelineController.PipelineStatus;
import dev.itsuki.anvil.client.shader.AnvilShaderPipelineRenderer;
import dev.itsuki.anvil.client.shader.AnvilShaderProgramLayoutV4Snapshot;
import dev.itsuki.anvil.client.shader.AnvilShaderProgramLayoutV4Snapshot.ReflectedUniformVar;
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
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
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
        AnvilShaderPipelineController.deactivatePack();
        AnvilShaderPipelineRenderer.resetGpuCounters();

        if (!registry.isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE)) {
            throw new AssertionError("Expected SHADER_PIPELINE to be ACTIVE_NATIVE");
        }
        ShaderNative nativeApi = ShaderNative.globalOrNull();
        if (nativeApi == null) {
            throw new AssertionError("Expected ShaderNative.globalOrNull() != null");
        }
        if (AnvilShaderPipelineController.activePack() != null
            || AnvilShaderPipelineController.status() != PipelineStatus.INACTIVE) {
            throw new AssertionError("Expected AnvilShaderPipelineController inactive by default");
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
            if (AnvilShaderPipelineRenderer.shadedFramesRendered() != 0L) {
                throw new AssertionError("Expected zero GPU shaderpack frames when no pack is active");
            }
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
                AnvilCompiledShaderpack javaPack = AnvilShaderpackLoader.compileSourceV4WithApi(
                    stagedSource,
                    null,
                    ShaderLayouts.ANVIL_SHADER_FAULT_NONE
                );
                AnvilCompiledShaderpack zigPack = AnvilShaderpackLoader.compileSourceV4WithApi(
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
                    if (act == null
                        || !exp.directives().equals(act.directives())
                        || !exp.layoutV4().equals(act.layoutV4())
                        || !exp.glslSource().equals(act.glslSource())) {
                        throw new AssertionError("Preprocessed v4 GLSL parity mismatch on " + stagePath);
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
            }
        });

        LiveGpuRenderMetrics gpuMetrics = runLiveMultiPassGpuShaderpackProof(context);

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
        AnvilShaderPipelineController.deactivatePack();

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

        int totalFaultControlsPassed = liveOutcome.faultControlsPassed() + gpuMetrics.gpuFaultControlsPassed();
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
            + "  \"shaded_world_mse\": " + formatDouble(round4(gpuMetrics.shadedWorldMse())) + ",\n"
            + "  \"shaded_determinism_mse\": " + formatDouble(round4(gpuMetrics.shadedDeterminismMse())) + ",\n"
            + "  \"shadow_fault_control_mse\": " + formatDouble(round4(gpuMetrics.shadowFaultControlMse())) + ",\n"
            + "  \"fallback_unsupported_mse\": " + formatDouble(round4(gpuMetrics.fallbackUnsupportedMse())) + ",\n"
            + "  \"restored_vanilla_mse\": " + formatDouble(round4(gpuMetrics.restoredVanillaMse())) + ",\n"
            + "  \"negative_control_mse\": " + formatDouble(negPixel.mse()) + ",\n"
            + "  \"fault_controls_passed\": " + totalFaultControlsPassed + ",\n"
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
            + "    \"gpu_shaded_frames\": " + gpuMetrics.gpuShadedFrames() + ",\n"
            + "    \"gpu_shadow_passes\": " + gpuMetrics.gpuShadowPasses() + ",\n"
            + "    \"gpu_composite_passes\": " + gpuMetrics.gpuCompositePasses() + ",\n"
            + "    \"gpu_final_passes\": " + gpuMetrics.gpuFinalPasses() + ",\n"
            + "    \"gpu_live_shadow_candidates\": " + gpuMetrics.liveShadowCandidates() + ",\n"
            + "    \"gpu_live_shadow_casters\": " + gpuMetrics.liveShadowCasters() + ",\n"
            + "    \"pixels_verified\": " + parity.totalPixels() + "\n"
            + "  }\n"
            + "}\n";

        writeAtomically(outPath, json);
        LOGGER.info(
            "ShaderClientHarnessSuite passed on {} ({}): vanillaMse={}, shadedMse={}, shadowFaultMse={}, detMse={}, faults={}, Java={}ms -> Zig={}ms ({}x)",
            context.requestedBackend(),
            context.deviceName(),
            parity.mse(),
            round4(gpuMetrics.shadedWorldMse()),
            round4(gpuMetrics.shadowFaultControlMse()),
            round4(gpuMetrics.shadedDeterminismMse()),
            totalFaultControlsPassed,
            round4(fbMedian),
            round4(natMedian),
            ratio
        );
    }

    private static LiveGpuRenderMetrics runLiveMultiPassGpuShaderpackProof(Context context) throws Exception {
        Path tempDir = Files.createTempDirectory("anvil-live-shaderpack");
        NativeImage shadedFrame1 = null;
        NativeImage shadedFrame2 = null;
        NativeImage unshadowedFrame = null;
        NativeImage fallbackFrame = null;
        NativeImage restoredFrame = null;

        double shadedWorldMse;
        double shadedDeterminismMse;
        double shadowFaultControlMse;
        double fallbackUnsupportedMse;
        double restoredVanillaMse;
        long gpuFrames;
        long gpuShadows;
        long gpuComposites;
        long gpuFinals;
        int liveCandidates;
        int liveCasters;
        int gpuFaultsPassed = 0;

        try {
            Path livePackZip = tempDir.resolve("anvil-live-multipass.zip");
            writeZip(livePackZip, buildLiveMultiPassPackFiles());

            Path unsupportedZip = tempDir.resolve("anvil-unsupported-geom.zip");
            writeZip(unsupportedZip, buildUnsupportedGeometryPackFiles());

            AnvilShaderPipelineRenderer.resetGpuCounters();
            AnvilShadowCullBridge.resetStats();

            PipelineStatus activatedStatus = context.computeOnClient(mc -> AnvilShaderPipelineController.activatePack(livePackZip));
            if (activatedStatus != PipelineStatus.ACTIVE_PACK || AnvilShaderPipelineController.activePack() == null) {
                throw new AssertionError(
                    "Expected ACTIVE_PACK for live multi-pass shaderpack, got " + activatedStatus
                        + " reason=" + AnvilShaderPipelineController.fallbackReason()
                );
            }

            context.waitTicks(3);
            shadedFrame1 = context.captureScreenshot("shader-live-shaded-1");
            context.waitTicks(2);
            shadedFrame2 = context.captureScreenshot("shader-live-shaded-2");

            if (AnvilShaderPipelineController.status() != PipelineStatus.ACTIVE_PACK) {
                throw new AssertionError(
                    "Shader pipeline fell back during live frame execution: " + AnvilShaderPipelineController.fallbackReason()
                );
            }

            NativeImage vanillaRef = context.vanillaReferenceScreenshot();
            shadedWorldMse = ScreenshotParityValidator.computeMse(vanillaRef, shadedFrame1);
            if (!(shadedWorldMse > 25.0)) {
                throw new AssertionError(
                    "Expected live shaded frame MSE > 25.0 vs Vanilla on " + context.requestedBackend()
                        + ", got " + shadedWorldMse
                );
            }
            assertUprightNonBlackShadedFrame(vanillaRef, shadedFrame1, context.requestedBackend());

            shadedDeterminismMse = ScreenshotParityValidator.assertExactParity(
                shadedFrame1,
                shadedFrame2,
                "shader-shaded-determinism-" + context.requestedBackend()
            ).mse();

            liveCandidates = AnvilShaderPipelineRenderer.lastFrameShadowCandidates();
            liveCasters = AnvilShaderPipelineRenderer.lastFrameShadowCasters();
            gpuFrames = AnvilShaderPipelineRenderer.shadedFramesRendered();
            gpuShadows = AnvilShaderPipelineRenderer.shadowPassesExecuted();
            gpuComposites = AnvilShaderPipelineRenderer.compositePassesExecuted();
            gpuFinals = AnvilShaderPipelineRenderer.finalPassesExecuted();

            if (AnvilShadowCullBridge.totalCandidatesTested() <= 0L
                || AnvilShadowCullBridge.totalCastersEmitted() <= 0L
                || liveCandidates <= 0
                || liveCasters <= 0) {
                throw new AssertionError(
                    "Expected live production shadow cascade culling counters > 0: totalTested="
                        + AnvilShadowCullBridge.totalCandidatesTested()
                        + " totalEmitted=" + AnvilShadowCullBridge.totalCastersEmitted()
                        + " lastCandidates=" + liveCandidates
                        + " lastCasters=" + liveCasters
                );
            }
            if (gpuFrames <= 0L || gpuShadows <= 0L || gpuComposites <= 0L || gpuFinals <= 0L) {
                throw new AssertionError(
                    "Expected live GPU pass counters > 0: frames=" + gpuFrames
                        + " shadow=" + gpuShadows
                        + " composite=" + gpuComposites
                        + " final=" + gpuFinals
                );
            }

            AnvilShaderPipelineController.setShadowFaultMode(ShaderLayouts.ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS);
            context.waitTicks(2);
            unshadowedFrame = context.captureScreenshot("shader-live-shadow-fault");
            if (AnvilShaderPipelineRenderer.lastFrameShadowCasters() != 0) {
                throw new AssertionError(
                    "Expected 0 surviving shadow casters under ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS, got "
                        + AnvilShaderPipelineRenderer.lastFrameShadowCasters()
                );
            }
            shadowFaultControlMse = ScreenshotParityValidator.computeMse(shadedFrame1, unshadowedFrame);
            if (!(shadowFaultControlMse > 1.0)) {
                throw new AssertionError(
                    "Expected live shadow fault control MSE > 1.0 on " + context.requestedBackend()
                        + ", got " + shadowFaultControlMse
                );
            }
            gpuFaultsPassed++;
            AnvilShaderPipelineController.setShadowFaultMode(ShaderLayouts.ANVIL_SHADER_FAULT_NONE);

            PipelineStatus fallbackStatus = context.computeOnClient(mc -> AnvilShaderPipelineController.activatePack(unsupportedZip));
            if (fallbackStatus != PipelineStatus.FALLBACK_UNSUPPORTED
                || AnvilShaderPipelineController.activePack() != null
                || AnvilShaderPipelineController.fallbackReason().isEmpty()) {
                throw new AssertionError("Expected FALLBACK_UNSUPPORTED on geometry shaderpack, got " + fallbackStatus);
            }
            context.waitTicks(2);
            fallbackFrame = context.captureScreenshot("shader-fallback-unsupported");
            fallbackUnsupportedMse = ScreenshotParityValidator.assertExactParity(
                vanillaRef,
                fallbackFrame,
                "shader-fallback-unsupported-" + context.requestedBackend()
            ).mse();
            gpuFaultsPassed++;
        } finally {
            context.runOnClient(mc -> {
                AnvilShaderPipelineController.setShadowFaultMode(ShaderLayouts.ANVIL_SHADER_FAULT_NONE);
                AnvilShaderPipelineController.deactivatePack();
            });
            closeIfOpen(shadedFrame1);
            closeIfOpen(shadedFrame2);
            closeIfOpen(unshadowedFrame);
            closeIfOpen(fallbackFrame);
            deleteDirectoryQuietly(tempDir);
        }

        try {
            context.waitTicks(2);
            restoredFrame = context.captureScreenshot("shader-restored-vanilla");
            restoredVanillaMse = ScreenshotParityValidator.assertExactParity(
                context.vanillaReferenceScreenshot(),
                restoredFrame,
                "shader-restored-vanilla-" + context.requestedBackend()
            ).mse();
        } finally {
            closeIfOpen(restoredFrame);
        }

        return new LiveGpuRenderMetrics(
            shadedWorldMse,
            shadedDeterminismMse,
            shadowFaultControlMse,
            fallbackUnsupportedMse,
            restoredVanillaMse,
            gpuFrames,
            gpuShadows,
            gpuComposites,
            gpuFinals,
            liveCandidates,
            liveCasters,
            gpuFaultsPassed
        );
    }

    private static void assertUprightNonBlackShadedFrame(
        NativeImage vanillaRef,
        NativeImage img,
        String backend
    ) {
        int w = img.getWidth();
        int h = img.getHeight();

        double topWallRedSum = 0.0;
        double topWallBlueSum = 0.0;
        double topLumaSum = 0.0;
        int topCount = 0;
        int wallX0 = (w * 2) / 5;
        int wallX1 = (w * 3) / 5;
        int topYEnd = Math.min(h / 5, 64);
        for (int y = 8; y < topYEnd; y++) {
            for (int x = wallX0; x < wallX1; x++) {
                int argb = img.getPixel(x, y);
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                topWallRedSum += r;
                topWallBlueSum += b;
                topLumaSum += 0.2126 * r + 0.7152 * g + 0.0722 * b;
                topCount++;
            }
        }

        double botFloorRedSum = 0.0;
        double botFloorBlueSum = 0.0;
        double botLumaSum = 0.0;
        int botCount = 0;
        int botYStart = Math.max(h - 64, (h * 4) / 5);
        for (int y = botYStart; y < h - 8; y++) {
            for (int x = wallX0; x < wallX1; x++) {
                int argb = img.getPixel(x, y);
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                botFloorRedSum += r;
                botFloorBlueSum += b;
                botLumaSum += 0.2126 * r + 0.7152 * g + 0.0722 * b;
                botCount++;
            }
        }

        double uprightEdgeDot = 0.0;
        double flippedEdgeDot = 0.0;
        for (int y = 16; y < h - 16; y += 2) {
            int fy = h - 1 - y;
            for (int x = 16; x < w - 16; x += 2) {
                int v0 = lumaInt(vanillaRef.getPixel(x, y));
                int vDx = lumaInt(vanillaRef.getPixel(x + 1, y)) - v0;
                int vDy = lumaInt(vanillaRef.getPixel(x, y + 1)) - v0;

                int vf0 = lumaInt(vanillaRef.getPixel(x, fy));
                int vfDx = lumaInt(vanillaRef.getPixel(x + 1, fy)) - vf0;
                int vfDy = lumaInt(vanillaRef.getPixel(x, fy - 1)) - vf0;

                int s0 = lumaInt(img.getPixel(x, y));
                int sDx = lumaInt(img.getPixel(x + 1, y)) - s0;
                int sDy = lumaInt(img.getPixel(x, y + 1)) - s0;

                uprightEdgeDot += (double) vDx * sDx + (double) vDy * sDy;
                flippedEdgeDot += (double) vfDx * sDx + (double) vfDy * sDy;
            }
        }

        double topMeanLuma = topLumaSum / Math.max(1, topCount);
        double topWallRed = topWallRedSum / Math.max(1, topCount);
        double topWallBlue = topWallBlueSum / Math.max(1, topCount);
        double botMeanLuma = botLumaSum / Math.max(1, botCount);
        double botFloorRed = botFloorRedSum / Math.max(1, botCount);
        double botFloorBlue = botFloorBlueSum / Math.max(1, botCount);

        if (!(topMeanLuma > 30.0)
            || !(botMeanLuma > 60.0)
            || !(topWallBlue > topWallRed + 15.0)
            || !(botFloorRed > botFloorBlue + 25.0)
            || !(uprightEdgeDot > 1_000_000.0)
            || !(uprightEdgeDot > Math.max(0.0, flippedEdgeDot) * 4.0)) {
            throw new AssertionError(
                "Shaded frame failed upright directional-shadow verification on " + backend
                    + ": topLuma=" + topMeanLuma
                    + " wallRB=(" + topWallRed + "," + topWallBlue + ")"
                    + " botLuma=" + botMeanLuma
                    + " floorRB=(" + botFloorRed + "," + botFloorBlue + ")"
                    + " uprightDot=" + uprightEdgeDot
                    + " flippedDot=" + flippedEdgeDot
            );
        }
    }

    private static int lumaInt(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return (r * 54 + g * 183 + b * 19) >> 8;
    }

    private static Map<String, byte[]> buildLiveMultiPassPackFiles() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(
            "shaders/shaders.properties",
            String.join(
                "\n",
                "shadowMapResolution=1024",
                "shadowDistance=128.0",
                "sunPathRotation=-35.0",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/lib/shadow_eval.glsl",
            String.join(
                "\n",
                "uniform sampler2DShadow shadowtex0;",
                "float evalDirectionalShadow(vec3 shadowCoord) {",
                "    float center = shadow2D(shadowtex0, shadowCoord).r;",
                "    float dx = 1.0 / 1024.0;",
                "    float tapX = shadow2D(shadowtex0, shadowCoord + vec3(dx, 0.0, 0.0)).r;",
                "    float tapY = shadow2D(shadowtex0, shadowCoord + vec3(0.0, dx, 0.0)).r;",
                "    return (center * 0.5 + tapX * 0.25 + tapY * 0.25);",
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
                "#include \"/lib/shadow_eval.glsl\"",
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
                "varying vec2 texcoord;",
                "void main() {",
                "    texcoord = gl_MultiTexCoord0.xy;",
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
                "#include \"/lib/shadow_eval.glsl\"",
                "uniform sampler2D colortex0;",
                "uniform sampler2D depthtex0;",
                "uniform vec3 sunPosition;",
                "uniform vec3 skyColor;",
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
                "    vec4 base = texture2D(colortex0, texcoord);",
                "    float depth = texture2D(depthtex0, texcoord).r;",
                "    float isTerrain = depth > 0.00001 ? 1.0 : 0.0;",
                "    vec4 clip = vec4(texcoord * 2.0 - 1.0, depth, 1.0);",
                "    vec4 viewH = anvil_GbufferProjectionInverse * clip;",
                "    vec3 viewPos = viewH.xyz / max(abs(viewH.w), 1e-6);",
                "    vec3 relWorld = (anvil_GbufferModelViewInverse * vec4(viewPos, 1.0)).xyz;",
                "    vec4 shadowClip = shadowProjection * (shadowModelView * vec4(relWorld, 1.0));",
                "    vec3 shadowCoord = vec3(shadowClip.xy * 0.5 + 0.5, shadowClip.z);",
                "    float inMap = (shadowCoord.x >= 0.002 && shadowCoord.x <= 0.998 && shadowCoord.y >= 0.002 && shadowCoord.y <= 0.998) ? 1.0 : 0.0;",
                "    float sunVis = mix(1.0, evalDirectionalShadow(shadowCoord), inMap * isTerrain);",
                "    vec3 sunDirView = normalize(sunPosition + vec3(0.0, 0.001, 0.0));",
                "    float skyWarmth = clamp(sunDirView.y * 0.05, 0.0, 0.08) * (1.0 - rainStrength * 0.5);",
                "    float aspectGuard = clamp((viewWidth / max(viewHeight, 1.0)) * (far - near) * 0.0001, 0.0, 0.02);",
                "    vec3 warmSun = vec3(1.34, 1.15, 0.82) + vec3(skyWarmth + aspectGuard * 0.1, skyWarmth * 0.5, 0.0);",
                "    vec3 coolShadow = vec3(0.42, 0.55, 0.86);",
                "    vec3 terrainRgb = base.rgb * mix(coolShadow, warmSun, sunVis);",
                "    vec3 skyRgb = mix(base.rgb * vec3(0.92, 0.97, 1.08), skyColor, 0.12);",
                "    vec3 outRgb = clamp(mix(skyRgb, terrainRgb, isTerrain), 0.0, 1.0);",
                "    gl_FragData[0] = vec4(outRgb, 1.0);",
                "    gl_FragData[1] = vec4(sunVis, isTerrain, clamp(depth, 0.0, 1.0), 1.0);",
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
                "uniform sampler2D colortex0;",
                "uniform sampler2D colortex1;",
                "uniform float exposure;",
                "varying vec2 texcoord;",
                "void main() {",
                "    vec3 lit = texture2D(colortex0, texcoord).rgb * max(exposure, 1.0);",
                "    vec4 meta = texture2D(colortex1, texcoord);",
                "    vec3 mapped = (lit * (1.0 + lit * 0.18)) / (1.0 + lit * 0.22);",
                "    vec3 rim = vec3(0.03, 0.025, 0.01) * (meta.x * meta.y);",
                "    gl_FragColor = vec4(clamp(mapped + rim, 0.0, 1.0), 1.0);",
                "}",
                ""
            ).getBytes(StandardCharsets.UTF_8)
        );
        return files;
    }

    private static Map<String, byte[]> buildUnsupportedGeometryPackFiles() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(
            "shaders/composite.vsh",
            "#version 120\nvoid main() { gl_Position = ftransform(); }\n".getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/composite.gsh",
            "#version 150\n#extension GL_EXT_geometry_shader : require\nvoid main() { EmitVertex(); EndPrimitive(); }\n"
                .getBytes(StandardCharsets.UTF_8)
        );
        files.put(
            "shaders/composite.fsh",
            "#version 120\nvoid main() { gl_FragColor = vec4(1.0, 0.0, 1.0, 1.0); }\n".getBytes(StandardCharsets.UTF_8)
        );
        return files;
    }

    private static void writeZip(Path targetZip, Map<String, byte[]> entries) throws IOException {
        if (targetZip.getParent() != null) {
            Files.createDirectories(targetZip.getParent());
        }
        try (OutputStream os = Files.newOutputStream(targetZip);
             ZipOutputStream zos = new ZipOutputStream(os)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
    }

    private static void closeIfOpen(NativeImage img) {
        if (img != null && !img.isClosed()) {
            img.close();
        }
    }

    private static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private record LiveVerificationOutcome(
        int spvModulesCompiled,
        int faultControlsPassed,
        ShadowCorpus shadowCorpus
    ) {}

    private record LiveGpuRenderMetrics(
        double shadedWorldMse,
        double shadedDeterminismMse,
        double shadowFaultControlMse,
        double fallbackUnsupportedMse,
        double restoredVanillaMse,
        long gpuShadedFrames,
        long gpuShadowPasses,
        long gpuCompositePasses,
        long gpuFinalPasses,
        int liveShadowCandidates,
        int liveShadowCasters,
        int gpuFaultControlsPassed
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
                AnvilCompiledShaderpack compiled = AnvilShaderpackLoader.compileSourceV4WithApi(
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
                    AnvilShaderProgramLayoutV4Snapshot lv4 = st.layoutV4();
                    if (lv4 != null) {
                        hash = mixHash(hash, lv4.packUboTotalBytes());
                        hash = mixHash(hash, lv4.uniformVarCount());
                        hash = mixHash(hash, lv4.sampledColortexMask());
                        hash = mixHash(hash, lv4.sampledDepthtexMask());
                        hash = mixHash(hash, lv4.sampledShadowtexMask());
                        hash = mixHash(hash, lv4.unsupportedFeatureFlags());
                        for (ReflectedUniformVar uv : lv4.uniforms()) {
                            hash = mixHash(hash, uv.name().hashCode());
                            hash = mixHash(hash, uv.std140Offset());
                            hash = mixHash(hash, uv.std140Size());
                        }
                    }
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
                "uniform sampler2D colortex0;",
                "uniform sampler2D depthtex0;",
                "uniform float exposure;",
                "uniform mat4 shadowModelView;",
                "uniform mat4 shadowProjection;",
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
                "    vec4 baseSample = texture2D(texture, texcoord) * vColor + texture2D(colortex0, texcoord) * 0.0;",
                "    vec4 lmSample = texture2DLod(lightmap, lmcoord, 0.0) + texture2D(depthtex0, texcoord).rrrr * 0.0;",
                "    vec4 sm = shadowProjection * (shadowModelView * vec4(texcoord, 0.5, 1.0));",
                "    vec3 lit = anvilShadeSurface(baseSample.rgb * lmSample.rgb, normalize(vNormal), vec3(texcoord + sm.xy * 0.0, 0.5));",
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
