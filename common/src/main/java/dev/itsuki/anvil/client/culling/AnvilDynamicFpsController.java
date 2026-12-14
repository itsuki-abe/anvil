package dev.itsuki.anvil.client.culling;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.platform.PlatformBridge;
import java.util.function.Predicate;

public final class AnvilDynamicFpsController {
    private static final int DEFAULT_MINIMIZED_FPS = 1;
    private static final int DEFAULT_UNFOCUSED_FPS = 15;
    private static final boolean DYNAMIC_FPS_LOADED = shouldYieldToLoadedMod(PlatformBridge.current()::isModLoaded);

    private AnvilDynamicFpsController() {}

    static boolean shouldYieldToLoadedMod(Predicate<String> isModLoaded) {
        return isModLoaded.test("dynamic_fps");
    }

    public static boolean isDynamicFpsLoaded() {
        return DYNAMIC_FPS_LOADED;
    }

    private static int configuredMinimizedFps() {
        return Math.max(1, Integer.getInteger("anvil.client.minimizedFps", DEFAULT_MINIMIZED_FPS));
    }

    private static int configuredUnfocusedFps() {
        return Math.max(1, Integer.getInteger("anvil.client.unfocusedFps", DEFAULT_UNFOCUSED_FPS));
    }

    public static boolean isBypassed() {
        return DYNAMIC_FPS_LOADED
            || System.getProperty("fabric.client.gametest") != null
            || Boolean.getBoolean("anvil.client.disableDynamicFps")
            || !ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
    }

    public static int resolveFramerateLimit(
        int userFramerateLimit,
        int vanillaLimit,
        boolean iconified,
        boolean focused
    ) {
        if (isBypassed()) {
            return vanillaLimit;
        }
        return evaluateLimit(
            userFramerateLimit,
            vanillaLimit,
            iconified,
            focused,
            true,
            false,
            false,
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
