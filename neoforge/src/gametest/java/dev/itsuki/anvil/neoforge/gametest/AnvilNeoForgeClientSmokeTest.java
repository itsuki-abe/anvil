package dev.itsuki.anvil.neoforge.gametest;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceInfo;
import dev.itsuki.anvil.client.chunkrender.AnvilChunkRenderBridge;
import dev.itsuki.anvil.client.chunkrender.ChunkRenderStatsSnapshot;
import dev.itsuki.anvil.client.chunkrender.TerrainMesherStatsSnapshot;
import dev.itsuki.anvil.client.gui.AnvilVideoSettingsScreen;
import dev.itsuki.anvil.client.shader.AnvilShaderPacksScreen;
import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.harness.client.DeterministicClientScene;
import dev.itsuki.anvil.harness.client.IntegrationE2eProbe;
import dev.itsuki.anvil.module.AnvilModuleDescriptor;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.ModuleState;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;

final class AnvilNeoForgeClientSmokeTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilNeoForgeClientSmokeTest");
    private static final int MAX_TOTAL_TICKS = 1200;

    private enum Phase {
        WAIT_TITLE,
        OPEN_VIDEO_SCREEN,
        OPEN_SHADER_SCREEN,
        CREATE_WORLD,
        WAIT_WORLD_READY,
        POPULATE_AND_DEFER_ALWAYS,
        CHECK_DEFER_NEARBY,
        CHECK_DEFER_OFF_AND_REPORT,
        RUN_E2E_PROBE,
        DONE
    }

    private final String requestedBackend;
    private Phase phase = Phase.WAIT_TITLE;
    private int totalTicks;
    private int phaseTicks;
    private boolean finished;
    private AnvilConfig originalConfig;
    private final AtomicBoolean serverPopulated = new AtomicBoolean(false);
    private final AtomicReference<Throwable> asyncFailure = new AtomicReference<>();
    private int activeClientModules;
    private boolean mixinAuditPassed;
    private boolean videoScreenOpened;
    private boolean shaderScreenOpened;
    private boolean e2eSeusUiVerified;
    private boolean e2eRd48Verified;
    private final AtomicBoolean e2eServerRd48Done = new AtomicBoolean(false);
    private int maxRenderedSections;
    private long terrainMesherCompiledSections;
    private long terrainMesherQuadsEmitted;
    private long visgraphsResolved;
    private String deviceName = "unknown";
    private String activeBackend = "unknown";

    private AnvilNeoForgeClientSmokeTest() {
        this.requestedBackend = System.getProperty("anvil.client.graphicsBackend", "vulkan")
            .trim()
            .toLowerCase(Locale.ROOT);
    }

    static void register() {
        AnvilNeoForgeClientSmokeTest runner = new AnvilNeoForgeClientSmokeTest();
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> runner.onClientTick());
    }

    private void onClientTick() {
        if (finished) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        totalTicks++;
        phaseTicks++;
        if (totalTicks > MAX_TOTAL_TICKS) {
            fail("Timed out in phase " + phase + " after " + totalTicks + " client ticks", null);
            return;
        }
        Throwable pending = asyncFailure.get();
        if (pending != null) {
            fail("Integrated server task failed in phase " + phase, pending);
            return;
        }

        try {
            tickPhase(mc);
        } catch (Throwable t) {
            fail("NeoForge client smoke test failed in phase " + phase, t);
        }
    }

    private void tickPhase(Minecraft mc) throws IOException {
        switch (phase) {
            case WAIT_TITLE -> {
                if (mc.options != null && mc.options.onboardAccessibility) {
                    mc.options.onboardAccessibility = false;
                }
                if (mc.gui.screen() != null && !(mc.gui.screen() instanceof TitleScreen) && mc.gui.screen().getClass().getSimpleName().contains("Onboarding")) {
                    mc.gui.setScreen(new TitleScreen());
                }
                if (phaseTicks == 20) {
                    LOGGER.info("WAIT_TITLE screen={}", mc.gui.screen());
                }
                if (mc.gui.screen() instanceof TitleScreen && phaseTicks >= 2) {
                    DeviceInfo info = RenderSystem.getDevice().getDeviceInfo();
                    this.deviceName = info.name();
                    this.activeBackend = info.backendName();
                    LOGGER.info(
                        "NeoForge client ready (requestedBackend={}, activeBackend={}, device={})",
                        requestedBackend,
                        activeBackend,
                        deviceName
                    );

                    MixinEnvironment.getCurrentEnvironment().audit();
                    this.mixinAuditPassed = true;
                    LOGGER.info("MixinEnvironment audit passed with zero errors");

                    List<AnvilModuleDescriptor> snapshot = ModuleRegistry.global().snapshot();
                    int activeCount = 0;
                    for (AnvilModuleDescriptor desc : snapshot) {
                        if (desc == null || desc.state() != ModuleState.ACTIVE_NATIVE) {
                            throw new AssertionError("Module is not ACTIVE_NATIVE: " + desc);
                        }
                        activeCount++;
                    }
                    this.activeClientModules = activeCount;
                    if (activeCount != 10) {
                        throw new AssertionError("Expected 10 ACTIVE_NATIVE modules, got " + activeCount);
                    }

                    AnvilChunkRenderBridge.resetRecordedStats();
                    AnvilChunkRenderBridge.setRecordStats(true);
                    DeterministicClientScene.configureClientOptions(mc);
                    this.originalConfig = AnvilConfigHolder.get();
                    mc.gui.setScreen(new AnvilVideoSettingsScreen(mc.gui.screen(), mc, mc.options));
                    transition(Phase.OPEN_VIDEO_SCREEN);
                }
            }
            case OPEN_VIDEO_SCREEN -> {
                if (!(mc.gui.screen() instanceof AnvilVideoSettingsScreen)) {
                    throw new AssertionError("Expected AnvilVideoSettingsScreen, got " + mc.gui.screen());
                }
                this.videoScreenOpened = true;
                mc.gui.setScreen(new AnvilShaderPacksScreen(mc.gui.screen()));
                transition(Phase.OPEN_SHADER_SCREEN);
            }
            case OPEN_SHADER_SCREEN -> {
                if (!(mc.gui.screen() instanceof AnvilShaderPacksScreen)) {
                    throw new AssertionError("Expected AnvilShaderPacksScreen, got " + mc.gui.screen());
                }
                this.shaderScreenOpened = true;
                mc.gui.setScreen(null);
                transition(Phase.CREATE_WORLD);
            }
            case CREATE_WORLD -> {
                String worldName = "anvil_nf_smoke_" + requestedBackend + "_" + System.currentTimeMillis();
                LevelSettings settings = new LevelSettings(
                    worldName,
                    GameType.CREATIVE,
                    LevelSettings.DifficultySettings.DEFAULT,
                    true,
                    net.minecraft.world.level.WorldDataConfiguration.DEFAULT
                );
                WorldOptions worldOptions = new WorldOptions(123456789L, false, false);
                mc.createWorldOpenFlows().createFreshLevel(
                    worldName,
                    settings,
                    worldOptions,
                    WorldPresets::createTestWorldDimensions,
                    new TitleScreen()
                );
                transition(Phase.WAIT_WORLD_READY);
            }
            case WAIT_WORLD_READY -> {
                IntegratedServer server = mc.getSingleplayerServer();
                if (mc.level != null && mc.player != null && server != null && !server.getPlayerList().getPlayers().isEmpty()) {
                    DeterministicClientScene.configureClientOptions(mc);
                    AnvilConfigHolder.setCurrentForTest(
                        originalConfig.toBuilder().deferChunkUpdates(AnvilConfig.DeferMode.ALWAYS).build()
                    );
                    server.execute(() -> {
                        try {
                            ServerLevel overworld = server.overworld();
                            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
                            DeterministicClientScene.populateServerWorld(
                                overworld,
                                player,
                                Path.of("shaderpacks")
                            );
                            BlockPos base = player.blockPosition().offset(2, 0, 2);
                            overworld.setBlock(base, Blocks.SHULKER_BOX.defaultBlockState(), 3);
                            overworld.setBlock(base.east(), Blocks.CHEST.defaultBlockState(), 3);
                            serverPopulated.set(true);
                        } catch (Throwable t) {
                            asyncFailure.set(t);
                        }
                    });
                    transition(Phase.POPULATE_AND_DEFER_ALWAYS);
                }
            }
            case POPULATE_AND_DEFER_ALWAYS -> {
                if (serverPopulated.get() && phaseTicks == 3) {
                    mc.levelRenderer.invalidateCompiledGeometry(
                        mc.level,
                        mc.options,
                        mc.gameRenderer.mainCamera(),
                        mc.getBlockColors()
                    );
                    mc.levelExtractor.allChanged();
                }
                if (serverPopulated.get() && phaseTicks >= 12) {
                    maxRenderedSections = Math.max(maxRenderedSections, mc.levelExtractor.countRenderedSections());
                    AnvilConfigHolder.setCurrentForTest(
                        originalConfig.toBuilder().deferChunkUpdates(AnvilConfig.DeferMode.NEARBY).build()
                    );
                    mc.levelRenderer.invalidateCompiledGeometry(
                        mc.level,
                        mc.options,
                        mc.gameRenderer.mainCamera(),
                        mc.getBlockColors()
                    );
                    mc.levelExtractor.allChanged();
                    transition(Phase.CHECK_DEFER_NEARBY);
                }
            }
            case CHECK_DEFER_NEARBY -> {
                maxRenderedSections = Math.max(maxRenderedSections, mc.levelExtractor.countRenderedSections());
                if (phaseTicks >= 10) {
                    AnvilConfigHolder.setCurrentForTest(
                        originalConfig.toBuilder().deferChunkUpdates(AnvilConfig.DeferMode.NEVER).build()
                    );
                    mc.levelRenderer.invalidateCompiledGeometry(
                        mc.level,
                        mc.options,
                        mc.gameRenderer.mainCamera(),
                        mc.getBlockColors()
                    );
                    mc.levelExtractor.allChanged();
                    transition(Phase.CHECK_DEFER_OFF_AND_REPORT);
                }
            }
            case CHECK_DEFER_OFF_AND_REPORT -> {
                maxRenderedSections = Math.max(maxRenderedSections, mc.levelExtractor.countRenderedSections());
                if (phaseTicks >= 12 && maxRenderedSections > 0 && mc.levelRenderer.sectionRenderDispatcher().isQueueEmpty()) {
                    if (maxRenderedSections <= 0) {
                        throw new AssertionError("Expected >0 rendered sections, got " + maxRenderedSections);
                    }
                    ChunkRenderStatsSnapshot crStats = AnvilChunkRenderBridge.snapshotRecordedStats();
                    TerrainMesherStatsSnapshot tmStats = AnvilChunkRenderBridge.snapshotRecordedMesherStats();
                    terrainMesherCompiledSections = tmStats.sectionsCompiled();
                    terrainMesherQuadsEmitted = tmStats.quadsEmitted();
                    visgraphsResolved = crStats.visgraphsResolved();
                    if (terrainMesherCompiledSections <= 0L || terrainMesherQuadsEmitted <= 0L) {
                        throw new AssertionError("Expected positive native terrain mesher stats, got " + tmStats + " / " + crStats);
                    }
                    IntegrationE2eProbe.verify4kUiAndActivateSeusProbe(mc);
                    this.e2eSeusUiVerified = true;
                    transition(Phase.RUN_E2E_PROBE);
                } else if (phaseTicks >= 80) {
                    if (maxRenderedSections <= 0) {
                        throw new AssertionError("Timed out waiting for rendered sections (queue empty="
                            + mc.levelRenderer.sectionRenderDispatcher().isQueueEmpty() + ")");
                    }
                    ChunkRenderStatsSnapshot crStats = AnvilChunkRenderBridge.snapshotRecordedStats();
                    TerrainMesherStatsSnapshot tmStats = AnvilChunkRenderBridge.snapshotRecordedMesherStats();
                    terrainMesherCompiledSections = tmStats.sectionsCompiled();
                    terrainMesherQuadsEmitted = tmStats.quadsEmitted();
                    visgraphsResolved = crStats.visgraphsResolved();
                    if (terrainMesherCompiledSections <= 0L || terrainMesherQuadsEmitted <= 0L) {
                        throw new AssertionError("Expected positive native terrain mesher stats, got " + tmStats + " / " + crStats);
                    }
                    IntegrationE2eProbe.verify4kUiAndActivateSeusProbe(mc);
                    this.e2eSeusUiVerified = true;
                    transition(Phase.RUN_E2E_PROBE);
                }
            }
            case RUN_E2E_PROBE -> {
                if (phaseTicks == 3) {
                    IntegrationE2eProbe.cleanupSeusProbe(mc, originalConfig);
                    IntegrationE2eProbe.verifyClientRenderDistance(mc);
                    IntegratedServer server = mc.getSingleplayerServer();
                    if (server == null) {
                        throw new AssertionError("Expected non-null IntegratedServer during RD=48 E2E check");
                    }
                    server.execute(() -> {
                        try {
                            IntegrationE2eProbe.verifyServerViewDistance(server);
                            e2eServerRd48Done.set(true);
                        } catch (Throwable t) {
                            asyncFailure.set(t);
                        }
                    });
                } else if (phaseTicks > 3 && e2eServerRd48Done.get()) {
                    this.e2eRd48Verified = true;
                    AnvilConfigHolder.setCurrentForTest(originalConfig);
                    writeReport();
                    LOGGER.info(
                        "NeoForge client smoke test PASSED (backend={}, device={}, activeModules={}, renderedSections={}, meshedSections={}, e2eSeusUi={}, e2eRd48={})",
                        activeBackend,
                        deviceName,
                        activeClientModules,
                        maxRenderedSections,
                        terrainMesherCompiledSections,
                        e2eSeusUiVerified,
                        e2eRd48Verified
                    );
                    this.finished = true;
                    this.phase = Phase.DONE;
                    mc.stop();
                }
            }
            case DONE -> {
            }
        }
    }

    private void transition(Phase next) {
        this.phase = next;
        this.phaseTicks = 0;
    }

    private void writeReport() throws IOException {
        Path reportPath = Path.of("anvil-bench-client-smoke-neoforge-" + requestedBackend + ".json");
        String json = "{\n"
            + "  \"loader\": \"neoforge\",\n"
            + "  \"slice\": \"smoke\",\n"
            + "  \"requested_backend\": \"" + escape(requestedBackend) + "\",\n"
            + "  \"active_backend\": \"" + escape(activeBackend) + "\",\n"
            + "  \"device_name\": \"" + escape(deviceName) + "\",\n"
            + "  \"error_count\": 0,\n"
            + "  \"mixin_audit_passed\": " + mixinAuditPassed + ",\n"
            + "  \"video_screen_opened\": " + videoScreenOpened + ",\n"
            + "  \"shader_screen_opened\": " + shaderScreenOpened + ",\n"
            + "  \"e2e_seus_ui_verified\": " + e2eSeusUiVerified + ",\n"
            + "  \"e2e_rd48_verified\": " + e2eRd48Verified + ",\n"
            + "  \"defer_modes_tested\": [\"ALWAYS\", \"NEARBY\", \"OFF\"],\n"
            + "  \"work_counters\": {\n"
            + "    \"active_client_modules\": " + activeClientModules + ",\n"
            + "    \"rendered_sections\": " + maxRenderedSections + ",\n"
            + "    \"terrain_meshed_sections\": " + terrainMesherCompiledSections + ",\n"
            + "    \"terrain_quads_emitted\": " + terrainMesherQuadsEmitted + ",\n"
            + "    \"visgraphs_resolved\": " + visgraphsResolved + "\n"
            + "  }\n"
            + "}\n";
        Files.writeString(reportPath, json, StandardCharsets.UTF_8);
    }

    private static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private void fail(String message, Throwable cause) {
        this.finished = true;
        if (cause != null) {
            LOGGER.error(message, cause);
            System.err.println("[AnvilNeoForgeClientSmokeTest] FAIL: " + message + ": " + cause);
            cause.printStackTrace(System.err);
        } else {
            LOGGER.error(message);
            System.err.println("[AnvilNeoForgeClientSmokeTest] FAIL: " + message);
        }
        if (originalConfig != null) {
            AnvilConfigHolder.setCurrentForTest(originalConfig);
        }
        Runtime.getRuntime().halt(1);
    }
}
