package dev.itsuki.anvil.client.gui;

import com.mojang.blaze3d.platform.Window;
import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import net.minecraft.client.Minecraft;

public final class AnvilUnfocusedAudioController {
    private AnvilUnfocusedAudioController() {}

    public static float currentMultiplier() {
        AnvilConfig cfg = AnvilConfigHolder.get();
        if (!cfg.dynamicFpsEnabled() || cfg.unfocusedVolumePercent() >= 100) {
            return 1.0F;
        }
        if (System.getProperty("fabric.client.gametest") != null) {
            return 1.0F;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return 1.0F;
        }
        Window window = mc.getWindow();
        if (window == null) {
            return 1.0F;
        }
        return resolveMultiplier(cfg.dynamicFpsEnabled(), window.isFocused(), cfg.unfocusedVolumePercent());
    }

    public static float resolveMultiplier(boolean dynamicFpsEnabled, boolean focused, int unfocusedVolumePercent) {
        if (!dynamicFpsEnabled || focused) {
            return 1.0F;
        }
        int clamped = Math.max(0, Math.min(100, unfocusedVolumePercent));
        return clamped / 100.0F;
    }
}
