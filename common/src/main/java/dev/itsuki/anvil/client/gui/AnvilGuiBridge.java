package dev.itsuki.anvil.client.gui;

import dev.itsuki.anvil.client.shader.AnvilShaderPipelineController;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;

public final class AnvilGuiBridge {
    private static volatile Function<Screen, Screen> shaderScreenFactory = AnvilShaderPipelineController::createShaderPacksScreen;
    private static final ThreadLocal<Boolean> FORCE_VANILLA_VIDEO = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private AnvilGuiBridge() {}

    public static void registerShaderScreenFactory(Function<Screen, Screen> factory) {
        shaderScreenFactory = factory;
    }

    public static boolean hasShaderScreenFactory() {
        return shaderScreenFactory != null;
    }

    public static boolean openShaderPacksScreen(Minecraft minecraft, Screen parent) {
        Function<Screen, Screen> factory = shaderScreenFactory;
        if (factory == null) {
            factory = AnvilShaderPipelineController::createShaderPacksScreen;
        }
        if (minecraft == null) {
            return false;
        }
        Screen target = factory.apply(parent);
        if (target == null) {
            return false;
        }
        minecraft.gui.setScreen(target);
        return true;
    }

    public static void openVanillaVideoSettings(Minecraft minecraft, Screen parent) {
        if (minecraft == null) {
            return;
        }
        FORCE_VANILLA_VIDEO.set(Boolean.TRUE);
        try {
            minecraft.gui.setScreen(new VideoSettingsScreen(parent, minecraft, minecraft.options));
        } finally {
            FORCE_VANILLA_VIDEO.set(Boolean.FALSE);
        }
    }

    public static boolean isForcingVanillaVideoSettings() {
        return Boolean.TRUE.equals(FORCE_VANILLA_VIDEO.get());
    }

    public static void triggerReloadIfChunkOptionsChanged(Minecraft minecraft, boolean chunkChanged) {
        if (chunkChanged && minecraft != null && minecraft.levelRenderer != null) {
            if (minecraft.level != null && minecraft.gameRenderer != null) {
                minecraft.levelRenderer.invalidateCompiledGeometry(
                    minecraft.level,
                    minecraft.options,
                    minecraft.gameRenderer.mainCamera(),
                    minecraft.getBlockColors()
                );
            }
        }
    }

    public static void ensureConfigLoaded(Minecraft minecraft) {
        if (AnvilConfigHolder.configPath() == null && minecraft != null && minecraft.gameDirectory != null) {
            AnvilConfigHolder.initialize(minecraft.gameDirectory.toPath());
        }
    }
}
