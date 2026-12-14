package dev.itsuki.anvil.harness.client.batch;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Transparency;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.math.Axis;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import dev.itsuki.anvil.client.batch.AnvilBatchBufferBuilder;
import dev.itsuki.anvil.client.batch.AnvilBatchPacker;
import dev.itsuki.anvil.client.batch.BatchLayouts;
import dev.itsuki.anvil.client.batch.BatchStatsSnapshot;
import dev.itsuki.anvil.harness.client.ClientSliceSuite;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator.ParityMetrics;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class BatchClientHarnessSuite implements ClientSliceSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("BatchClientHarnessSuite");
    private static final BlockPos FOREGROUND_SECTION_PROBE = new BlockPos(10, 64, 12);

    private static final int WARMUP_PAIRS = 24;
    private static final int MEASURED_PAIRS = 7;
    private static final int BENCH_QUADS_PER_SUBMIT = 32;
    private static final int BENCH_ENTITY_SUBMITS = 192;
    private static final int BENCH_BLOCK_SUBMITS = 192;
    private static final int BENCH_SINGLE_QUADS = 512;
    private static final int BENCH_IMG_SIDE = 256;
    private static final int BENCH_IMG_ITERS = 4;

    @Override
    public String sliceName() {
        return "batch";
    }

    @Override
    public AnvilModuleId moduleId() {
        return AnvilModuleId.BATCH_IMMEDIATE;
    }

    @Override
    public void verifyAndBenchmark(Context context) throws Exception {
        ModuleRegistry registry = ModuleRegistry.global();
        AnvilBatchPacker.setFaultMode(BatchLayouts.ANVIL_BATCH_FAULT_NONE);

        boolean entrySectionCompiled = context.computeOnClient(
            mc -> mc.level != null && mc.levelRenderer.isSectionCompiledAndVisible(FOREGROUND_SECTION_PROBE, 0L)
        );
        NativeImage fallbackImg = null;
        NativeImage nativeImg = null;
        NativeImage faultImg = null;
        NativeImage recoveredImg = null;
        int faultControlsPassed = 0;

        try {
            if (!entrySectionCompiled) {
                ensureSceneCompiled(context);
            }

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.BATCH_IMMEDIATE, true);
            AnvilBatchPacker.resetStats();
            context.waitTicks(2);
            fallbackImg = context.captureScreenshot("batch-fallback-java");
            BatchStatsSnapshot fallbackSnap = AnvilBatchPacker.snapshotStats();
            if (fallbackSnap.quadsPacked() != 0L || fallbackSnap.pixelsProcessed() != 0L) {
                throw new AssertionError("Expected zero native batch stats during FALLBACK_JAVA, got " + fallbackSnap);
            }

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.BATCH_IMMEDIATE, false);
            AnvilBatchPacker.resetStats();
            context.waitTicks(2);
            BatchStatsSnapshot liveFrameStats = AnvilBatchPacker.snapshotStats();
            nativeImg = context.captureScreenshot("batch-active-native");

            if (liveFrameStats.quadsPacked() <= 0L || liveFrameStats.verticesEmitted() != liveFrameStats.quadsPacked() * 4L) {
                throw new AssertionError(
                    "Expected positive live-frame quadsPacked in DeterministicClientScene, got " + liveFrameStats
                );
            }

            ParityMetrics parity = ScreenshotParityValidator.assertExactParity(
                fallbackImg,
                nativeImg,
                "batch-" + context.requestedBackend()
            );
            if (entrySectionCompiled && context.vanillaReferenceScreenshot() != null) {
                ScreenshotParityValidator.assertExactParity(
                    context.vanillaReferenceScreenshot(),
                    nativeImg,
                    "batch-vs-spine-ref-" + context.requestedBackend()
                );
            }

            AnvilBatchPacker.setFaultMode(BatchLayouts.ANVIL_BATCH_FAULT_FLIP_Y_AND_SWAP_RB);
            final NativeImage capturedFault;
            try {
                context.waitTicks(2);
                capturedFault = context.captureScreenshot("batch-fault-flip-y-swap-rb");
            } finally {
                AnvilBatchPacker.setFaultMode(BatchLayouts.ANVIL_BATCH_FAULT_NONE);
            }
            faultImg = capturedFault;

            ParityMetrics visualFaultMetrics = ScreenshotParityValidator.assertVisualDifference(
                fallbackImg,
                faultImg,
                "batch-flip-y-and-swap-rb-" + context.requestedBackend()
            );
            faultControlsPassed++;

            boolean imageFaultTripped = context.computeOnClient(mc -> verifyLiveNativeImageParityAndFault(registry));
            if (!imageFaultTripped) {
                throw new AssertionError("Expected ANVIL_BATCH_FAULT_INVERT_TRANSPARENCY to trip NativeImage parity");
            }
            faultControlsPassed++;

            AnvilBatchPacker.setFaultMode(BatchLayouts.ANVIL_BATCH_FAULT_NONE);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.BATCH_IMMEDIATE, false);
            context.waitTicks(2);
            recoveredImg = context.captureScreenshot("batch-recovered-native");
            ScreenshotParityValidator.assertExactParity(
                fallbackImg,
                recoveredImg,
                "batch-recovered-" + context.requestedBackend()
            );

            BenchFixture fixture = context.computeOnClient(mc -> BenchFixture.create());
            double[] fallbackSamples = new double[MEASURED_PAIRS];
            double[] nativeSamples = new double[MEASURED_PAIRS];
            int errorCount = 0;
            boolean allChecksumsMatched = true;

            try {
                for (int pair = 0; pair < WARMUP_PAIRS; pair++) {
                    boolean reverse = (pair & 1) == 1;
                    PassOutcome fb;
                    PassOutcome nat;
                    if (!reverse) {
                        fb = runBenchmarkPass(context, registry, fixture, true);
                        nat = runBenchmarkPass(context, registry, fixture, false);
                    } else {
                        nat = runBenchmarkPass(context, registry, fixture, false);
                        fb = runBenchmarkPass(context, registry, fixture, true);
                    }
                    if (fb.checksum != nat.checksum) {
                        errorCount++;
                        allChecksumsMatched = false;
                    }
                }

                AnvilBatchPacker.resetStats();
                for (int pair = 0; pair < MEASURED_PAIRS; pair++) {
                    boolean reverse = (pair & 1) == 1;
                    PassOutcome fb;
                    PassOutcome nat;
                    if (!reverse) {
                        fb = runBenchmarkPass(context, registry, fixture, true);
                        nat = runBenchmarkPass(context, registry, fixture, false);
                    } else {
                        nat = runBenchmarkPass(context, registry, fixture, false);
                        fb = runBenchmarkPass(context, registry, fixture, true);
                    }
                    fallbackSamples[pair] = fb.elapsedMs;
                    nativeSamples[pair] = nat.elapsedMs;
                    if (fb.checksum != nat.checksum) {
                        errorCount++;
                        allChecksumsMatched = false;
                    }
                }
            } finally {
                context.runOnClient(mc -> fixture.close());
                registry.setModuleDispatchFallbackOverride(AnvilModuleId.BATCH_IMMEDIATE, false);
                AnvilBatchPacker.setFaultMode(BatchLayouts.ANVIL_BATCH_FAULT_NONE);
            }

            BatchStatsSnapshot measuredStats = AnvilBatchPacker.snapshotStats();
            long expectedQuadsPerPass = (long) (BENCH_ENTITY_SUBMITS + BENCH_BLOCK_SUBMITS) * BENCH_QUADS_PER_SUBMIT
                + BENCH_SINGLE_QUADS;
            long expectedTotalQuads = expectedQuadsPerPass * MEASURED_PAIRS;
            if (measuredStats.quadsPacked() != expectedTotalQuads) {
                throw new AssertionError(
                    "Expected measured quadsPacked=" + expectedTotalQuads + ", got " + measuredStats.quadsPacked()
                );
            }
            if (measuredStats.verticesEmitted() != expectedTotalQuads * 4L) {
                throw new AssertionError("Unexpected verticesEmitted in " + measuredStats);
            }
            if (measuredStats.pixelsProcessed() <= 0L || measuredStats.simdVectorsEvaluated() <= 0L) {
                throw new AssertionError("Expected positive pixelsProcessed and simdVectorsEvaluated, got " + measuredStats);
            }
            if (errorCount != 0 || !allChecksumsMatched) {
                throw new AssertionError("Batch benchmark checksum mismatch: errorCount=" + errorCount);
            }

            double fbMedian = median(fallbackSamples);
            double fbMin = min(fallbackSamples);
            double fbMax = max(fallbackSamples);
            double natMedian = median(nativeSamples);
            double natMin = min(nativeSamples);
            double natMax = max(nativeSamples);
            double speedup = natMedian > 0.0 ? round4(fbMedian / natMedian) : 1.0;

            Path outPath = context.reportPath(sliceName());
            if (outPath.getParent() != null) {
                Files.createDirectories(outPath.getParent());
            }

            String json = "{\n"
                + "  \"slice\": \"batch\",\n"
                + "  \"module\": \"batch_immediate\",\n"
                + "  \"loader\": \"fabric\",\n"
                + "  \"backend\": \"" + escapeJson(context.requestedBackend()) + "\",\n"
                + "  \"active_backend\": \"" + escapeJson(context.activeBackendName()) + "\",\n"
                + "  \"device_name\": \"" + escapeJson(context.deviceName()) + "\",\n"
                + "  \"driver_info\": \"" + escapeJson(context.driverInfo()) + "\",\n"
                + "  \"error_count\": " + errorCount + ",\n"
                + "  \"checksum_matched\": " + allChecksumsMatched + ",\n"
                + "  \"screenshot_width\": " + parity.width() + ",\n"
                + "  \"screenshot_height\": " + parity.height() + ",\n"
                + "  \"screenshot_mse\": " + formatDouble(parity.mse()) + ",\n"
                + "  \"negative_control_mse\": " + formatDouble(visualFaultMetrics.mse()) + ",\n"
                + "  \"fault_controls_passed\": " + faultControlsPassed + ",\n"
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
                + "  \"speedup_ratio\": " + formatDouble(speedup) + ",\n"
                + "  \"work_counters\": {\n"
                + "    \"quads_packed\": " + measuredStats.quadsPacked() + ",\n"
                + "    \"vertices_emitted\": " + measuredStats.verticesEmitted() + ",\n"
                + "    \"pixels_processed\": " + measuredStats.pixelsProcessed() + ",\n"
                + "    \"simd_vectors_evaluated\": " + measuredStats.simdVectorsEvaluated() + ",\n"
                + "    \"live_frame_quads_packed\": " + liveFrameStats.quadsPacked() + ",\n"
                + "    \"pixels_verified\": " + parity.totalPixels() + "\n"
                + "  }\n"
                + "}\n";

            writeAtomically(outPath, json);
            LOGGER.info(
                "Batch slice verified on backend={}: mse={}, visualFaultMse={}, liveFrameQuads={}, Java={}ms -> Zig={}ms ({}x)",
                context.activeBackendName(),
                formatDouble(parity.mse()),
                formatDouble(visualFaultMetrics.mse()),
                liveFrameStats.quadsPacked(),
                formatDouble(round4(fbMedian)),
                formatDouble(round4(natMedian)),
                formatDouble(speedup)
            );
        } finally {
            AnvilBatchPacker.setFaultMode(BatchLayouts.ANVIL_BATCH_FAULT_NONE);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.BATCH_IMMEDIATE, false);
            closeQuietly(recoveredImg);
            closeQuietly(faultImg);
            closeQuietly(nativeImg);
            closeQuietly(fallbackImg);
            if (!entrySectionCompiled) {
                context.invalidateAndAwaitChunks(2);
            }
        }
    }

    private static void ensureSceneCompiled(Context context) throws Exception {
        context.runOnClient(mc -> {
            if (mc.level != null) {
                mc.levelExtractor.allChanged();
            }
        });
        context.waitTicks(2);
        context.waitForClient(mc -> mc.levelRenderer.sectionRenderDispatcher().isQueueEmpty()
            && mc.levelRenderer.hasRenderedAllSections()
            && mc.levelRenderer.isSectionCompiledAndVisible(FOREGROUND_SECTION_PROBE, 0L));
        context.waitTicks(4);
    }

    private static boolean verifyLiveNativeImageParityAndFault(ModuleRegistry registry) {
        try (NativeImage refImg = new NativeImage(NativeImage.Format.RGBA, 53, 29, true);
             NativeImage testImg = new NativeImage(NativeImage.Format.RGBA, 53, 29, true)) {
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.BATCH_IMMEDIATE, true);
            refImg.fillRect(0, 0, 53, 29, 0xFF204060);
            refImg.fillRect(5, 3, 31, 17, 0x80CC8844);
            Transparency expectedTrans = refImg.computeTransparency();
            Transparency expectedSub = refImg.computeTransparency(5, 3, 36, 20);
            int[] expectedPixels = refImg.getPixels();

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.BATCH_IMMEDIATE, false);
            AnvilBatchPacker.setFaultMode(BatchLayouts.ANVIL_BATCH_FAULT_NONE);
            testImg.fillRect(0, 0, 53, 29, 0xFF204060);
            testImg.fillRect(5, 3, 31, 17, 0x80CC8844);
            Transparency actualTrans = testImg.computeTransparency();
            Transparency actualSub = testImg.computeTransparency(5, 3, 36, 20);
            int[] actualPixels = testImg.getPixels();

            if (!expectedTrans.equals(actualTrans) || !expectedSub.equals(actualSub)) {
                throw new AssertionError("Live NativeImageMixin computeTransparency mismatch");
            }
            if (!Arrays.equals(expectedPixels, actualPixels)) {
                throw new AssertionError("Live NativeImageMixin getPixels/fillRect mismatch");
            }

            AnvilBatchPacker.setFaultMode(BatchLayouts.ANVIL_BATCH_FAULT_INVERT_TRANSPARENCY);
            try {
                Transparency faultTrans = testImg.computeTransparency();
                return !expectedTrans.equals(faultTrans);
            } finally {
                AnvilBatchPacker.setFaultMode(BatchLayouts.ANVIL_BATCH_FAULT_NONE);
            }
        }
    }

    private static PassOutcome runBenchmarkPass(
        Context context,
        ModuleRegistry registry,
        BenchFixture fixture,
        boolean fallbackJava
    ) throws Exception {
        return context.computeOnClient(mc -> {
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.BATCH_IMMEDIATE, fallbackJava);
            fixture.resetByteBuffer();

            Transparency[] transResults = new Transparency[BENCH_IMG_ITERS];
            int[][] pixelResults = new int[BENCH_IMG_ITERS][];
            MeshData entityMesh = null;
            MeshData blockMesh = null;

            try {
                long t0 = System.nanoTime();

                BufferBuilder entityBb = new BufferBuilder(fixture.vertexByteBuf, PrimitiveTopology.QUADS, DefaultVertexFormat.ENTITY);
                for (int s = 0; s < BENCH_ENTITY_SUBMITS; s++) {
                    PoseStack.Pose pose = fixture.poses.get(s & 3);
                    fixture.quadInstance.setLightCoords(0x00F00080 + ((s & 7) << 4));
                    fixture.quadInstance.setOverlayCoords(0x000A0000);
                    if (!fallbackJava && ((Object) entityBb) instanceof AnvilBatchBufferBuilder batchBb) {
                        int fmt = batchBb.anvil$batchFormatKind();
                        if (fmt < 0 || !AnvilBatchPacker.tryPackItemQuadRun(
                            batchBb,
                            fmt,
                            pose,
                            fixture.quadBatch,
                            0,
                            BENCH_QUADS_PER_SUBMIT,
                            fixture.quadInstance,
                            fixture.tintLayers,
                            false,
                            -1
                        )) {
                            throw new AssertionError("Expected native batch item quad run to succeed");
                        }
                    } else {
                        for (int q = 0; q < BENCH_QUADS_PER_SUBMIT; q++) {
                            BakedQuad quad = fixture.quadBatch.get(q);
                            BakedQuad.MaterialInfo mat = quad.materialInfo();
                            int color = mat.isTinted() ? fixture.tintLayers[mat.tintIndex()] : -1;
                            fixture.quadInstance.setColor(color);
                            entityBb.putBakedQuad(pose, quad, fixture.quadInstance);
                        }
                    }
                }
                PoseStack.Pose singlePose = fixture.poses.get(2);
                fixture.quadInstance.setColor(0xFFE0C080);
                for (int i = 0; i < BENCH_SINGLE_QUADS; i++) {
                    entityBb.putBakedQuad(singlePose, fixture.quadBatch.get(i & (BENCH_QUADS_PER_SUBMIT - 1)), fixture.quadInstance);
                }
                entityMesh = entityBb.buildOrThrow();

                BufferBuilder blockBb = new BufferBuilder(fixture.vertexByteBuf, PrimitiveTopology.QUADS, DefaultVertexFormat.BLOCK);
                for (int s = 0; s < BENCH_BLOCK_SUBMITS; s++) {
                    PoseStack.Pose pose = fixture.poses.get((s + 1) & 3);
                    fixture.quadInstance.setLightCoords(0x00E000A0);
                    fixture.quadInstance.setOverlayCoords(0);
                    if (!fallbackJava && ((Object) blockBb) instanceof AnvilBatchBufferBuilder batchBb) {
                        int fmt = batchBb.anvil$batchFormatKind();
                        if (fmt < 0 || !AnvilBatchPacker.tryPackItemQuadRun(
                            batchBb,
                            fmt,
                            pose,
                            fixture.quadBatch,
                            0,
                            BENCH_QUADS_PER_SUBMIT,
                            fixture.quadInstance,
                            fixture.tintLayers,
                            false,
                            -1
                        )) {
                            throw new AssertionError("Expected native batch block quad run to succeed");
                        }
                    } else {
                        for (int q = 0; q < BENCH_QUADS_PER_SUBMIT; q++) {
                            BakedQuad quad = fixture.quadBatch.get(q);
                            BakedQuad.MaterialInfo mat = quad.materialInfo();
                            int color = mat.isTinted() ? fixture.tintLayers[mat.tintIndex()] : -1;
                            fixture.quadInstance.setColor(color);
                            blockBb.putBakedQuad(pose, quad, fixture.quadInstance);
                        }
                    }
                }
                blockMesh = blockBb.buildOrThrow();

                for (int iter = 0; iter < BENCH_IMG_ITERS; iter++) {
                    int baseColor = 0xFF102030 + (iter * 0x00110509);
                    int subColor = ((iter & 1) == 0 ? 0x80000000 : 0x00000000) | 0x00A45C2E;
                    fixture.benchImage.fillRect(0, 0, BENCH_IMG_SIDE, BENCH_IMG_SIDE, baseColor);
                    fixture.benchImage.fillRect(13, 9, 197, 173, subColor);
                    transResults[iter] = fixture.benchImage.computeTransparency();
                    pixelResults[iter] = fixture.benchImage.getPixels();
                }

                long elapsedNs = System.nanoTime() - t0;

                long checksum = 0x9E3779B97F4A7C15L;
                checksum = foldByteBuffer(checksum, entityMesh.vertexBuffer());
                checksum = foldByteBuffer(checksum, blockMesh.vertexBuffer());
                for (int iter = 0; iter < BENCH_IMG_ITERS; iter++) {
                    Transparency trans = transResults[iter];
                    checksum = checksum * 1099511628211L
                        + (trans.hasTransparent() ? 17L : 3L)
                        + (trans.hasTranslucent() ? 31L : 7L);
                    checksum = foldIntArrayStrided(checksum, pixelResults[iter]);
                }
                return new PassOutcome((double) elapsedNs / 1_000_000.0, checksum);
            } finally {
                if (blockMesh != null) {
                    blockMesh.close();
                }
                if (entityMesh != null) {
                    entityMesh.close();
                }
                fixture.vertexByteBuf.clear();
            }
        });
    }

    private static long foldByteBuffer(long seed, ByteBuffer buf) {
        ByteBuffer dup = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        IntBuffer ints = dup.asIntBuffer();
        long h = seed;
        int len = ints.remaining();
        for (int i = 0; i < len; i += 3) {
            h = (h ^ (ints.get(i) & 0xFFFFFFFFL)) * 1099511628211L;
        }
        if (len > 0) {
            h = (h ^ (ints.get(len - 1) & 0xFFFFFFFFL)) * 1099511628211L;
        }
        return h;
    }

    private static long foldIntArrayStrided(long seed, int[] arr) {
        long h = seed;
        for (int i = 0; i < arr.length; i += 7) {
            h = (h ^ (arr[i] & 0xFFFFFFFFL)) * 1099511628211L;
        }
        if (arr.length > 0) {
            h = (h ^ (arr[arr.length - 1] & 0xFFFFFFFFL)) * 1099511628211L;
        }
        return h;
    }

    private record PassOutcome(double elapsedMs, long checksum) {}

    private static final class BenchFixture implements AutoCloseable {
        private static final int BUFFER_CAP_BYTES = 4 * 1024 * 1024;

        final ByteBufferBuilder vertexByteBuf;
        final long rawPtr;
        final List<PoseStack.Pose> poses;
        final List<BakedQuad> quadBatch;
        final QuadInstance quadInstance;
        final int[] tintLayers;
        final NativeImage benchImage;

        private BenchFixture(
            ByteBufferBuilder vertexByteBuf,
            long rawPtr,
            List<PoseStack.Pose> poses,
            List<BakedQuad> quadBatch,
            NativeImage benchImage
        ) {
            this.vertexByteBuf = vertexByteBuf;
            this.rawPtr = rawPtr;
            this.poses = poses;
            this.quadBatch = quadBatch;
            this.quadInstance = new QuadInstance();
            this.tintLayers = new int[] {0xFF68B044, 0xFFD06030, 0xFF4090E0};
            this.benchImage = benchImage;
        }

        static BenchFixture create() throws Exception {
            ByteBufferBuilder byteBuf = new ByteBufferBuilder(BUFFER_CAP_BYTES);
            Field ptrField = ByteBufferBuilder.class.getDeclaredField("pointer");
            ptrField.setAccessible(true);
            long ptr = ptrField.getLong(byteBuf);
            MemoryUtil.memSet(ptr, 0, BUFFER_CAP_BYTES);

            List<PoseStack.Pose> poses = new ArrayList<>(4);

            PoseStack p0 = new PoseStack();
            poses.add(p0.last().copy());

            PoseStack p1 = new PoseStack();
            p1.translate(4.25f, -1.75f, 12.5f);
            poses.add(p1.last().copy());

            PoseStack p2 = new PoseStack();
            p2.translate(-2.0f, 1.5f, 6.25f);
            p2.last().rotateDegrees(Axis.YP, 42.0f);
            p2.scale(0.85f, 0.85f, 0.85f);
            poses.add(p2.last().copy());

            PoseStack p3 = new PoseStack();
            p3.translate(1.125f, 0.375f, -3.5f);
            p3.last().rotateDegrees(Axis.XP, -19.5f);
            p3.scale(0.65f, 1.45f, 0.90f);
            Matrix4f shear = new Matrix4f().m01(0.15f).m12(-0.10f);
            p3.mulPose(shear);
            poses.add(p3.last().copy());

            SplittableRandom rng = new SplittableRandom(0x264_BA7C4L);
            Direction[] dirs = Direction.values();
            List<BakedQuad> quads = new ArrayList<>(BENCH_QUADS_PER_SUBMIT);
            for (int i = 0; i < BENCH_QUADS_PER_SUBMIT; i++) {
                Vector3f v0 = new Vector3f((float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0));
                Vector3f v1 = new Vector3f((float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0));
                Vector3f v2 = new Vector3f((float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0));
                Vector3f v3 = new Vector3f((float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0));
                long uv0 = UVPair.pack(0.0f, 0.0f);
                long uv1 = UVPair.pack(1.0f, 0.0f);
                long uv2 = UVPair.pack(1.0f, 1.0f);
                long uv3 = UVPair.pack(0.0f, 1.0f);
                int tintIndex = (i % 4 == 0) ? (i % 3) : -1;
                int emission = (i % 7 == 0) ? (i % 15) : 0;
                BakedQuad.MaterialInfo mat = new BakedQuad.MaterialInfo(null, null, null, null, null, tintIndex, null, emission);
                quads.add(new BakedQuad(v0, v1, v2, v3, uv0, uv1, uv2, uv3, dirs[i % dirs.length], mat));
            }

            NativeImage img = new NativeImage(NativeImage.Format.RGBA, BENCH_IMG_SIDE, BENCH_IMG_SIDE, true);
            return new BenchFixture(byteBuf, ptr, poses, quads, img);
        }

        void resetByteBuffer() {
            vertexByteBuf.clear();
        }

        @Override
        public void close() {
            benchImage.close();
            vertexByteBuf.close();
        }
    }

    private static void closeQuietly(NativeImage image) {
        if (image != null && !image.isClosed()) {
            image.close();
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
