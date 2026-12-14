package dev.itsuki.anvil.harness.client.culling;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.itsuki.anvil.client.culling.AnimatedSpriteStatsSnapshot;
import dev.itsuki.anvil.client.culling.AnvilAnimatedSpriteTracker;
import dev.itsuki.anvil.client.culling.AnvilFastQuitManager;
import dev.itsuki.anvil.client.culling.AnvilLevelExtractorCullAccess;
import dev.itsuki.anvil.client.culling.AnvilSectionOcclusionGraphAccess;
import dev.itsuki.anvil.client.culling.CullingLayouts;
import dev.itsuki.anvil.client.culling.CullingNative;
import dev.itsuki.anvil.client.culling.CullingStatsSnapshot;
import dev.itsuki.anvil.client.culling.SectionGraphStatsSnapshot;
import dev.itsuki.anvil.harness.client.ClientSliceSuite;
import dev.itsuki.anvil.harness.client.DeterministicClientScene;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator.ParityMetrics;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.core.SectionPos;
import net.minecraft.client.renderer.state.level.ChunkLoadingRenderState;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.Octree;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.phase.FeatureRenderPhase;
import net.minecraft.client.renderer.feature.phase.SimpleFeatureRenderPhase;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.data.AtlasIds;
import net.minecraft.util.DirectoryLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CullingClientHarnessSuite implements ClientSliceSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("CullingClientHarnessSuite");
    private static final int WARMUP_PAIRS = 3;
    private static final int MEASURED_PAIRS = 7;
    private static final int FRAME_PASSES_PER_SAMPLE = 64;
    private static final double WALL_FRONT_Z = 21.0D;
    private static final FeatureRenderPhase.Output NOOP_PHASE_OUTPUT = (node, translucent) -> {};

    private record SectionOrderDigest(
        LongArrayList visibleNodes,
        LongArrayList nearbyNodes
    ) {}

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
        long combinedChecksum,
        long submittedObjects,
        CullingStatsSnapshot cullStatsDelta,
        SectionGraphStatsSnapshot graphStatsDelta,
        AnimatedSpriteStatsSnapshot spriteStatsDelta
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
        NativeImage sectionFaultImg = null;
        NativeImage sectionRestoredImg = null;
        NativeImage entityFaultImg = null;
        NativeImage restoredImg = null;

        try {
            CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_NONE);
            CullingNative.setOcclusionFaultMode(CullingLayouts.ANVIL_OCCLUSION_FAULT_NONE);
            registry.setForceFallbackOverride(false);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, true);
            ensureSectionsCompiledAndReady(context);

            context.waitTicks(2);
            fallbackImg = context.captureScreenshot("culling-fallback-java");
            SectionOrderDigest fallbackSectionOrder = context.computeOnClient(CullingClientHarnessSuite::snapshotLiveSectionOrder);

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, false);
            CullingNative.resetAccumulatedStats();
            CullingNative.resetAccumulatedSectionGraphStats();
            AnvilAnimatedSpriteTracker.resetAccumulatedStats();

            context.waitTicks(2);
            nativeImg = context.captureScreenshot("culling-active-native");
            CullingStatsSnapshot liveCullStats = CullingNative.snapshotAccumulatedStats();
            SectionGraphStatsSnapshot liveGraphStats = CullingNative.snapshotAccumulatedSectionGraphStats();
            AnimatedSpriteStatsSnapshot liveSpriteStats = AnvilAnimatedSpriteTracker.snapshotAccumulatedStats();
            SectionOrderDigest nativeSectionOrder = context.computeOnClient(CullingClientHarnessSuite::snapshotLiveSectionOrder);

            ParityMetrics activeParity = ScreenshotParityValidator.assertExactParity(
                fallbackImg,
                nativeImg,
                "culling-active-vs-fallback-" + context.requestedBackend()
            );
            context.assertScreenshotEquals(fallbackImg);

            if (!fallbackSectionOrder.visibleNodes().equals(nativeSectionOrder.visibleNodes())
                || !fallbackSectionOrder.nearbyNodes().equals(nativeSectionOrder.nearbyNodes())) {
                throw new AssertionError(
                    "SectionOcclusionGraph + Octree front-to-back order mismatch between FALLBACK_JAVA ("
                        + fallbackSectionOrder.visibleNodes().size() + " vis, " + fallbackSectionOrder.nearbyNodes().size()
                        + " near) and ACTIVE_NATIVE ("
                        + nativeSectionOrder.visibleNodes().size() + " vis, " + nativeSectionOrder.nearbyNodes().size() + " near)"
                );
            }
            if (liveGraphStats.traversalsExecuted() <= 0L
                || liveGraphStats.bfsNodesPopped() <= 0L
                || liveGraphStats.visibleSectionsEmitted() <= 0L) {
                throw new AssertionError("Expected positive live SectionGraphStats, got " + liveGraphStats);
            }
            if (liveCullStats.occlusionCulled() < 64L) {
                throw new AssertionError(
                    "Expected live frame occlusionCulled >= 64 behind solid stone wall, got " + liveCullStats
                );
            }
            if (liveCullStats.ddaRaysCast() <= 0L || liveCullStats.candidatesTested() <= 0L) {
                throw new AssertionError(
                    "Expected positive live DDA rays and candidates tested, got " + liveCullStats
                );
            }
            if (liveSpriteStats.spritesCulled() <= 0L || liveSpriteStats.spritesUploaded() <= 0L) {
                throw new AssertionError(
                    "Expected off-screen animated block sprites culled (spritesCulled > 0) while visible water uploads (spritesUploaded > 0), got "
                        + liveSpriteStats
                );
            }

            CullingNative.setOcclusionFaultMode(CullingLayouts.ANVIL_OCCLUSION_FAULT_CULL_ALL_SECTIONS);
            context.waitTicks(2);
            int culledVisibleSections = context.computeOnClient(mc -> mc.levelRenderer.visibleSections().size());
            if (culledVisibleSections != 0) {
                throw new AssertionError(
                    "Expected ANVIL_OCCLUSION_FAULT_CULL_ALL_SECTIONS to emit 0 visible sections, got " + culledVisibleSections
                );
            }
            sectionFaultImg = context.captureScreenshot("culling-fault-cull-all-sections");
            ParityMetrics sectionFaultMetrics = ScreenshotParityValidator.assertVisualDifference(
                fallbackImg,
                sectionFaultImg,
                "culling-cull-all-sections-" + context.requestedBackend()
            );

            CullingNative.setOcclusionFaultMode(CullingLayouts.ANVIL_OCCLUSION_FAULT_NONE);
            context.waitTicks(2);
            sectionRestoredImg = context.captureScreenshot("culling-restored-sections");
            ScreenshotParityValidator.assertExactParity(
                fallbackImg,
                sectionRestoredImg,
                "culling-restored-sections-" + context.requestedBackend()
            );

            CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_FORCE_OCCLUDED);
            context.waitTicks(2);
            entityFaultImg = context.captureScreenshot("culling-fault-force-occluded");
            ParityMetrics entityFaultMetrics = ScreenshotParityValidator.assertVisualDifference(
                fallbackImg,
                entityFaultImg,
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

            context.runOnClient(CullingClientHarnessSuite::verifyLiveSectionGraphFallbackLifecycle);
            context.runOnClient(CullingClientHarnessSuite::verifyLiveSectionGraphDebugGizmoSync);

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
            double[] fallbackCullOnlySamples = new double[MEASURED_PAIRS];
            double[] nativeCullOnlySamples = new double[MEASURED_PAIRS];
            CullingStatsSnapshot measuredCullStats = CullingStatsSnapshot.ZERO;
            SectionGraphStatsSnapshot measuredGraphStats = SectionGraphStatsSnapshot.ZERO;
            AnimatedSpriteStatsSnapshot measuredSpriteStats = AnimatedSpriteStatsSnapshot.ZERO;
            long measuredFallbackSubmitted = 0L;
            long measuredNativeSubmitted = 0L;
            boolean checksumMatched = true;
            int errorCount = 0;

            for (int pair = 0; pair < WARMUP_PAIRS + MEASURED_PAIRS; pair++) {
                boolean reverse = (pair & 1) == 1;
                TimedPassResult fbRes;
                TimedPassResult natRes;
                TimedPassResult fbCullOnly;
                TimedPassResult natCullOnly;
                if (!reverse) {
                    fbRes = runTimedCombinedPipelineSample(context, registry, true, true);
                    natRes = runTimedCombinedPipelineSample(context, registry, false, true);
                    fbCullOnly = runTimedCombinedPipelineSample(context, registry, true, false);
                    natCullOnly = runTimedCombinedPipelineSample(context, registry, false, false);
                } else {
                    natRes = runTimedCombinedPipelineSample(context, registry, false, true);
                    fbRes = runTimedCombinedPipelineSample(context, registry, true, true);
                    natCullOnly = runTimedCombinedPipelineSample(context, registry, false, false);
                    fbCullOnly = runTimedCombinedPipelineSample(context, registry, true, false);
                }
                if (fbRes.combinedChecksum() != natRes.combinedChecksum()
                    || fbCullOnly.combinedChecksum() != natCullOnly.combinedChecksum()) {
                    checksumMatched = false;
                    errorCount++;
                }
                if (pair >= WARMUP_PAIRS) {
                    int idx = pair - WARMUP_PAIRS;
                    fallbackSamples[idx] = fbRes.elapsedMs();
                    nativeSamples[idx] = natRes.elapsedMs();
                    fallbackCullOnlySamples[idx] = fbCullOnly.elapsedMs();
                    nativeCullOnlySamples[idx] = natCullOnly.elapsedMs();
                    measuredCullStats = measuredCullStats.plus(natRes.cullStatsDelta());
                    measuredGraphStats = measuredGraphStats.plus(natRes.graphStatsDelta());
                    measuredSpriteStats = measuredSpriteStats.plus(natRes.spriteStatsDelta());
                    measuredFallbackSubmitted += fbRes.submittedObjects();
                    measuredNativeSubmitted += natRes.submittedObjects();
                }
            }

            if (!checksumMatched || errorCount != 0) {
                throw new AssertionError("Benchmark checksum mismatch across alternating pairs (errors=" + errorCount + ")");
            }
            long expectedTotalPasses = (long) FRAME_PASSES_PER_SAMPLE * MEASURED_PAIRS;
            long expectedTotalOccluded = (long) (expectedOccEntities + expectedOccBlockEntities) * expectedTotalPasses;
            if (measuredGraphStats.traversalsExecuted() < expectedTotalPasses) {
                throw new AssertionError("Measured section graph traversals below expected passes: " + measuredGraphStats);
            }
            if (measuredCullStats.occlusionCulled() < expectedTotalOccluded) {
                throw new AssertionError("Measured native occlusion count below expected behind-wall work: " + measuredCullStats);
            }
            if (measuredFallbackSubmitted - measuredNativeSubmitted < expectedTotalOccluded) {
                throw new AssertionError(
                    "Expected submitted object reduction >= " + expectedTotalOccluded
                        + ", got fallback=" + measuredFallbackSubmitted + " native=" + measuredNativeSubmitted
                );
            }
            if (measuredSpriteStats.spritesCulled() <= 0L || measuredSpriteStats.spritesUploaded() <= 0L) {
                throw new AssertionError("Expected positive measured sprite cull & upload counters, got " + measuredSpriteStats);
            }

            double fbMedian = median(fallbackSamples);
            double natMedian = median(nativeSamples);
            double fbMin = min(fallbackSamples);
            double fbMax = max(fallbackSamples);
            double natMin = min(nativeSamples);
            double natMax = max(nativeSamples);
            double ratio = natMedian > 0.0D ? round4(fbMedian / natMedian) : 1.0D;

            double fbCullMedian = median(fallbackCullOnlySamples);
            double natCullMedian = median(nativeCullOnlySamples);
            double cullRatio = natCullMedian > 0.0D ? round4(fbCullMedian / natCullMedian) : 1.0D;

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
                + "  \"negative_control_mse\": " + formatDouble(entityFaultMetrics.mse()) + ",\n"
                + "  \"section_fault_negative_control_mse\": " + formatDouble(sectionFaultMetrics.mse()) + ",\n"
                + "  \"fault_controls_passed\": 3,\n"
                + "  \"measured_pairs\": " + MEASURED_PAIRS + ",\n"
                + "  \"passes_per_sample\": " + FRAME_PASSES_PER_SAMPLE + ",\n"
                + "  \"limiter\": \"single-core render-thread foreground entity and block-entity state extraction (EntityRenderDispatcher.extractEntity and BlockEntityRenderDispatcher.tryExtractRenderState), GPU block-atlas render-pass encoding for visible water, and FFM section-graph traversal across 2904 ViewArea sections\",\n"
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
                + "  \"cull_graph_only_ms\": {\n"
                + "    \"fallback_java_median\": " + formatDouble(round4(fbCullMedian)) + ",\n"
                + "    \"active_native_median\": " + formatDouble(round4(natCullMedian)) + ",\n"
                + "    \"speedup_ratio\": " + formatDouble(cullRatio) + "\n"
                + "  },\n"
                + "  \"work_counters\": {\n"
                + "    \"pixels_verified\": " + activeParity.totalPixels() + ",\n"
                + "    \"live_section_traversals_executed\": " + liveGraphStats.traversalsExecuted() + ",\n"
                + "    \"live_frame_occlusion_culled\": " + liveCullStats.occlusionCulled() + ",\n"
                + "    \"live_sprites_culled\": " + liveSpriteStats.spritesCulled() + ",\n"
                + "    \"live_sprites_uploaded\": " + liveSpriteStats.spritesUploaded() + ",\n"
                + "    \"section_traversals_executed\": " + measuredGraphStats.traversalsExecuted() + ",\n"
                + "    \"section_bfs_nodes_popped\": " + measuredGraphStats.bfsNodesPopped() + ",\n"
                + "    \"section_octree_branches_tested\": " + measuredGraphStats.octreeBranchesTested() + ",\n"
                + "    \"visible_sections_emitted\": " + measuredGraphStats.visibleSectionsEmitted() + ",\n"
                + "    \"nearby_sections_emitted\": " + measuredGraphStats.nearbySectionsEmitted() + ",\n"
                + "    \"batches_executed\": " + measuredCullStats.batchesExecuted() + ",\n"
                + "    \"candidates_tested\": " + measuredCullStats.candidatesTested() + ",\n"
                + "    \"frustum_passed\": " + measuredCullStats.frustumPassed() + ",\n"
                + "    \"occlusion_culled\": " + measuredCullStats.occlusionCulled() + ",\n"
                + "    \"dda_rays_cast\": " + measuredCullStats.ddaRaysCast() + ",\n"
                + "    \"simd_vectors_evaluated\": " + measuredCullStats.simdVectorsEvaluated() + ",\n"
                + "    \"sprites_ticked\": " + measuredSpriteStats.spritesTicked() + ",\n"
                + "    \"sprites_uploaded\": " + measuredSpriteStats.spritesUploaded() + ",\n"
                + "    \"sprites_culled\": " + measuredSpriteStats.spritesCulled() + ",\n"
                + "    \"sprites_reveal_flushed\": " + measuredSpriteStats.staleRevealsFlushed() + ",\n"
                + "    \"fallback_objects_submitted\": " + measuredFallbackSubmitted + ",\n"
                + "    \"native_objects_submitted\": " + measuredNativeSubmitted + ",\n"
                + "    \"foreground_entities_verified\": " + nativeDigest.foregroundEntities() + ",\n"
                + "    \"foreground_block_entities_verified\": " + nativeDigest.foregroundBlockEntities() + "\n"
                + "  }\n"
                + "}\n";

            writeAtomically(outPath, json);
            LOGGER.info(
                "Completed Phase 3 Slice 2 CLIENT_CULLING verification on backend={} (mse={}, sectionFaultMse={}, entityFaultMse={}, traversals={}, spritesCulled={}, combined={} ms -> {} ms [{}x], cullGraphOnly={} ms -> {} ms [{}x])",
                context.requestedBackend(),
                formatDouble(activeParity.mse()),
                formatDouble(sectionFaultMetrics.mse()),
                formatDouble(entityFaultMetrics.mse()),
                measuredGraphStats.traversalsExecuted(),
                measuredSpriteStats.spritesCulled(),
                formatDouble(round4(fbMedian)),
                formatDouble(round4(natMedian)),
                formatDouble(ratio),
                formatDouble(round4(fbCullMedian)),
                formatDouble(round4(natCullMedian)),
                formatDouble(cullRatio)
            );
        } finally {
            CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_NONE);
            CullingNative.setOcclusionFaultMode(CullingLayouts.ANVIL_OCCLUSION_FAULT_NONE);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, false);
            registry.setForceFallbackOverride(false);
            closeQuietly(restoredImg);
            closeQuietly(entityFaultImg);
            closeQuietly(sectionRestoredImg);
            closeQuietly(sectionFaultImg);
            closeQuietly(nativeImg);
            closeQuietly(fallbackImg);
        }
    }

    private static void verifyLiveSectionGraphFallbackLifecycle(Minecraft mc) {
        SectionOcclusionGraph probe = new SectionOcclusionGraph();
        ViewArea probeArea = new ViewArea(
            mc.levelRenderer.sectionRenderDispatcher(),
            mc.level.getMinY(),
            mc.level.getMaxY(),
            mc.level.getMinSectionY(),
            mc.level.getMaxSectionY(),
            2,
            probe
        );
        try {
            int centerSecY = 4;
            int detachedSecX = 1;
            int detachedSecY = 5;
            int detachedSecZ = 0;
            double detachedCamX = detachedSecX * 16.0D + 8.0D;
            double detachedCamY = detachedSecY * 16.0D + 6.0D;
            double detachedCamZ = detachedSecZ * 16.0D + 8.0D;

            Frustum baseFrustum = mc.gameRenderer.mainCamera().getCullFrustum();
            Frustum detachedFrustum = new Frustum(baseFrustum);
            detachedFrustum.prepare(detachedCamX, detachedCamY, detachedCamZ);

            CameraRenderState detachedCam = new CameraRenderState();
            detachedCam.pos = new Vec3(detachedCamX, detachedCamY, detachedCamZ);
            detachedCam.blockPos = new BlockPos(detachedSecX * 16 + 8, detachedSecY * 16 + 6, detachedSecZ * 16 + 8);
            detachedCam.smartCull = true;
            detachedCam.cullFrustum = detachedFrustum;

            ChunkLoadingRenderState allNearLoaded = new ChunkLoadingRenderState();
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    allNearLoaded.addedLoadedChunks.add(ChunkPos.pack(dx, dz));
                }
            }

            probe.waitAndReset(probeArea);
            probeArea.repositionCamera(SectionPos.of(0, centerSecY, 0));
            for (SectionRenderDispatcher.RenderSection sec : probeArea.getSections()) {
                sec.sectionMesh.set(CompiledSectionMesh.EMPTY);
            }
            probe.update(detachedCam, 90, allNearLoaded);

            ObjectArrayList<SectionRenderDispatcher.RenderSection> postResetVis = new ObjectArrayList<>();
            ObjectArrayList<SectionRenderDispatcher.RenderSection> postResetNear = new ObjectArrayList<>();
            probe.addSectionsInFrustum(detachedFrustum, postResetVis, postResetNear);
            if (postResetVis.isEmpty()) {
                throw new AssertionError(
                    "Expected non-empty Vanilla fallback sections immediately after waitAndReset on detached camera, got 0"
                );
            }

            Frustum originFrustum = new Frustum(baseFrustum);
            originFrustum.prepare(8.0D, centerSecY * 16.0D + 6.0D, 8.0D);
            CameraRenderState originCam = new CameraRenderState();
            originCam.pos = new Vec3(8.0D, centerSecY * 16.0D + 6.0D, 8.0D);
            originCam.blockPos = new BlockPos(8, centerSecY * 16 + 6, 8);
            originCam.smartCull = true;
            originCam.cullFrustum = originFrustum;

            probe.waitAndReset(probeArea);
            probeArea.repositionCamera(SectionPos.of(0, centerSecY, 0));
            for (SectionRenderDispatcher.RenderSection sec : probeArea.getSections()) {
                sec.sectionMesh.set(CompiledSectionMesh.EMPTY);
            }
            probe.update(originCam, 90, allNearLoaded);
            ObjectArrayList<SectionRenderDispatcher.RenderSection> nativeVis = new ObjectArrayList<>();
            ObjectArrayList<SectionRenderDispatcher.RenderSection> nativeNear = new ObjectArrayList<>();
            probe.addSectionsInFrustum(originFrustum, nativeVis, nativeNear);
            if (nativeVis.isEmpty()) {
                throw new AssertionError("Expected native traversal to populate visible sections at origin");
            }

            ObjectArrayList<SectionRenderDispatcher.RenderSection> shellSections = new ObjectArrayList<>(6);
            for (SectionRenderDispatcher.RenderSection sec : probeArea.getSections()) {
                long node = sec.getSectionNode();
                int manhattan = Math.abs(SectionPos.x(node) - detachedSecX)
                    + Math.abs(SectionPos.y(node) - detachedSecY)
                    + Math.abs(SectionPos.z(node) - detachedSecZ);
                if (manhattan == 1) {
                    sec.sectionMesh.set(CompiledSectionMesh.UNCOMPILED);
                    shellSections.add(sec);
                } else {
                    sec.sectionMesh.set(CompiledSectionMesh.EMPTY);
                }
            }
            if (shellSections.size() != 6) {
                throw new AssertionError("Expected 6 shell neighbors around detached camera section, got " + shellSections.size());
            }

            probe.update(detachedCam, 90, new ChunkLoadingRenderState());
            ObjectArrayList<SectionRenderDispatcher.RenderSection> fallbackFrame1Vis = new ObjectArrayList<>();
            ObjectArrayList<SectionRenderDispatcher.RenderSection> fallbackFrame1Near = new ObjectArrayList<>();
            probe.addSectionsInFrustum(detachedFrustum, fallbackFrame1Vis, fallbackFrame1Near);
            if (fallbackFrame1Vis.isEmpty() || fallbackFrame1Vis.size() >= postResetVis.size()) {
                throw new AssertionError(
                    "Expected uncompiled 6-neighbor shell to restrict Frame-1 fallback visibility below "
                        + postResetVis.size() + ", got " + fallbackFrame1Vis.size()
                );
            }

            for (SectionRenderDispatcher.RenderSection shellSec : shellSections) {
                shellSec.sectionMesh.set(CompiledSectionMesh.EMPTY);
                probe.schedulePropagationFrom(shellSec);
            }
            probe.update(detachedCam, 90, new ChunkLoadingRenderState());

            ObjectArrayList<SectionRenderDispatcher.RenderSection> fallbackFrame2Vis = new ObjectArrayList<>();
            ObjectArrayList<SectionRenderDispatcher.RenderSection> fallbackFrame2Near = new ObjectArrayList<>();
            probe.addSectionsInFrustum(detachedFrustum, fallbackFrame2Vis, fallbackFrame2Near);
            if (fallbackFrame2Vis.size() != postResetVis.size()) {
                throw new AssertionError(
                    "Expected Frame-2 Vanilla partial propagation during fallback to restore all "
                        + postResetVis.size() + " visible sections from " + fallbackFrame1Vis.size()
                        + ", got " + fallbackFrame2Vis.size()
                );
            }
        } finally {
            probe.waitAndReset(null);
            probeArea.releaseAllBuffers();
        }
    }

    private static void verifyLiveSectionGraphDebugGizmoSync(Minecraft mc) {
        SectionOcclusionGraph liveGraph = mc.levelRenderer.sectionOcclusionGraph();
        List<SectionRenderDispatcher.RenderSection> liveVisible = mc.levelRenderer.visibleSections();
        if (liveVisible.size() < 16) {
            throw new AssertionError("Expected at least 16 visible sections in live world, got " + liveVisible.size());
        }
        SectionOcclusionGraph.Node firstLiveNode = null;
        for (int i = 0; i < liveVisible.size(); i++) {
            SectionOcclusionGraph.Node node = liveGraph.getNode(liveVisible.get(i));
            if (node == null) {
                throw new AssertionError("Expected non-null live SectionOcclusionGraph.Node at index " + i);
            }
            if (i == 0) {
                firstLiveNode = node;
            }
        }
        Octree liveOctree = liveGraph.getOctree();
        if (liveOctree == null) {
            throw new AssertionError("Expected non-null live Octree during active native mode");
        }
        if (liveGraph.getNode(liveVisible.get(0)) != firstLiveNode) {
            throw new AssertionError("Expected single live Vanilla debug sync across visibleSections getNode loop");
        }
        if (liveGraph.consumeFrustumUpdate()) {
            throw new AssertionError("Expected debug getNode and getOctree reads not to dirty live needsFrustumUpdate");
        }
        Camera liveMainCamera = mc.gameRenderer.mainCamera();
        try {
            liveMainCamera.captureFrustum();
            liveMainCamera.update(mc.getDeltaTracker());
            if (liveMainCamera.getCapturedFrustum() == null) {
                throw new AssertionError("Expected live mainCamera.getCapturedFrustum() non-null after captureFrustum");
            }
            liveGraph.invalidate();
            if (liveGraph.getOctree() != liveOctree) {
                throw new AssertionError("Expected live captureFrustum boundary hook to freeze Octree across invalidate");
            }
        } finally {
            liveMainCamera.killFrustum();
            liveMainCamera.update(mc.getDeltaTracker());
        }
        if (liveMainCamera.getCapturedFrustum() != null) {
            throw new AssertionError("Expected live mainCamera.getCapturedFrustum() null after killFrustum");
        }
        if (!liveGraph.consumeFrustumUpdate()) {
            throw new AssertionError("Expected live killFrustum boundary hook to mark needsFrustumUpdate true");
        }
        if (liveGraph.getOctree() == liveOctree) {
            throw new AssertionError("Expected live Octree to rebuild after killFrustum flushes deferred invalidate");
        }
        if (liveGraph.consumeFrustumUpdate()) {
            throw new AssertionError("Expected post-killFrustum debug Octree sync not to re-dirty needsFrustumUpdate");
        }

        SectionOcclusionGraph probe = new SectionOcclusionGraph();
        ViewArea probeArea = new ViewArea(
            mc.levelRenderer.sectionRenderDispatcher(),
            mc.level.getMinY(),
            mc.level.getMaxY(),
            mc.level.getMinSectionY(),
            mc.level.getMaxSectionY(),
            2,
            probe
        );
        try {
            int centerSecY = 4;
            Frustum baseFrustum = mc.gameRenderer.mainCamera().getCullFrustum();
            Frustum originFrustum = new Frustum(baseFrustum);
            originFrustum.prepare(8.0D, centerSecY * 16.0D + 6.0D, 8.0D);
            CameraRenderState originCam = new CameraRenderState();
            originCam.pos = new Vec3(8.0D, centerSecY * 16.0D + 6.0D, 8.0D);
            originCam.blockPos = new BlockPos(8, centerSecY * 16 + 6, 8);
            originCam.smartCull = true;
            originCam.cullFrustum = originFrustum;

            ChunkLoadingRenderState allNearLoaded = new ChunkLoadingRenderState();
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    allNearLoaded.addedLoadedChunks.add(ChunkPos.pack(dx, dz));
                }
            }

            probe.waitAndReset(probeArea);
            probeArea.repositionCamera(SectionPos.of(0, centerSecY, 0));
            for (SectionRenderDispatcher.RenderSection sec : probeArea.getSections()) {
                sec.sectionMesh.set(CompiledSectionMesh.EMPTY);
            }
            probe.update(originCam, 90, allNearLoaded);
            if (!probe.consumeFrustumUpdate()) {
                throw new AssertionError("Expected initial update to mark needsFrustumUpdate true");
            }

            ObjectArrayList<SectionRenderDispatcher.RenderSection> nativeVis = new ObjectArrayList<>();
            ObjectArrayList<SectionRenderDispatcher.RenderSection> nativeNear = new ObjectArrayList<>();
            probe.addSectionsInFrustum(originFrustum, nativeVis, nativeNear);
            if (nativeVis.size() < 16) {
                throw new AssertionError("Expected >= 16 visible sections in probe ViewArea, got " + nativeVis.size());
            }

            SectionOcclusionGraph.Node frame1FirstNode = null;
            for (int i = 0; i < nativeVis.size(); i++) {
                SectionOcclusionGraph.Node node = probe.getNode(nativeVis.get(i));
                if (node == null) {
                    throw new AssertionError("Expected non-null probe Node on Frame 1 at index " + i);
                }
                if (i == 0) {
                    frame1FirstNode = node;
                }
            }
            Octree frame1Octree = probe.getOctree();
            if (frame1Octree == null || probe.getNode(nativeVis.get(0)) != frame1FirstNode) {
                throw new AssertionError("Expected Frame 1 debug loop to sync Vanilla graph at most once");
            }
            if (probe.consumeFrustumUpdate()) {
                throw new AssertionError("Expected Frame 1 debug reads to leave needsFrustumUpdate false");
            }

            probe.update(originCam, 90, new ChunkLoadingRenderState());
            if (probe.consumeFrustumUpdate()) {
                throw new AssertionError("Expected stationary Frame 2 update to keep needsFrustumUpdate false");
            }
            for (int i = 0; i < nativeVis.size(); i++) {
                if (probe.getNode(nativeVis.get(i)) == null) {
                    throw new AssertionError("Expected non-null probe Node on stationary Frame 2 at index " + i);
                }
            }
            if (probe.getOctree() != frame1Octree || probe.getNode(nativeVis.get(0)) != frame1FirstNode) {
                throw new AssertionError("Expected 0 Vanilla debug syncs across stationary Frame 2");
            }
            if (probe.consumeFrustumUpdate()) {
                throw new AssertionError("Expected stationary Frame 2 debug reads to keep needsFrustumUpdate false");
            }

            probe.schedulePropagationFrom(nativeVis.get(0));
            probe.update(originCam, 90, new ChunkLoadingRenderState());
            if (!probe.consumeFrustumUpdate()) {
                throw new AssertionError("Expected schedulePropagationFrom to trigger Frame 3 frustum update");
            }
            nativeVis.clear();
            nativeNear.clear();
            probe.addSectionsInFrustum(originFrustum, nativeVis, nativeNear);

            SectionOcclusionGraph.Node frame3FirstNode = null;
            for (int i = 0; i < nativeVis.size(); i++) {
                SectionOcclusionGraph.Node node = probe.getNode(nativeVis.get(i));
                if (node == null) {
                    throw new AssertionError("Expected non-null probe Node on Frame 3 at index " + i);
                }
                if (i == 0) {
                    frame3FirstNode = node;
                }
            }
            Octree frame3Octree = probe.getOctree();
            if (frame3FirstNode == frame1FirstNode || frame3Octree == frame1Octree) {
                throw new AssertionError("Expected Frame 3 after schedulePropagationFrom to trigger 1 fresh Vanilla sync");
            }
            if (probe.getNode(nativeVis.get(0)) != frame3FirstNode) {
                throw new AssertionError("Expected Frame 3 debug loop to sync Vanilla graph only once across all visible sections");
            }
            if (probe.consumeFrustumUpdate()) {
                throw new AssertionError("Expected Frame 3 debug reads to leave needsFrustumUpdate false");
            }

            SectionMesh sealedMesh = (d1, d2) -> false;
            for (SectionRenderDispatcher.RenderSection sec : probeArea.getSections()) {
                long node = sec.getSectionNode();
                int dx = Math.abs(SectionPos.x(node));
                int dy = Math.abs(SectionPos.y(node) - centerSecY);
                int dz = Math.abs(SectionPos.z(node));
                sec.sectionMesh.set((dx + dy + dz == 1) ? sealedMesh : CompiledSectionMesh.EMPTY);
            }
            SectionRenderDispatcher.RenderSection probeOutside = probeArea.getRenderSectionAt(
                new BlockPos(40, centerSecY * 16 + 6, 8)
            );
            if (probeOutside == null) {
                throw new AssertionError("Expected non-null outside section at (2, centerSecY, 0)");
            }
            probe.invalidate();
            probe.update(originCam, 90, new ChunkLoadingRenderState());
            if (!probe.consumeFrustumUpdate()) {
                throw new AssertionError("Expected sealed-room invalidate to mark needsFrustumUpdate true");
            }
            nativeVis.clear();
            nativeNear.clear();
            probe.addSectionsInFrustum(originFrustum, nativeVis, nativeNear);
            for (int i = 0; i < nativeVis.size(); i++) {
                if (probe.getNode(nativeVis.get(i)) == null) {
                    throw new AssertionError("Expected non-null sealed-room Node before capture");
                }
            }
            Octree capturedOctree = probe.getOctree();
            if (capturedOctree == null || probe.getNode(probeOutside) != null) {
                throw new AssertionError("Expected sealed room to occlude outside section before F3+U capture");
            }

            CameraRenderState capturedMovedCam = new CameraRenderState();
            capturedMovedCam.pos = new Vec3(15.0D, centerSecY * 16.0D + 6.0D, 8.0D);
            capturedMovedCam.blockPos = new BlockPos(15, centerSecY * 16 + 6, 8);
            capturedMovedCam.smartCull = false;
            capturedMovedCam.isFrustumCaptured = true;
            capturedMovedCam.cullFrustum = originFrustum;

            probe.update(capturedMovedCam, 90, new ChunkLoadingRenderState());
            probe.invalidate();
            for (int frame = 0; frame < 10; frame++) {
                probe.update(capturedMovedCam, 90, new ChunkLoadingRenderState());
                for (int i = 0; i < nativeVis.size(); i++) {
                    probe.getNode(nativeVis.get(i));
                }
                if (probe.getOctree() != capturedOctree || probe.getNode(probeOutside) != null) {
                    throw new AssertionError("Expected F3+U frustum capture to preserve captured Octree and Node state");
                }
            }

            Frustum uncapturedFrustum = new Frustum(baseFrustum);
            uncapturedFrustum.prepare(15.0D, centerSecY * 16.0D + 6.0D, 8.0D);
            CameraRenderState uncapturedMovedCam = new CameraRenderState();
            uncapturedMovedCam.pos = new Vec3(15.0D, centerSecY * 16.0D + 6.0D, 8.0D);
            uncapturedMovedCam.blockPos = new BlockPos(15, centerSecY * 16 + 6, 8);
            uncapturedMovedCam.smartCull = false;
            uncapturedMovedCam.isFrustumCaptured = false;
            uncapturedMovedCam.cullFrustum = uncapturedFrustum;

            probe.update(uncapturedMovedCam, 90, new ChunkLoadingRenderState());
            if (!probe.consumeFrustumUpdate()) {
                throw new AssertionError("Expected uncapture after observer move and invalidate to mark needsFrustumUpdate true");
            }
            nativeVis.clear();
            nativeNear.clear();
            probe.addSectionsInFrustum(uncapturedFrustum, nativeVis, nativeNear);
            for (int i = 0; i < nativeVis.size(); i++) {
                if (probe.getNode(nativeVis.get(i)) == null) {
                    throw new AssertionError("Expected non-null Node after uncapture");
                }
            }
            if (probe.getOctree() == capturedOctree || probe.getNode(probeOutside) == null) {
                throw new AssertionError("Expected uncaptured smartCull=false observer graph to rebuild and reveal outside section");
            }
        } finally {
            probe.waitAndReset(null);
            probeArea.releaseAllBuffers();
        }
    }

    private static SectionOrderDigest snapshotLiveSectionOrder(Minecraft mc) {
        List<SectionRenderDispatcher.RenderSection> vis = mc.levelRenderer.visibleSections();
        List<SectionRenderDispatcher.RenderSection> near = mc.levelRenderer.nearbyVisibleSections();
        LongArrayList visNodes = new LongArrayList(vis.size());
        for (int i = 0; i < vis.size(); i++) {
            visNodes.add(vis.get(i).getSectionNode());
        }
        LongArrayList nearNodes = new LongArrayList(near.size());
        for (int i = 0; i < near.size(); i++) {
            nearNodes.add(near.get(i).getSectionNode());
        }
        return new SectionOrderDigest(visNodes, nearNodes);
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

    private static TimedPassResult runTimedCombinedPipelineSample(
        Context context,
        ModuleRegistry registry,
        boolean fallbackJava,
        boolean includeSubmitAndAtlas
    ) throws Exception {
        return context.computeOnClient(mc -> {
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, fallbackJava);
            CullingNative.setFaultMode(CullingLayouts.ANVIL_CULL_FAULT_NONE);
            CullingNative.setOcclusionFaultMode(CullingLayouts.ANVIL_OCCLUSION_FAULT_NONE);

            AnvilLevelExtractorCullAccess extractAccess = (AnvilLevelExtractorCullAccess) mc.levelExtractor;
            AnvilSectionOcclusionGraphAccess graphAccess = (AnvilSectionOcclusionGraphAccess) mc.levelRenderer.sectionOcclusionGraph();
            TextureAtlas blocksAtlas = mc.getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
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
            camState.smartCull = mc.smartCull;
            camState.orientation.set(camera.rotation());

            ObjectArrayList<SectionRenderDispatcher.RenderSection> scratchVisible = new ObjectArrayList<>(512);
            ObjectArrayList<SectionRenderDispatcher.RenderSection> scratchNearby = new ObjectArrayList<>(64);
            SubmitNodeStorage submitStorage = includeSubmitAndAtlas ? new SubmitNodeStorage() : null;
            PoseStack poseStack = includeSubmitAndAtlas ? new PoseStack() : null;

            CullingStatsSnapshot cullBefore = CullingNative.snapshotAccumulatedStats();
            SectionGraphStatsSnapshot graphBefore = CullingNative.snapshotAccumulatedSectionGraphStats();
            AnimatedSpriteStatsSnapshot spriteBefore = AnvilAnimatedSpriteTracker.snapshotAccumulatedStats();
            long combinedHash = 0L;
            long submittedCount = 0L;

            long t0 = System.nanoTime();
            for (int i = 0; i < FRAME_PASSES_PER_SAMPLE; i++) {
                scratchVisible.clear();
                scratchNearby.clear();
                graphAccess.anvil$benchmarkStepFullGraphAndFrustum(camState, frustum, scratchVisible, scratchNearby);

                long passHash = 0xCBF29CE484222325L;
                for (int s = 0, sLen = scratchVisible.size(); s < sLen; s++) {
                    passHash = mixLong(passHash, scratchVisible.get(s).getSectionNode());
                }
                for (int s = 0, sLen = scratchNearby.size(); s < sLen; s++) {
                    passHash = mixLong(passHash, scratchNearby.get(s).getSectionNode());
                }

                extractAccess.anvil$extractEntitiesAndBlockEntities(camera, frustum, deltaTracker, partialTick, scratch);

                int entLen = scratch.entityRenderStates.size();
                for (int e = 0; e < entLen; e++) {
                    EntityRenderState ers = scratch.entityRenderStates.get(e);
                    if (ers.z < WALL_FRONT_Z) {
                        passHash = mixLong(passHash, Double.doubleToRawLongBits(ers.x));
                        passHash = mixLong(passHash, Double.doubleToRawLongBits(ers.y));
                        passHash = mixLong(passHash, Double.doubleToRawLongBits(ers.z));
                    }
                    if (includeSubmitAndAtlas) {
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
                    if (includeSubmitAndAtlas && pos != null) {
                        poseStack.pushPose();
                        poseStack.translate((double) pos.getX() - camX, (double) pos.getY() - camY, (double) pos.getZ() - camZ);
                        blockEntityDispatcher.submit(bers, poseStack, submitStorage, camState);
                        poseStack.popPose();
                    }
                }

                if (includeSubmitAndAtlas) {
                    blocksAtlas.cycleAnimationFrames();
                    submittedCount += (entLen + beLen);
                    clearSubmitStorageInPlace(submitStorage);
                }

                combinedHash ^= passHash;
            }
            long elapsedNs = System.nanoTime() - t0;

            CullingStatsSnapshot cullAfter = CullingNative.snapshotAccumulatedStats();
            SectionGraphStatsSnapshot graphAfter = CullingNative.snapshotAccumulatedSectionGraphStats();
            AnimatedSpriteStatsSnapshot spriteAfter = AnvilAnimatedSpriteTracker.snapshotAccumulatedStats();

            return new TimedPassResult(
                (double) elapsedNs / 1_000_000.0D,
                combinedHash,
                submittedCount,
                cullAfter.minus(cullBefore),
                graphAfter.minus(graphBefore),
                spriteAfter.minus(spriteBefore)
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
