package dev.itsuki.anvil.harness.client;

import dev.itsuki.anvil.client.gui.AnvilOptionCatalog;
import dev.itsuki.anvil.client.gui.AnvilVideoSettingsScreen;
import dev.itsuki.anvil.client.shader.AnvilShaderPacksScreen;
import dev.itsuki.anvil.client.shader.AnvilShaderPackSettingsScreen;
import dev.itsuki.anvil.client.shader.AnvilShaderPipelineController;
import dev.itsuki.anvil.client.shader.ir.CompiledShaderGraph;
import dev.itsuki.anvil.client.shader.ir.PackFrontendKind;
import dev.itsuki.anvil.client.shader.nativepack.AnvilNativePackLoader;
import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;

public final class IntegrationE2eProbe {
    public static final String SEUS_PROBE_ZIP_NAME = "SEUS-Renewed-Probe.zip";
    public static final int SCALE_4K_AUTO_WIDTH = 427;
    public static final int SCALE_4K_AUTO_HEIGHT = 240;

    private IntegrationE2eProbe() {
    }

    public static Path writeSeusProbeZip(Path gameDir) throws IOException {
        Path shaderpacksDir = gameDir.resolve("shaderpacks");
        Files.createDirectories(shaderpacksDir);
        Path zipPath = shaderpacksDir.resolve(SEUS_PROBE_ZIP_NAME);
        String prefix = "SEUS-Renewed-Probe/shaders/";
        String commonGlsl = "float anvilProbeTint() {\r\n    return 0.92;\r\n}\r\n";
        String compositeVsh = "#version 120\r\n"
            + "varying vec4 texcoord, lmcoord;\r\n"
            + "void main() {\r\n"
            + "    texcoord = gl_MultiTexCoord0;\r\n"
            + "    gl_TexCoord[0] = gl_MultiTexCoord0;\r\n"
            + "    lmcoord = gl_TextureMatrix[1] * gl_MultiTexCoord1;\r\n"
            + "    gl_Position = ftransform();\r\n"
            + "}\r\n";
        String compositeFsh = "#version 120\r\n"
            + "#include \"/lib/common.glsl\"\r\n"
            + "#ifdef ENABLE_PTGI_COMPUTE\r\n"
            + "layout(local_size_x = 8, local_size_y = 8) in;\r\n"
            + "image2D ptgiBuffer;\r\n"
            + "#endif\r\n"
            + "uniform sampler2D gcolor;\r\n"
            + "varying vec4 texcoord, lmcoord;\r\n"
            + "void main() {\r\n"
            + "    vec4 invCheck = gl_ProjectionMatrixInverse * vec4(0.0, 0.0, 0.0, 1.0);\r\n"
            + "    float t = anvilProbeTint() + invCheck.w * 0.0;\r\n"
            + "    vec4 c = texture2D(gcolor, gl_TexCoord[0].st);\r\n"
            + "    gl_FragData[0] = vec4(c.rgb * t, c.a);\r\n"
            + "}\r\n"
            + "/* DRAWBUFFERS:02 */\r\n";
        String finalVsh = "#version 120\r\n"
            + "varying vec4 texcoord;\r\n"
            + "void main() {\r\n"
            + "    texcoord = gl_MultiTexCoord0;\r\n"
            + "    gl_Position = ftransform();\r\n"
            + "}\r\n";
        String finalFsh = "#version 120\r\n"
            + "uniform sampler2D gcolor;\r\n"
            + "varying vec4 texcoord;\r\n"
            + "void main() {\r\n"
            + "    gl_FragColor = texture2D(gcolor, texcoord.st);\r\n"
            + "}\r\n";

        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
            putEntry(zos, prefix + "lib/common.glsl", commonGlsl);
            putEntry(zos, prefix + "composite.vsh", compositeVsh);
            putEntry(zos, prefix + "composite.fsh", compositeFsh);
            putEntry(zos, prefix + "final.vsh", finalVsh);
            putEntry(zos, prefix + "final.fsh", finalFsh);
        }
        return zipPath;
    }

    private static void putEntry(ZipOutputStream zos, String name, String content) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    public static void assertNoWidgetOverlaps(Screen screen, String label) {
        List<AbstractWidget> widgets = new ArrayList<>();
        for (GuiEventListener child : screen.children()) {
            if (child instanceof AbstractWidget w && isWidgetVisible(w) && w.getWidth() > 0 && w.getHeight() > 0) {
                widgets.add(w);
            }
        }
        for (int i = 0; i < widgets.size(); i++) {
            AbstractWidget a = widgets.get(i);
            int ax1 = a.getX();
            int ay1 = a.getY();
            int ax2 = ax1 + a.getWidth();
            int ay2 = ay1 + a.getHeight();
            for (int j = i + 1; j < widgets.size(); j++) {
                AbstractWidget b = widgets.get(j);
                int bx1 = b.getX();
                int by1 = b.getY();
                int bx2 = bx1 + b.getWidth();
                int by2 = by1 + b.getHeight();
                if (ax1 < bx2 && ax2 > bx1 && ay1 < by2 && ay2 > by1) {
                    throw new AssertionError(
                        "Widget overlap on " + label + " at " + screen.width + "x" + screen.height
                            + ": '" + a.getMessage().getString() + "' [" + ax1 + "," + ay1 + "," + ax2 + "," + ay2 + "]"
                            + " vs '" + b.getMessage().getString() + "' [" + bx1 + "," + by1 + "," + bx2 + "," + by2 + "]"
                    );
                }
            }
        }
    }

    public static void verify4kUiAndActivateSeusProbe(Minecraft mc) throws IOException {
        Path gameDir = mc.gameDirectory.toPath();
        writeSeusProbeZip(gameDir);

        AnvilVideoSettingsScreen videoScreen = new AnvilVideoSettingsScreen(mc.gui.screen(), mc, mc.options);
        videoScreen.init(SCALE_4K_AUTO_WIDTH, SCALE_4K_AUTO_HEIGHT);
        assertNoWidgetOverlaps(videoScreen, "AnvilVideoSettingsScreen");

        AnvilShaderPacksScreen shaderScreen = new AnvilShaderPacksScreen(videoScreen);
        shaderScreen.init(SCALE_4K_AUTO_WIDTH, SCALE_4K_AUTO_HEIGHT);
        assertNoWidgetOverlaps(shaderScreen, "AnvilShaderPacksScreen");

        Button packButton = findButtonContaining(shaderScreen, SEUS_PROBE_ZIP_NAME);
        if (packButton == null) {
            throw new AssertionError("Missing shaderpack button for " + SEUS_PROBE_ZIP_NAME);
        }
        packButton.onPress(new MouseButtonInfo(0, 0));
        if (!SEUS_PROBE_ZIP_NAME.equals(shaderScreen.selectedPackName())) {
            throw new AssertionError(
                "Shaderpack selection reset after click/rebuild: expected="
                    + SEUS_PROBE_ZIP_NAME + " actual=" + shaderScreen.selectedPackName()
            );
        }

        Button applyButton = findButtonContaining(shaderScreen, "Apply");
        if (applyButton == null) {
            applyButton = findButtonContaining(shaderScreen, "\u9069\u7528");
        }
        if (applyButton == null) {
            throw new AssertionError("Missing Apply button on AnvilShaderPacksScreen");
        }
        applyButton.onPress(new MouseButtonInfo(0, 0));

        AnvilShaderPipelineController.PipelineStatus status = AnvilShaderPipelineController.status();
        if (status != AnvilShaderPipelineController.PipelineStatus.ACTIVE_PACK) {
            throw new AssertionError(
                "Expected SEUS probe shaderpack ACTIVE, got " + status
                    + " (reason=" + AnvilShaderPipelineController.fallbackReason() + ")"
            );
        }
        verifyNativePackAndSettingsUi(mc, videoScreen);
        verifyRealShaderpacksIfPresent(gameDir);
        mc.gui.setScreen(null);
    }

    public static void verifyNativePackAndSettingsUi(Minecraft mc, Screen videoScreen) throws IOException {
        AnvilShaderPacksScreen nativeScreen = new AnvilShaderPacksScreen(videoScreen);
        nativeScreen.init(SCALE_4K_AUTO_WIDTH, SCALE_4K_AUTO_HEIGHT);
        assertNoWidgetOverlaps(nativeScreen, "AnvilShaderPacksScreen(native)");

        Button nativeBtn = findButtonContaining(nativeScreen, AnvilNativePackLoader.BUILTIN_NATIVE_4K_DISPLAY);
        if (nativeBtn == null) {
            throw new AssertionError("Missing built-in shaderpack button for " + AnvilNativePackLoader.BUILTIN_NATIVE_4K_DISPLAY);
        }
        nativeBtn.onPress(new MouseButtonInfo(0, 0));
        if (!AnvilNativePackLoader.BUILTIN_NATIVE_4K_ID.equals(nativeScreen.selectedPackName())) {
            throw new AssertionError(
                "Expected native builtin selected, got " + nativeScreen.selectedPackName()
            );
        }

        Button applyBtn = findButtonContaining(nativeScreen, "Apply");
        if (applyBtn == null) {
            applyBtn = findButtonContaining(nativeScreen, "\u9069\u7528");
        }
        if (applyBtn == null) {
            throw new AssertionError("Missing Apply button on AnvilShaderPacksScreen(native)");
        }
        applyBtn.onPress(new MouseButtonInfo(0, 0));

        AnvilShaderPipelineController.PipelineStatus st = AnvilShaderPipelineController.status();
        String reason = AnvilShaderPipelineController.fallbackReason();
        CompiledShaderGraph graph = AnvilShaderPipelineController.activeGraph();
        if (st != AnvilShaderPipelineController.PipelineStatus.ACTIVE_PACK || (reason != null && !reason.isEmpty())) {
            throw new AssertionError("Built-in native pack failed activation: status=" + st + " reason=" + reason);
        }
        if (graph == null || graph.frontendKind() != PackFrontendKind.NATIVE) {
            throw new AssertionError("Built-in native pack expected NATIVE frontendKind, got " + graph);
        }

        AnvilShaderPackSettingsScreen settingsScreen = new AnvilShaderPackSettingsScreen(
            nativeScreen,
            null,
            AnvilNativePackLoader.BUILTIN_NATIVE_4K_ID
        );
        settingsScreen.init(SCALE_4K_AUTO_WIDTH, SCALE_4K_AUTO_HEIGHT);
        assertNoWidgetOverlaps(settingsScreen, "AnvilShaderPackSettingsScreen(native)");

        CompiledShaderGraph cinematic = AnvilNativePackLoader.loadBuiltin("CINEMATIC", java.util.Map.of());
        if (cinematic.shadowPass() == null || !cinematic.shadowPass().enabled()) {
            throw new AssertionError("Expected CINEMATIC preset to enable shadow pass");
        }
        AnvilShaderPipelineController.deactivatePack();
    }

    public static void verifyRealShaderpacksIfPresent(Path gameDir) {
        Path realDir = Path.of("/tmp/real-shaderpacks");
        if (!Files.isDirectory(realDir)) {
            return;
        }
        String[] packNames = {
            "SEUS-Renewed-v1.0.1-dry.zip",
            "BSL_v10.1.9.zip",
            "ComplementaryReimagined_r5.10.1.zip"
        };
        for (String name : packNames) {
            Path zip = realDir.resolve(name);
            if (!Files.isRegularFile(zip)) {
                continue;
            }
            AnvilShaderPipelineController.PipelineStatus st = AnvilShaderPipelineController.activatePack(zip);
            String reason = AnvilShaderPipelineController.fallbackReason();
            System.out.println("[AnvilE2E] Real pack " + name + " -> status=" + st + " reason=" + reason);
            if (st != AnvilShaderPipelineController.PipelineStatus.ACTIVE_PACK || (reason != null && !reason.isEmpty())) {
                throw new AssertionError(
                    "Real shaderpack " + name + " failed live GPU pipeline compile: status=" + st + " reason=" + reason
                );
            }
            CompiledShaderGraph g = AnvilShaderPipelineController.activeGraph();
            if (g == null || g.frontendKind() != PackFrontendKind.LEGACY_OPTIFINE) {
                throw new AssertionError(
                    "Real shaderpack " + name + " missing LEGACY_OPTIFINE activeGraph: " + g
                );
            }
            AnvilShaderPipelineController.deactivatePack();
        }
    }

    public static void cleanupSeusProbe(Minecraft mc, AnvilConfig originalConfig) {
        AnvilConfigHolder.setCurrentForTest(
            originalConfig.toBuilder()
                .selectedShaderpack("")
                .shadersEnabled(false)
                .build()
        );
        AnvilShaderPipelineController.deactivatePack();
        Path zipPath = mc.gameDirectory.toPath().resolve("shaderpacks").resolve(SEUS_PROBE_ZIP_NAME);
        try {
            Files.deleteIfExists(zipPath);
        } catch (IOException ignored) {
        }
        AnvilConfigHolder.setCurrentForTest(originalConfig);
    }

    public static int verifyClientRenderDistance(Minecraft mc) {
        int maxAllowed = AnvilOptionCatalog.maxRenderDistance();
        if (maxAllowed < 48) {
            throw new AssertionError(
                "Expected maxRenderDistance >= 48 under test heap, got " + maxAllowed
                    + " (maxMemory=" + Runtime.getRuntime().maxMemory() + ")"
            );
        }
        int originalRd = mc.options.renderDistance().get();
        try {
            mc.options.renderDistance().set(48);
            int actualRd = mc.options.renderDistance().get();
            if (actualRd != 48) {
                throw new AssertionError("Client options.renderDistance clamped to " + actualRd + " instead of 48");
            }
            return actualRd;
        } finally {
            mc.options.renderDistance().set(originalRd);
        }
    }

    public static int verifyServerViewDistance(MinecraftServer server) throws Exception {
        ChunkMap chunkMap = server.overworld().getChunkSource().chunkMap;
        Field f = ChunkMap.class.getDeclaredField("serverViewDistance");
        f.setAccessible(true);
        int prevServerVd = f.getInt(chunkMap);
        Method m = ChunkMap.class.getDeclaredMethod("setServerViewDistance", int.class);
        m.setAccessible(true);
        m.invoke(chunkMap, 48);
        int updatedServerVd = f.getInt(chunkMap);
        m.invoke(chunkMap, prevServerVd);
        if (updatedServerVd != 48) {
            throw new AssertionError("Server ChunkMap.serverViewDistance clamped to " + updatedServerVd + " instead of 48");
        }
        return updatedServerVd;
    }

    private static boolean isWidgetVisible(AbstractWidget widget) {
        try {
            Field f = AbstractWidget.class.getDeclaredField("visible");
            f.setAccessible(true);
            return f.getBoolean(widget);
        } catch (ReflectiveOperationException e) {
            return true;
        }
    }

    private static Button findButtonContaining(Screen screen, String needle) {
        for (GuiEventListener child : screen.children()) {
            if (child instanceof Button b && b.getMessage().getString().contains(needle)) {
                return b;
            }
        }
        return null;
    }
}
