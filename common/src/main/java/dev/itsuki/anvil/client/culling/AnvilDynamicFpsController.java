package dev.itsuki.anvil.client.culling;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;

public final class AnvilDynamicFpsController {
    public static final int DEFAULT_MINIMIZED_FPS = 1;
    public static final int DEFAULT_UNFOCUSED_FPS = 15;

    private AnvilDynamicFpsController() {}

    public static int configuredMinimizedFps() {
        return Math.max(1, Integer.getInteger("anvil.client.minimizedFps", DEFAULT_MINIMIZED_FPS));
    }

    public static int configuredUnfocusedFps() {
        return Math.max(1, Integer.getInteger("anvil.client.unfocusedFps", DEFAULT_UNFOCUSED_FPS));
    }

    public static boolean isBypassed() {
        return System.getProperty("fabric.client.gametest") != null
            || Boolean.getBoolean("anvil.client.disableDynamicFps")
            || !ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
    }

    public static int resolveFramerateLimit(
        int userFramerateLimit,
        int vanillaLimit,
        boolean iconified,
        boolean focused
    ) {
        return evaluateLimit(
            userFramerateLimit,
            vanillaLimit,
            iconified,
            focused,
            ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING),
            Boolean.getBoolean("anvil.client.disableDynamicFps"),
            System.getProperty("fabric.client.gametest") != null,
            configuredMinimizedFps(),
            configuredUnfocusedFps()
        );
    }

    public static int evaluateLimit(
        int userFramerateLimit,
        int vanillaLimit,
        boolean iconified,
        boolean focused,
        boolean clientCullingActive,
        boolean disableDynamicFpsProperty,
        boolean clientGameTestActive,
        int minimizedFps,
        int unfocusedFps
    ) {
        if (clientGameTestActive || disableDynamicFpsProperty || !clientCullingActive) {
            return vanillaLimit;
        }
        int safeMinimized = Math.max(1, minimizedFps);
        int safeUnfocused = Math.max(1, unfocusedFps);
        if (iconified) {
            int base = userFramerateLimit > 0 ? userFramerateLimit : vanillaLimit;
            return Math.min(base, safeMinimized);
        }
        if (!focused) {
            return Math.min(vanillaLimit, safeUnfocused);
        }
        return vanillaLimit;
    }
}
