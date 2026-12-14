package dev.itsuki.anvil.harness.client.culling;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.itsuki.anvil.client.culling.AnvilFastQuitManager;
import dev.itsuki.anvil.client.culling.AnvilLevelExtractorCullAccess;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.util.DirectoryLock;
import dev.itsuki.anvil.client.culling.CullingLayouts;
import dev.itsuki.anvil.client.culling.CullingNative;
import dev.itsuki.anvil.client.culling.CullingStatsSnapshot;
import dev.itsuki.anvil.harness.client.ClientSliceSuite;
import dev.itsuki.anvil.harness.client.DeterministicClientScene;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator.ParityMetrics;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Locale;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.phase.FeatureRenderPhase;
import net.minecraft.client.renderer.feature.phase.SimpleFeatureRenderPhase;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CullingClientHarnessSuite implements ClientSliceSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("CullingClientHarnessSuite");
    private static final int WARMUP_PAIRS = 3;
    private static final int MEASURED_PAIRS = 7;
    private static final int FRAME_PASSES_PER_SAMPLE = 200;
    private static final double WALL_FRONT_Z = 21.0D;
    private static final FeatureRenderPhase.Output NOOP_PHASE_OUTPUT = (node, translucent) -> {};

    private record ExtractionDigest(
        int totalEntities,
        int foregroundEntities,
        int behindWallEntities,
        int totalBlockEntities,
        int foregroundBlockEntities,
        int behindWallBlockEntities,
        long foregroundChecksum
    ) {}

    private record TimedPassResult(
        double elapsedMs,
        long foregroundChecksum,
        long submittedObjects,
        CullingStatsSnapshot statsDelta
    ) {}

    private static void verifyLiveDirectoryLockMixin() throws IOException {
        Path tempWorldDir = Files.createTempDirectory("anvil-live-dirlock");
        AtomicBoolean done = new AtomicBoolean(false);
        DirectoryLock heldLock = DirectoryLock.create(tempWorldDir);
        try {
            AnvilFastQuitManager.global().registerSavingTask(tempWorldDir, done::get, () -> {
                try {
                    heldLock.close();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                done.set(true);
            });
            if (DirectoryLock.isLocked(tempWorldDir)) {
                throw new AssertionError("Expected DirectoryLockMixin to report false while AnvilFastQuitManager is saving");
            }
            AnvilFastQuitManager.global().awaitAll();
            if (!done.get() || DirectoryLock.isLocked(tempWorldDir)) {
                throw new AssertionError("Expected DirectoryLock to be unlocked after AnvilFastQuitManager.awaitAll()");
            }
        } finally {
            AnvilFastQuitManager.global().awaitAll();
            if (!done.get()) {
                heldLock.close();
            }
            Files.deleteIfExists(tempWorldDir.resolve("session.lock"));
            Files.deleteIfExists(tempWorldDir);
        }
    }

    @Override
    public String sliceName() {
        return "culling";
    }

    @Override
    public AnvilModuleId moduleId() {
        return AnvilModuleId.CLIENT_CULLING;
    }

    @Override
    public void verifyAndBenchmark(Context context) throws Exception {
        ModuleRegistry registry = ModuleRegistry.global();
        NativeImage fallbackImg = null;
        NativeImage nativeImg = null;
        NativeImage faultImg = null;
        NativeImage restoredImg = null;

        try {
            CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_NONE);
            registry.setForceFallbackOverride(false);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, true);
            ensureSectionsCompiledAndReady(context);

            context.waitTicks(2);
            fallbackImg = context.captureScreenshot("culling-fallback-java");

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, false);
            CullingNative.resetAccumulatedStats();
            context.waitTicks(2);
            nativeImg = context.captureScreenshot("culling-active-native");
            CullingStatsSnapshot liveFrameStats = CullingNative.snapshotAccumulatedStats();

            ParityMetrics activeParity = ScreenshotParityValidator.assertExactParity(
                fallbackImg,
                nativeImg,
                "culling-active-vs-fallback-" + context.requestedBackend()
            );
            context.assertScreenshotEquals(fallbackImg);

            if (liveFrameStats.occlusionCulled() < 64L) {
                throw new AssertionError(
                    "Expected live frame occlusionCulled >= 64 behind solid stone wall, got " + liveFrameStats
                );
            }
            if (liveFrameStats.ddaRaysCast() <= 0L || liveFrameStats.candidatesTested() <= 0L) {
                throw new AssertionError(
                    "Expected positive live DDA rays and candidates tested, got " + liveFrameStats
                );
            }

            CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_FORCE_OCCLUDED);
            context.waitTicks(2);
            faultImg = context.captureScreenshot("culling-fault-force-occluded");
            ParityMetrics faultVisualMetrics = ScreenshotParityValidator.assertVisualDifference(
                fallbackImg,
                faultImg,
                "culling-force-occluded-" + context.requestedBackend()
            );

            CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_NONE);
            context.waitTicks(2);
            restoredImg = context.captureScreenshot("culling-restored-native");
            ScreenshotParityValidator.assertExactParity(
                fallbackImg,
                restoredImg,
                "culling-restored-" + context.requestedBackend()
            );

            DeterministicClientScene.SceneInfo scene = context.scene();
            int expectedFgEntities = scene.foregroundArmorStandIds().size();
            int expectedOccEntities = scene.occludedArmorStandIds().size();
            int expectedFgBlockEntities = scene.foregroundChestPositions().size() + scene.foregroundSignPositions().size();
            int expectedOccBlockEntities = scene.occludedChestPositions().size();

            ExtractionDigest fallbackDigest = context.computeOnClient(mc -> {
                registry.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, true);
                return runSingleExtractionDigest(mc);
            });
            ExtractionDigest nativeDigest = context.computeOnClient(mc -> {
                registry.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, false);
                CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_NONE);
                return runSingleExtractionDigest(mc);
            });
            ExtractionDigest invertFaultDigest = context.computeOnClient(mc -> {
                registry.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, false);
                CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_INVERT_FRUSTUM);
                try {
                    return runSingleExtractionDigest(mc);
                } finally {
                    CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_NONE);
                }
            });

            if (fallbackDigest.foregroundEntities() != expectedFgEntities
                || fallbackDigest.behindWallEntities() < expectedOccEntities
                || fallbackDigest.foregroundBlockEntities() != expectedFgBlockEntities
                || fallbackDigest.behindWallBlockEntities() < expectedOccBlockEntities) {
                throw new AssertionError("Unexpected FALLBACK_JAVA scene extraction counts: " + fallbackDigest);
            }
            if (nativeDigest.foregroundEntities() != expectedFgEntities
                || nativeDigest.behindWallEntities() != 0
                || nativeDigest.foregroundBlockEntities() != expectedFgBlockEntities
                || nativeDigest.behindWallBlockEntities() != 0) {
                throw new AssertionError("Unexpected ACTIVE_NATIVE scene extraction counts: " + nativeDigest);
            }
            if (fallbackDigest.foregroundChecksum() != nativeDigest.foregroundChecksum()) {
                throw new AssertionError(
                    "Foreground extraction checksum mismatch between FALLBACK_JAVA and ACTIVE_NATIVE: "
                        + fallbackDigest.foregroundChecksum() + " vs " + nativeDigest.foregroundChecksum()
                );
            }
            if (invertFaultDigest.foregroundEntities() != 0 || invertFaultDigest.foregroundBlockEntities() != 0) {
                throw new AssertionError(
                    "Expected ANVIL_CULL_FAULT_INVERT_FRUSTUM to cull in-frustum foreground cohort, got " + invertFaultDigest
                );
            }

            verifyLiveDirectoryLockMixin();

            double[] fallbackSamples = new double[MEASURED_PAIRS];
            double[] nativeSamples = new double[MEASURED_PAIRS];
            double[] fallbackExtractOnlySamples = new double[MEASURED_PAIRS];
            double[] nativeExtractOnlySamples = new double[MEASURED_PAIRS];
            CullingStatsSnapshot measuredNativeStats = CullingStatsSnapshot.ZERO;
            long measuredFallbackSubmitted = 0L;
            long measuredNativeSubmitted = 0L;
            boolean checksumMatched = true;
            int errorCount = 0;

            for (int pair = 0; pair < WARMUP_PAIRS + MEASURED_PAIRS; pair++) {
                boolean reverse = (pair & 1) == 1;
                TimedPassResult fbRes;
                TimedPassResult natRes;
                TimedPassResult fbExtOnly;
                TimedPassResult natExtOnly;
                if (!reverse) {
                    fbRes = runTimedRenderPipelineSample(context, registry, true, true);
                    natRes = runTimedRenderPipelineSample(context, registry, false, true);
                    fbExtOnly = runTimedRenderPipelineSample(context, registry, true, false);
                    natExtOnly = runTimedRenderPipelineSample(context, registry, false, false);
                } else {
                    natRes = runTimedRenderPipelineSample(context, registry, false, true);
                    fbRes = runTimedRenderPipelineSample(context, registry, true, true);
                    natExtOnly = runTimedRenderPipelineSample(context, registry, false, false);
                    fbExtOnly = runTimedRenderPipelineSample(context, registry, true, false);
                }
                if (fbRes.foregroundChecksum() != natRes.foregroundChecksum()
                    || fbExtOnly.foregroundChecksum() != natExtOnly.foregroundChecksum()) {
                    checksumMatched = false;
                    errorCount++;
                }
                if (pair >= WARMUP_PAIRS) {
                    int idx = pair - WARMUP_PAIRS;
                    fallbackSamples[idx] = fbRes.elapsedMs();
                    nativeSamples[idx] = natRes.elapsedMs();
                    fallbackExtractOnlySamples[idx] = fbExtOnly.elapsedMs();
                    nativeExtractOnlySamples[idx] = natExtOnly.elapsedMs();
                    measuredNativeStats = measuredNativeStats.plus(natRes.statsDelta());
                    measuredFallbackSubmitted += fbRes.submittedObjects();
                    measuredNativeSubmitted += natRes.submittedObjects();
                }
            }

            if (!checksumMatched || errorCount != 0) {
                throw new AssertionError("Benchmark checksum mismatch across alternating pairs (errors=" + errorCount + ")");
            }
            long expectedTotalOccluded = (long) (expectedOccEntities + expectedOccBlockEntities)
                * FRAME_PASSES_PER_SAMPLE * MEASURED_PAIRS;
            if (measuredNativeStats.occlusionCulled() < expectedTotalOccluded) {
                throw new AssertionError("Measured native occlusion count below expected behind-wall work: " + measuredNativeStats);
            }
            if (measuredFallbackSubmitted - measuredNativeSubmitted < expectedTotalOccluded) {
                throw new AssertionError(
                    "Expected submitted object reduction >= " + expectedTotalOccluded
                        + ", got fallback=" + measuredFallbackSubmitted + " native=" + measuredNativeSubmitted
                );
            }

            double fbMedian = median(fallbackSamples);
            double natMedian = median(nativeSamples);
            double fbMin = min(fallbackSamples);
            double fbMax = max(fallbackSamples);
            double natMin = min(nativeSamples);
            double natMax = max(nativeSamples);
            double ratio = natMedian > 0.0D ? round4(fbMedian / natMedian) : 1.0D;

            double fbExtMedian = median(fallbackExtractOnlySamples);
            double natExtMedian = median(nativeExtractOnlySamples);
            double extRatio = natExtMedian > 0.0D ? round4(fbExtMedian / natExtMedian) : 1.0D;

            Path outPath = context.reportPath("culling");
            if (outPath.getParent() != null) {
                Files.createDirectories(outPath.getParent());
            }

            String json = "{\n"
                + "  \"slice\": \"culling\",\n"
                + "  \"module\": \"client_culling\",\n"
                + "  \"loader\": \"fabric\",\n"
                + "  \"backend\": \"" + escapeJson(context.requestedBackend()) + "\",\n"
                + "  \"active_backend\": \"" + escapeJson(context.activeBackendName()) + "\",\n"
                + "  \"device_name\": \"" + escapeJson(context.deviceName()) + "\",\n"
                + "  \"driver_info\": \"" + escapeJson(context.driverInfo()) + "\",\n"
                + "  \"error_count\": " + errorCount + ",\n"
                + "  \"checksum_matched\": " + checksumMatched + ",\n"
                + "  \"screenshot_width\": " + activeParity.width() + ",\n"
                + "  \"screenshot_height\": " + activeParity.height() + ",\n"
                + "  \"screenshot_mse\": " + formatDouble(activeParity.mse()) + ",\n"
                + "  \"negative_control_mse\": " + formatDouble(faultVisualMetrics.mse()) + ",\n"
                + "  \"fault_controls_passed\": 2,\n"
                + "  \"measured_pairs\": " + MEASURED_PAIRS + ",\n"
                + "  \"passes_per_sample\": " + FRAME_PASSES_PER_SAMPLE + ",\n"
                + "  \"limiter\": \"single-core render-thread foreground model submission and state extraction for the 16 unoccluded objects plus 9-ray voxel DDA verification across 80 occluded behind-wall objects\",\n"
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
                + "  \"extract_only_ms\": {\n"
                + "    \"fallback_java_median\": " + formatDouble(round4(fbExtMedian)) + ",\n"
                + "    \"active_native_median\": " + formatDouble(round4(natExtMedian)) + ",\n"
                + "    \"speedup_ratio\": " + formatDouble(extRatio) + "\n"
                + "  },\n"
                + "  \"work_counters\": {\n"
                + "    \"pixels_verified\": " + activeParity.totalPixels() + ",\n"
                + "    \"live_frame_occlusion_culled\": " + liveFrameStats.occlusionCulled() + ",\n"
                + "    \"batches_executed\": " + measuredNativeStats.batchesExecuted() + ",\n"
                + "    \"candidates_tested\": " + measuredNativeStats.candidatesTested() + ",\n"
                + "    \"frustum_passed\": " + measuredNativeStats.frustumPassed() + ",\n"
                + "    \"occlusion_culled\": " + measuredNativeStats.occlusionCulled() + ",\n"
                + "    \"dda_rays_cast\": " + measuredNativeStats.ddaRaysCast() + ",\n"
                + "    \"simd_vectors_evaluated\": " + measuredNativeStats.simdVectorsEvaluated() + ",\n"
                + "    \"fallback_objects_submitted\": " + measuredFallbackSubmitted + ",\n"
                + "    \"native_objects_submitted\": " + measuredNativeSubmitted + ",\n"
                + "    \"foreground_entities_verified\": " + nativeDigest.foregroundEntities() + ",\n"
                + "    \"foreground_block_entities_verified\": " + nativeDigest.foregroundBlockEntities() + "\n"
                + "  }\n"
                + "}\n";

            writeAtomically(outPath, json);
            LOGGER.info(
                "Completed Slice B CLIENT_CULLING verification on backend={} (mse={}, faultMse={}, liveOccluded={}, extractSubmit={} ms -> {} ms [{}x], extractOnly={} ms -> {} ms [{}x])",
                context.requestedBackend(),
                formatDouble(activeParity.mse()),
                formatDouble(faultVisualMetrics.mse()),
                liveFrameStats.occlusionCulled(),
                formatDouble(round4(fbMedian)),
                formatDouble(round4(natMedian)),
                formatDouble(ratio),
                formatDouble(round4(fbExtMedian)),
                formatDouble(round4(natExtMedian)),
                formatDouble(extRatio)
            );
        } finally {
            CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_NONE);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, false);
            registry.setForceFallbackOverride(false);
            closeQuietly(restoredImg);
            closeQuietly(faultImg);
            closeQuietly(nativeImg);
            closeQuietly(fallbackImg);
        }
    }

    private static void ensureSectionsCompiledAndReady(Context context) throws Exception {
        context.runOnClient(mc -> {
            DeterministicClientScene.configureClientOptions(mc);
            mc.levelExtractor.allChanged();
        });
        context.syncPackets();
        context.waitTicks(2);
        context.waitForClient(mc -> mc.levelRenderer.sectionRenderDispatcher().isQueueEmpty()
            && mc.levelRenderer.hasRenderedAllSections()
            && mc.levelExtractor.countRenderedSections() > 0);
        context.waitTicks(4);
    }

    private static ExtractionDigest runSingleExtractionDigest(Minecraft mc) {
        AnvilLevelExtractorCullAccess access = (AnvilLevelExtractorCullAccess) mc.levelExtractor;
        Camera camera = mc.gameRenderer.mainCamera();
        Frustum frustum = camera.getCullFrustum();
        DeltaTracker deltaTracker = mc.getDeltaTracker();
        float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);
        LevelRenderState state = new LevelRenderState();
        access.anvil$extractEntitiesAndBlockEntities(camera, frustum, deltaTracker, partialTick, state);

        int fgEnt = 0;
        int occEnt = 0;
        long hash = 0xCBF29CE484222325L;

        for (EntityRenderState ers : state.entityRenderStates) {
            if (ers.z < WALL_FRONT_Z) {
                fgEnt++;
                hash = mixLong(hash, Double.doubleToRawLongBits(ers.x));
                hash = mixLong(hash, Double.doubleToRawLongBits(ers.y));
                hash = mixLong(hash, Double.doubleToRawLongBits(ers.z));
            } else {
                occEnt++;
            }
        }

        int fgBe = 0;
        int occBe = 0;
        for (BlockEntityRenderState bers : state.blockEntityRenderStates) {
            if (bers.blockPos != null && bers.blockPos.getZ() < 21) {
                fgBe++;
                hash = mixLong(hash, bers.blockPos.asLong());
            } else {
                occBe++;
            }
        }

        return new ExtractionDigest(
            state.entityRenderStates.size(),
            fgEnt,
            occEnt,
            state.blockEntityRenderStates.size(),
            fgBe,
            occBe,
            hash
        );
    }

    private static void clearSubmitStorageInPlace(SubmitNodeStorage storage) {
        storage.drainPhases(phase -> {
            if (phase instanceof SimpleFeatureRenderPhase simple) {
                simple.clear();
            } else {
                phase.sortInto(NOOP_PHASE_OUTPUT);
            }
        });
    }

    private static TimedPassResult runTimedRenderPipelineSample(
        Context context,
        ModuleRegistry registry,
        boolean fallbackJava,
        boolean includeFeatureSubmit
    ) throws Exception {
        return context.computeOnClient(mc -> {
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, fallbackJava);
            CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_NONE);

            AnvilLevelExtractorCullAccess access = (AnvilLevelExtractorCullAccess) mc.levelExtractor;
            EntityRenderDispatcher entityDispatcher = mc.levelRenderer.entityRenderDispatcher();
            BlockEntityRenderDispatcher blockEntityDispatcher = mc.levelRenderer.blockEntityRenderDispatcher();
            Camera camera = mc.gameRenderer.mainCamera();
            Frustum frustum = camera.getCullFrustum();
            DeltaTracker deltaTracker = mc.getDeltaTracker();
            float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);
            double camX = camera.position().x();
            double camY = camera.position().y();
            double camZ = camera.position().z();

            LevelRenderState scratch = new LevelRenderState();
            CameraRenderState camState = scratch.cameraRenderState;
            camState.pos = camera.position();
            camState.blockPos = camera.blockPosition();
            camState.xRot = camera.xRot();
            camState.yRot = camera.yRot();
            camState.initialized = true;
            camState.cullFrustum = frustum;
            camState.orientation.set(camera.rotation());

            SubmitNodeStorage submitStorage = includeFeatureSubmit ? new SubmitNodeStorage() : null;
            PoseStack poseStack = includeFeatureSubmit ? new PoseStack() : null;

            CullingStatsSnapshot before = CullingNative.snapshotAccumulatedStats();
            long combinedFgHash = 0L;
            long submittedCount = 0L;

            long t0 = System.nanoTime();
            for (int i = 0; i < FRAME_PASSES_PER_SAMPLE; i++) {
                access.anvil$extractEntitiesAndBlockEntities(camera, frustum, deltaTracker, partialTick, scratch);
                long passHash = 0xCBF29CE484222325L;
                int entLen = scratch.entityRenderStates.size();
                for (int e = 0; e < entLen; e++) {
                    EntityRenderState ers = scratch.entityRenderStates.get(e);
                    if (ers.z < WALL_FRONT_Z) {
                        passHash = mixLong(passHash, Double.doubleToRawLongBits(ers.x));
                        passHash = mixLong(passHash, Double.doubleToRawLongBits(ers.y));
                        passHash = mixLong(passHash, Double.doubleToRawLongBits(ers.z));
                    }
                    if (includeFeatureSubmit) {
                        entityDispatcher.submit(
                            ers,
                            camState,
                            ers.x - camX,
                            ers.y - camY,
                            ers.z - camZ,
                            poseStack,
                            submitStorage
                        );
                    }
                }
                int beLen = scratch.blockEntityRenderStates.size();
                for (int b = 0; b < beLen; b++) {
                    BlockEntityRenderState bers = scratch.blockEntityRenderStates.get(b);
                    BlockPos pos = bers.blockPos;
                    if (pos != null && pos.getZ() < 21) {
                        passHash = mixLong(passHash, pos.asLong());
                    }
                    if (includeFeatureSubmit && pos != null) {
                        poseStack.pushPose();
                        poseStack.translate((double) pos.getX() - camX, (double) pos.getY() - camY, (double) pos.getZ() - camZ);
                        blockEntityDispatcher.submit(bers, poseStack, submitStorage, camState);
                        poseStack.popPose();
                    }
                }
                if (includeFeatureSubmit) {
                    submittedCount += (entLen + beLen);
                    clearSubmitStorageInPlace(submitStorage);
                }
                combinedFgHash ^= passHash;
            }
            long elapsedNs = System.nanoTime() - t0;
            CullingStatsSnapshot after = CullingNative.snapshotAccumulatedStats();

            return new TimedPassResult(
                (double) elapsedNs / 1_000_000.0D,
                combinedFgHash,
                submittedCount,
                after.minus(before)
            );
        });
    }

    private static long mixLong(long h, long v) {
        long x = h ^ v;
        return x * 0x100000001B3L;
    }

    private static void closeQuietly(NativeImage img) {
        if (img != null && !img.isClosed()) {
            img.close();
        }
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
        return Math.round(v * 10_000.0D) / 10_000.0D;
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
