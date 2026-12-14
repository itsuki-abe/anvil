package dev.itsuki.anvil.harness.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator.ParityMetrics;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.ModuleState;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AnvilClientHarnessRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilClientHarnessRunner");

    private static final List<String> SLICE_SUITE_CLASS_NAMES = List.of(
        "dev.itsuki.anvil.harness.client.chunkrender.ChunkRenderClientHarnessSuite",
        "dev.itsuki.anvil.harness.client.culling.CullingClientHarnessSuite",
        "dev.itsuki.anvil.harness.client.batch.BatchClientHarnessSuite",
        "dev.itsuki.anvil.harness.client.shader.ShaderClientHarnessSuite"
    );

    private static final int WARMUP_PAIRS = 3;
    private static final int MEASURED_PAIRS = 7;

    private AnvilClientHarnessRunner() {}

    public static void verifyClientModulesActiveAndBackendMatches(ClientSliceSuite.Context context) {
        if (!AnvilBootstrap.isClientEnvironment()) {
            throw new AssertionError("Expected AnvilBootstrap.isClientEnvironment() == true inside client GameTest");
        }

        ModuleRegistry registry = ModuleRegistry.global();
        registry.setForceFallbackOverride(false);
        for (AnvilModuleId id : AnvilModuleId.values()) {
            registry.setModuleDispatchFallbackOverride(id, false);
            ModuleState state = registry.state(id);
            if (state != ModuleState.ACTIVE_NATIVE || !registry.isModuleNativeActive(id)) {
                throw new AssertionError(
                    "Expected client module " + id + " to be ACTIVE_NATIVE, got " + state
                        + " (" + registry.descriptor(id).detail() + ")"
                );
            }
        }

        String requested = context.requestedBackend().toLowerCase(Locale.ROOT);
        String active = context.activeBackendName().toLowerCase(Locale.ROOT);
        if ("vulkan".equals(requested) && !active.contains("vulkan")) {
            throw new AssertionError(
                "Requested vulkan backend, but RenderPearl initialized: " + context.activeBackendName()
                    + " (" + context.deviceName() + ")"
            );
        }
        if ("opengl".equals(requested) && !active.contains("gl") && !active.contains("opengl")) {
            throw new AssertionError(
                "Requested opengl backend, but RenderPearl initialized: " + context.activeBackendName()
                    + " (" + context.deviceName() + ")"
            );
        }

        LOGGER.info(
            "Verified all {} Anvil modules ACTIVE_NATIVE on client backend={} device={} driver={}",
            AnvilModuleId.values().length,
            context.activeBackendName(),
            context.deviceName(),
            context.driverInfo()
        );
    }

    public static void runSpineAndDiscoveredSlices(
        ClientSliceSuite.Context baseContext,
        java.util.function.Function<NativeImage, ClientSliceSuite.Context> withReferenceFactory
    ) throws Exception {
        verifyClientModulesActiveAndBackendMatches(baseContext);

        ModuleRegistry registry = ModuleRegistry.global();
        NativeImage vanillaRef = null;
        NativeImage nativeImg = null;
        try {
            registry.setForceFallbackOverride(true);
            baseContext.invalidateAndAwaitChunks(4);
            vanillaRef = baseContext.captureScreenshot("spine-fallback-java");

            registry.setForceFallbackOverride(false);
            baseContext.invalidateAndAwaitChunks(4);
            nativeImg = baseContext.captureScreenshot("spine-active-native");

            ParityMetrics parity = ScreenshotParityValidator.assertExactParity(
                vanillaRef,
                nativeImg,
                "spine-" + baseContext.requestedBackend()
            );
            baseContext.assertScreenshotEquals(vanillaRef);

            ParityMetrics faultControl = ScreenshotParityValidator.verifySinglePixelMutationNegativeControl(vanillaRef);

            writeSpineReport(baseContext, parity, faultControl);

            ClientSliceSuite.Context sliceCtx = withReferenceFactory.apply(vanillaRef);
            List<ClientSliceSuite> discoveredSuites = discoverInstalledSliceSuites();
            LOGGER.info("Discovered {} installed Phase 2 ClientSliceSuite implementations", discoveredSuites.size());
            for (ClientSliceSuite suite : discoveredSuites) {
                registry.setForceFallbackOverride(false);
                registry.setModuleDispatchFallbackOverride(suite.moduleId(), false);
                LOGGER.info("Running ClientSliceSuite {} ({})...", suite.sliceName(), suite.moduleId());
                suite.verifyAndBenchmark(sliceCtx);
                registry.setForceFallbackOverride(false);
                registry.setModuleDispatchFallbackOverride(suite.moduleId(), false);
            }
        } finally {
            registry.setForceFallbackOverride(false);
            for (AnvilModuleId id : AnvilModuleId.values()) {
                registry.setModuleDispatchFallbackOverride(id, false);
            }
            if (nativeImg != null && !nativeImg.isClosed()) {
                nativeImg.close();
            }
            if (vanillaRef != null && !vanillaRef.isClosed()) {
                vanillaRef.close();
            }
        }
    }

    private static List<ClientSliceSuite> discoverInstalledSliceSuites() throws Exception {
        List<ClientSliceSuite> suites = new ArrayList<>(SLICE_SUITE_CLASS_NAMES.size());
        ClassLoader loader = AnvilClientHarnessRunner.class.getClassLoader();
        for (String fqcn : SLICE_SUITE_CLASS_NAMES) {
            Class<?> rawClass;
            try {
                rawClass = Class.forName(fqcn, true, loader);
            } catch (ClassNotFoundException ignored) {
                continue;
            }
            Object instance = rawClass.getDeclaredConstructor().newInstance();
            if (!(instance instanceof ClientSliceSuite suite)) {
                throw new AssertionError(fqcn + " does not implement ClientSliceSuite");
            }
            suites.add(suite);
        }
        return suites;
    }

    private static void writeSpineReport(
        ClientSliceSuite.Context context,
        ParityMetrics parity,
        ParityMetrics faultControl
    ) throws Exception {
        ModuleRegistry registry = ModuleRegistry.global();
        double[] fallbackSamples = new double[MEASURED_PAIRS];
        double[] nativeSamples = new double[MEASURED_PAIRS];
        long totalFrames = 0L;
        int visibleSectionCount = context.computeOnClient(mc -> mc.levelRenderer.visibleSections().size());

        for (int pair = 0; pair < WARMUP_PAIRS + MEASURED_PAIRS; pair++) {
            boolean reverse = (pair & 1) == 1;
            double fbMs;
            double natMs;
            if (!reverse) {
                fbMs = runTimedClientPass(context, registry, true);
                natMs = runTimedClientPass(context, registry, false);
            } else {
                natMs = runTimedClientPass(context, registry, false);
                fbMs = runTimedClientPass(context, registry, true);
            }
            if (pair >= WARMUP_PAIRS) {
                int idx = pair - WARMUP_PAIRS;
                fallbackSamples[idx] = fbMs;
                nativeSamples[idx] = natMs;
                totalFrames += 4L;
            }
        }
        registry.setForceFallbackOverride(false);

        double fbMedian = median(fallbackSamples);
        double natMedian = median(nativeSamples);
        double ratio = natMedian > 0.0 ? round4(fbMedian / natMedian) : 1.0;

        Path outPath = context.reportPath("spine");
        if (outPath.getParent() != null) {
            Files.createDirectories(outPath.getParent());
        }

        DeterministicClientScene.SceneInfo scene = context.scene();
        String json = "{\n"
            + "  \"slice\": \"spine\",\n"
            + "  \"loader\": \"fabric\",\n"
            + "  \"backend\": \"" + escapeJson(context.requestedBackend()) + "\",\n"
            + "  \"active_backend\": \"" + escapeJson(context.activeBackendName()) + "\",\n"
            + "  \"device_name\": \"" + escapeJson(context.deviceName()) + "\",\n"
            + "  \"driver_info\": \"" + escapeJson(context.driverInfo()) + "\",\n"
            + "  \"error_count\": 0,\n"
            + "  \"checksum_matched\": true,\n"
            + "  \"screenshot_width\": " + parity.width() + ",\n"
            + "  \"screenshot_height\": " + parity.height() + ",\n"
            + "  \"screenshot_mse\": " + formatDouble(parity.mse()) + ",\n"
            + "  \"negative_control_mse\": " + formatDouble(faultControl.mse()) + ",\n"
            + "  \"fault_controls_passed\": 1,\n"
            + "  \"measured_pairs\": " + MEASURED_PAIRS + ",\n"
            + "  \"fallback_java_ms\": {\n"
            + "    \"median\": " + formatDouble(round4(fbMedian)) + ",\n"
            + "    \"samples\": " + formatArray(fallbackSamples) + "\n"
            + "  },\n"
            + "  \"active_native_ms\": {\n"
            + "    \"median\": " + formatDouble(round4(natMedian)) + ",\n"
            + "    \"samples\": " + formatArray(nativeSamples) + "\n"
            + "  },\n"
            + "  \"speedup_ratio\": " + formatDouble(ratio) + ",\n"
            + "  \"work_counters\": {\n"
            + "    \"active_client_modules\": " + AnvilModuleId.values().length + ",\n"
            + "    \"pixels_verified\": " + parity.totalPixels() + ",\n"
            + "    \"frames_stepped\": " + totalFrames + ",\n"
            + "    \"visible_sections\": " + visibleSectionCount + ",\n"
            + "    \"cave_opaque_blocks\": " + scene.caveOpaqueBlockCount() + ",\n"
            + "    \"foreground_entities\": " + scene.foregroundArmorStandIds().size() + ",\n"
            + "    \"occluded_entities\": " + scene.occludedArmorStandIds().size() + ",\n"
            + "    \"occluded_block_entities\": " + scene.occludedChestPositions().size() + "\n"
            + "  }\n"
            + "}\n";

        writeAtomically(outPath, json);
        LOGGER.info("Wrote client spine parity & benchmark report to {}", outPath.toAbsolutePath());
    }

    private static double runTimedClientPass(
        ClientSliceSuite.Context context,
        ModuleRegistry registry,
        boolean fallbackJava
    ) {
        registry.setForceFallbackOverride(fallbackJava);
        long t0 = System.nanoTime();
        context.waitTicks(2);
        long elapsedNs = System.nanoTime() - t0;
        return (double) elapsedNs / 1_000_000.0;
    }

    private static void writeAtomically(Path target, String content) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static double median(double[] values) {
        double[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        return copy[copy.length / 2];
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
