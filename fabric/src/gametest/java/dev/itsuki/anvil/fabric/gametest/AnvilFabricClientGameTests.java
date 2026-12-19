package dev.itsuki.anvil.fabric.gametest;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceInfo;
import dev.itsuki.anvil.harness.client.AnvilClientHarnessRunner;
import dev.itsuki.anvil.harness.client.ClientSliceSuite;
import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.harness.client.DeterministicClientScene;
import dev.itsuki.anvil.harness.client.IntegrationE2eProbe;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotComparisonOptions;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

public final class AnvilFabricClientGameTests implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        runStrictParityTest(context);
    }

    private void runStrictParityTest(ClientGameTestContext context) {
        String requestedBackend = System.getProperty("anvil.client.graphicsBackend", "vulkan")
            .trim()
            .toLowerCase(Locale.ROOT);

        DeviceInfo deviceInfo = context.computeOnClient(mc -> {
            DeterministicClientScene.configureClientOptions(mc);
            return RenderSystem.getDevice().getDeviceInfo();
        });
        Path screenshotsDir = Path.of("anvil-client-screenshots", requestedBackend);

        try (TestSingleplayerContext singleplayer = context.worldBuilder().setUseConsistentSettings(true).create()) {
            TestServerConnection connection = singleplayer.getConnection();
            TestServerContext server = singleplayer.getServer();

            connection.waitForChunksDownload();

            DeterministicClientScene.SceneInfo sceneInfo = server.computeOnServer(mcServer -> {
                ServerLevel overworld = mcServer.overworld();
                ServerPlayer player = mcServer.getPlayerList().getPlayers().getFirst();
                return DeterministicClientScene.populateServerWorld(
                    overworld,
                    player,
                    Path.of("shaderpacks")
                );
            });

            connection.waitForClientboundPackets();
            context.runOnClient(DeterministicClientScene::configureClientOptions);
            connection.waitForServerboundPackets();
            connection.waitForClientboundPackets();
            connection.waitForChunksDownload();
            connection.waitForChunksRender();
            context.waitTicks(4);

            AnvilConfig preProbeConfig = AnvilConfigHolder.get();
            try {
                context.runOnClient(mc -> {
                    try {
                        IntegrationE2eProbe.verify4kUiAndActivateSeusProbe(mc);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
                context.waitTicks(3);
                context.runOnClient(mc -> IntegrationE2eProbe.cleanupSeusProbe(mc, preProbeConfig));
                context.runOnClient(IntegrationE2eProbe::verifyClientRenderDistance);
                server.runOnServer(mcServer -> {
                    try {
                        IntegrationE2eProbe.verifyServerViewDistance(mcServer);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
                connection.waitForClientboundPackets();
                connection.waitForChunksDownload();
                connection.waitForChunksRender();
                context.waitTicks(2);
            } finally {
                context.runOnClient(mc -> IntegrationE2eProbe.cleanupSeusProbe(mc, preProbeConfig));
            }

            FabricSliceContext initialCtx = new FabricSliceContext(
                context,
                connection,
                server,
                requestedBackend,
                deviceInfo,
                sceneInfo,
                null,
                screenshotsDir
            );

            AnvilClientHarnessRunner.runSpineAndDiscoveredSlices(
                initialCtx,
                vanillaRef -> new FabricSliceContext(
                    context,
                    connection,
                    server,
                    requestedBackend,
                    deviceInfo,
                    sceneInfo,
                    vanillaRef,
                    screenshotsDir
                )
            );
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Anvil client GameTest failed on backend " + requestedBackend, e);
        }

        context.waitForScreen(TitleScreen.class);
        boolean cleanTeardown = context.computeOnClient(mc -> mc.level == null);
        if (!cleanTeardown) {
            throw new AssertionError("Expected Minecraft.level == null after TestSingleplayerContext.close()");
        }
    }

    private static final class FabricSliceContext implements ClientSliceSuite.Context {
        private final ClientGameTestContext context;
        private final TestServerConnection connection;
        private final TestServerContext server;
        private final String requestedBackend;
        private final DeviceInfo deviceInfo;
        private final DeterministicClientScene.SceneInfo scene;
        private final NativeImage vanillaReference;
        private final Path screenshotsDir;

        private FabricSliceContext(
            ClientGameTestContext context,
            TestServerConnection connection,
            TestServerContext server,
            String requestedBackend,
            DeviceInfo deviceInfo,
            DeterministicClientScene.SceneInfo scene,
            NativeImage vanillaReference,
            Path screenshotsDir
        ) {
            this.context = context;
            this.connection = connection;
            this.server = server;
            this.requestedBackend = requestedBackend;
            this.deviceInfo = deviceInfo;
            this.scene = scene;
            this.vanillaReference = vanillaReference;
            this.screenshotsDir = screenshotsDir;
        }

        @Override
        public String requestedBackend() {
            return requestedBackend;
        }

        @Override
        public String activeBackendName() {
            return deviceInfo.backendName();
        }

        @Override
        public String deviceName() {
            return deviceInfo.name();
        }

        @Override
        public String driverInfo() {
            return deviceInfo.driverInfo();
        }

        @Override
        public DeterministicClientScene.SceneInfo scene() {
            return scene;
        }

        @Override
        public NativeImage vanillaReferenceScreenshot() {
            return vanillaReference;
        }

        @Override
        public void waitTick() {
            context.waitTick();
        }

        @Override
        public void waitTicks(int ticks) {
            context.waitTicks(ticks);
        }

        @Override
        public void waitForClient(Predicate<Minecraft> predicate) {
            context.waitFor(predicate);
        }

        @Override
        public void runOnClient(ClientSliceSuite.ThrowingConsumer<Minecraft> action) throws Exception {
            context.runOnClient(action::accept);
        }

        @Override
        public <T> T computeOnClient(ClientSliceSuite.ThrowingFunction<Minecraft, T> fn) throws Exception {
            return context.computeOnClient(fn::apply);
        }

        @Override
        public void runOnServer(ClientSliceSuite.ThrowingConsumer<MinecraftServer> action) throws Exception {
            server.runOnServer(action::accept);
        }

        @Override
        public <T> T computeOnServer(ClientSliceSuite.ThrowingFunction<MinecraftServer, T> fn) throws Exception {
            return server.computeOnServer(fn::apply);
        }

        @Override
        public void syncPackets() {
            connection.waitForServerboundPackets();
            connection.waitForClientboundPackets();
        }

        @Override
        public void invalidateAndAwaitChunks(int settleTicks) throws Exception {
            server.runOnServer(mcServer -> {
                ServerLevel overworld = mcServer.overworld();
                overworld.dimensionType().defaultClock().ifPresent(clock -> {
                    mcServer.clockManager().setPaused(clock, true);
                    mcServer.clockManager().setTotalTicks(clock, 6000L);
                });
                overworld.setRainLevel(0.0f);
                overworld.setThunderLevel(0.0f);
            });
            connection.waitForClientboundPackets();
            context.runOnClient(mc -> {
                DeterministicClientScene.configureClientOptions(mc);
                if (mc.level != null) {
                    mc.levelRenderer.invalidateCompiledGeometry(
                        mc.level,
                        mc.options,
                        mc.gameRenderer.mainCamera(),
                        mc.getBlockColors()
                    );
                    mc.levelExtractor.allChanged();
                }
            });
            connection.waitForServerboundPackets();
            connection.waitForClientboundPackets();
            context.waitTicks(2);
            connection.waitForChunksRender();
            context.waitFor(mc -> mc.levelRenderer.sectionRenderDispatcher().isQueueEmpty()
                && mc.levelRenderer.hasRenderedAllSections()
                && mc.levelExtractor.countRenderedSections() > 0);
            if (settleTicks > 0) {
                context.waitTicks(settleTicks);
            }
        }

        @Override
        public NativeImage captureScreenshot(String tag) throws Exception {
            Files.createDirectories(screenshotsDir);
            Path saved = context.takeScreenshot(
                TestScreenshotOptions.of(tag)
                    .disableCounterPrefix()
                    .withDeltaTicks(0.0f)
                    .withDestinationDir(screenshotsDir)
            );
            try (InputStream in = Files.newInputStream(saved)) {
                return NativeImage.read(in);
            }
        }

        @Override
        public void assertScreenshotEquals(NativeImage expected) {
            try (NativeImage opaque = ScreenshotParityValidator.toOpaqueRgbCopy(expected)) {
                context.assertScreenshotEquals(
                    TestScreenshotComparisonOptions.of(opaque).withDeltaTicks(0.0f)
                );
            }
        }

        @Override
        public Path reportPath(String sliceSlug) {
            return Path.of("anvil-bench-client-" + sliceSlug + "-fabric-" + requestedBackend + ".json");
        }
    }
}
