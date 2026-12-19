package dev.itsuki.anvil.client.culling;

import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.platform.PlatformBridge;
import java.util.function.Predicate;

public final class AnvilDynamicFpsController {
    private static final boolean DYNAMIC_FPS_LOADED = shouldYieldToLoadedMod(PlatformBridge.current()::isModLoaded);

    private AnvilDynamicFpsController() {}

    static boolean shouldYieldToLoadedMod(Predicate<String> isModLoaded) {
        return isModLoaded.test("dynamic_fps");
    }

    public static boolean isDynamicFpsLoaded() {
        return DYNAMIC_FPS_LOADED;
    }

    private static int configuredMinimizedFps() {
        return Math.max(1, AnvilConfigHolder.get().minimizedFps());
    }

    private static int configuredUnfocusedFps() {
        return Math.max(1, AnvilConfigHolder.get().unfocusedFps());
    }

    private static int configuredHoveredFps() {
        return Math.max(1, AnvilConfigHolder.get().hoveredFps());
    }

    public static boolean isBypassed() {
        return DYNAMIC_FPS_LOADED
            || System.getProperty("fabric.client.gametest") != null
            || Boolean.getBoolean("anvil.client.disableDynamicFps")
            || !AnvilConfigHolder.get().dynamicFpsEnabled()
            || !ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
    }

    public static int resolveFramerateLimit(
        int userFramerateLimit,
        int vanillaLimit,
        boolean iconified,
        boolean focused
    ) {
        return resolveFramerateLimit(userFramerateLimit, vanillaLimit, iconified, focused, false);
    }

    public static int resolveFramerateLimit(
        int userFramerateLimit,
        int vanillaLimit,
        boolean iconified,
        boolean focused,
        boolean hovered
    ) {
        if (isBypassed()) {
            return vanillaLimit;
        }
        AnvilConfig cfg = AnvilConfigHolder.get();
        return evaluateLimit(
            userFramerateLimit,
            vanillaLimit,
            iconified,
            focused,
            hovered,
            true,
            false,
            false,
            cfg.minimizedFps(),
            cfg.unfocusedFps(),
            cfg.hoveredFps()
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
        return evaluateLimit(
            userFramerateLimit,
            vanillaLimit,
            iconified,
            focused,
            false,
            clientCullingActive,
            disableDynamicFpsProperty,
            clientGameTestActive,
            minimizedFps,
            unfocusedFps,
            unfocusedFps
        );
    }

    public static int evaluateLimit(
        int userFramerateLimit,
        int vanillaLimit,
        boolean iconified,
        boolean focused,
        boolean hovered,
        boolean clientCullingActive,
        boolean disableDynamicFpsProperty,
        boolean clientGameTestActive,
        int minimizedFps,
        int unfocusedFps,
        int hoveredFps
    ) {
        if (clientGameTestActive || disableDynamicFpsProperty || !clientCullingActive) {
            return vanillaLimit;
        }
        int safeMinimized = Math.max(1, minimizedFps);
        int safeUnfocused = Math.max(1, unfocusedFps);
        int safeHovered = Math.max(1, hoveredFps);
        if (iconified) {
            int base = userFramerateLimit > 0 ? userFramerateLimit : vanillaLimit;
            return Math.min(base, safeMinimized);
        }
        if (!focused) {
            return Math.min(vanillaLimit, hovered ? safeHovered : safeUnfocused);
        }
        return vanillaLimit;
    }
}
