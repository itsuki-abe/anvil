package dev.itsuki.anvil.client.gui;

import dev.itsuki.anvil.client.gui.AnvilOptionEntry.Tab;
import dev.itsuki.anvil.config.AnvilConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.AttackIndicatorStatus;

public final class AnvilOptionCatalog {
    private static final long HIGH_MEMORY_THRESHOLD_BYTES = 3_500_000_000L;
    private static final List<AnvilOptionEntry> ENTRIES = buildAll();

    private AnvilOptionCatalog() {}

    public static int maxRenderDistance() {
        return maxRenderDistanceForMemory(Runtime.getRuntime().maxMemory());
    }

    public static int maxRenderDistanceForMemory(long maxMemoryBytes) {
        return maxMemoryBytes >= HIGH_MEMORY_THRESHOLD_BYTES ? 64 : 32;
    }

    public static String tabKey(Tab tab) {
        return "anvil.tab." + tab.name().toLowerCase(Locale.ROOT);
    }

    public static String tabShortFallback(Tab tab) {
        return switch (tab) {
            case GENERAL -> "Gen";
            case QUALITY -> "Qual";
            case PERFORMANCE -> "Perf";
            case ADVANCED -> "Adv";
            case EXTRAS -> "HUD";
        };
    }

    public static String optionKey(AnvilOptionEntry entry) {
        String slug = entry.label().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
        if (slug.startsWith("_")) {
            slug = slug.substring(1);
        }
        if (slug.endsWith("_")) {
            slug = slug.substring(0, slug.length() - 1);
        }
        return "anvil.option." + slug;
    }

    public static String optionTooltipKey(AnvilOptionEntry entry) {
        return optionKey(entry) + ".tooltip";
    }

    public static List<AnvilOptionEntry> all() {
        return ENTRIES;
    }

    public static List<AnvilOptionEntry> filter(Tab activeTab, String searchQuery) {
        String q = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        List<AnvilOptionEntry> out = new ArrayList<>();
        for (AnvilOptionEntry entry : ENTRIES) {
            if (!q.isEmpty()) {
                if (entry.matchesQuery(q)) {
                    out.add(entry);
                }
            } else if (entry.tab() == activeTab) {
                out.add(entry);
            }
        }
        return out;
    }

    private static List<AnvilOptionEntry> buildAll() {
        List<AnvilOptionEntry> list = new ArrayList<>();

        list.add(AnvilOptionEntry.intSlider(
            Tab.GENERAL, "Render Distance", "Number of chunks visible around the player",
            false, 2, maxRenderDistance(), 1,
            ctx -> ctx.options().renderDistance().get(),
            (ctx, v) -> ctx.options().renderDistance().set(v),
            n -> n.intValue() + " chunks"
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.GENERAL, "Simulation Distance", "Distance in chunks where entities and blocks tick",
            false, 5, 32, 1,
            ctx -> ctx.options().simulationDistance().get(),
            (ctx, v) -> ctx.options().simulationDistance().set(v),
            n -> n.intValue() + " chunks"
        ));
        list.add(AnvilOptionEntry.doubleSlider(
            Tab.GENERAL, "Brightness", "Gamma adjustment for world lighting",
            false, 0.0D, 1.0D, 0.05D,
            ctx -> ctx.options().gamma().get(),
            (ctx, v) -> ctx.options().gamma().set(v),
            n -> Math.round(n.doubleValue() * 100.0D) + "%"
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.GENERAL, "GUI Scale", "Interface scale factor (0 = Auto)",
            false, 0, 6, 1,
            ctx -> ctx.options().guiScale().get(),
            (ctx, v) -> ctx.options().guiScale().set(v),
            n -> n.intValue() == 0 ? "Auto" : n.intValue() + "x"
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.GENERAL, "Fullscreen", "Toggle fullscreen window mode",
            false,
            ctx -> ctx.options().fullscreen().get(),
            (ctx, v) -> ctx.options().fullscreen().set(v)
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.GENERAL, "VSync", "Synchronize frame rate with monitor refresh",
            false,
            ctx -> ctx.options().enableVsync().get(),
            (ctx, v) -> ctx.options().enableVsync().set(v)
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.GENERAL, "Max Framerate", "Target frame rate cap (260 = Unlimited)",
            false, 10, 260, 10,
            ctx -> ctx.options().framerateLimit().get(),
            (ctx, v) -> ctx.options().framerateLimit().set(v),
            n -> n.intValue() >= 260 ? "Unlimited" : n.intValue() + " fps"
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.GENERAL, "View Bobbing", "Toggle camera bobbing while walking",
            false,
            ctx -> ctx.options().bobView().get(),
            (ctx, v) -> ctx.options().bobView().set(v)
        ));
        list.add(AnvilOptionEntry.cycle(
            Tab.GENERAL, "Attack Indicator", "Where to show attack cooldown indicator",
            false,
            ctx -> formatAttackIndicator(ctx.options().attackIndicator().get()),
            (ctx, d) -> {
                AttackIndicatorStatus[] vals = AttackIndicatorStatus.values();
                AttackIndicatorStatus cur = ctx.options().attackIndicator().get();
                int idx = Math.floorMod(cur.ordinal() + d, vals.length);
                ctx.options().attackIndicator().set(vals[idx]);
            }
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.GENERAL, "Autosave Indicator", "Display icon when saving the world",
            false,
            ctx -> ctx.options().showAutosaveIndicator().get(),
            (ctx, v) -> ctx.options().showAutosaveIndicator().set(v)
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.GENERAL, "Fast Quit", "Return to title screen while singleplayer saves asynchronously",
            false,
            ctx -> ctx.draft().build().fastQuitEnabled(),
            (ctx, v) -> ctx.draft().fastQuitEnabled(v)
        ));

        list.add(AnvilOptionEntry.bool(
            Tab.QUALITY, "Cutout Leaves", "Vanilla alpha-tested leaf rendering",
            true,
            ctx -> ctx.options().cutoutLeaves().get(),
            (ctx, v) -> ctx.options().cutoutLeaves().set(v)
        ));
        list.add(AnvilOptionEntry.cycle(
            Tab.QUALITY, "Leaves Quality", "Override leaf transparency mode (DEFAULT, FANCY, FAST)",
            true,
            ctx -> ctx.draft().build().leavesQuality().name(),
            (ctx, d) -> {
                AnvilConfig.LeavesQuality[] vals = AnvilConfig.LeavesQuality.values();
                int idx = Math.floorMod(ctx.draft().build().leavesQuality().ordinal() + d, vals.length);
                ctx.draft().leavesQuality(vals[idx]);
            }
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.QUALITY, "Cull Interior Leaves", "Hide faces between adjacent leaf blocks",
            true,
            ctx -> ctx.draft().build().cullInteriorLeaves(),
            (ctx, v) -> ctx.draft().cullInteriorLeaves(v)
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.QUALITY, "Smooth Lighting", "Enable ambient occlusion on terrain",
            true,
            ctx -> ctx.options().ambientOcclusion().get(),
            (ctx, v) -> ctx.options().ambientOcclusion().set(v)
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.QUALITY, "Biome Blend", "Radius for blending biome colors smoothly",
            true, 0, 7, 1,
            ctx -> ctx.options().biomeBlendRadius().get(),
            (ctx, v) -> ctx.options().biomeBlendRadius().set(v),
            n -> {
                int s = n.intValue() * 2 + 1;
                return s + "x" + s;
            }
        ));
        list.add(AnvilOptionEntry.doubleSlider(
            Tab.QUALITY, "Entity Distance", "Multiplier for entity rendering distance",
            false, 0.5D, 5.0D, 0.25D,
            ctx -> ctx.options().entityDistanceScaling().get(),
            (ctx, v) -> ctx.options().entityDistanceScaling().set(v),
            n -> Math.round(n.doubleValue() * 100.0D) + "%"
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.QUALITY, "Entity Shadows", "Render contact shadows underneath entities",
            false,
            ctx -> ctx.options().entityShadows().get(),
            (ctx, v) -> ctx.options().entityShadows().set(v)
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.QUALITY, "Mipmap Levels", "Texture filtering quality at a distance",
            false, 0, 4, 1,
            ctx -> ctx.options().mipmapLevels().get(),
            (ctx, v) -> ctx.options().mipmapLevels().set(v),
            n -> n.intValue() == 0 ? "OFF" : Integer.toString(n.intValue())
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.QUALITY, "Render Clouds", "Toggle sky cloud rendering",
            false,
            ctx -> ctx.draft().build().renderClouds(),
            (ctx, v) -> ctx.draft().renderClouds(v)
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.QUALITY, "Cloud Height Offset", "Shift cloud layer height vertically",
            false, -64, 128, 4,
            ctx -> ctx.draft().build().cloudHeightOffset(),
            (ctx, v) -> ctx.draft().cloudHeightOffset(v),
            n -> (n.intValue() >= 0 ? "+" : "") + n.intValue() + " blocks"
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.QUALITY, "Render Weather", "Toggle rain and snow weather effects",
            false,
            ctx -> ctx.draft().build().renderWeather(),
            (ctx, v) -> ctx.draft().renderWeather(v)
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.QUALITY, "Render Vignette", "Toggle dark screen edge vignette",
            false,
            ctx -> ctx.draft().build().renderVignette(),
            (ctx, v) -> ctx.draft().renderVignette(v)
        ));

        list.add(AnvilOptionEntry.intSlider(
            Tab.PERFORMANCE, "Chunk Update Threads", "Worker threads for chunk meshing (0 = Auto)",
            false, 0, 32, 1,
            ctx -> ctx.draft().build().chunkUpdateThreads(),
            (ctx, v) -> ctx.draft().chunkUpdateThreads(v),
            n -> n.intValue() == 0 ? "Auto" : Integer.toString(n.intValue())
        ));
        list.add(AnvilOptionEntry.cycle(
            Tab.PERFORMANCE, "Defer Chunk Updates", "Defer non-urgent chunk rebuilds to smooth frame times",
            false,
            ctx -> ctx.draft().build().deferChunkUpdates().name(),
            (ctx, d) -> {
                AnvilConfig.DeferMode[] vals = AnvilConfig.DeferMode.values();
                int idx = Math.floorMod(ctx.draft().build().deferChunkUpdates().ordinal() + d, vals.length);
                ctx.draft().deferChunkUpdates(vals[idx]);
            }
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.PERFORMANCE, "Block Face Culling", "Cull hidden faces between adjacent solid blocks",
            true,
            ctx -> ctx.draft().build().useBlockFaceCulling(),
            (ctx, v) -> ctx.draft().useBlockFaceCulling(v)
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.PERFORMANCE, "Fog Occlusion", "Cull terrain sections completely hidden beyond fog cutoff",
            false,
            ctx -> ctx.draft().build().useFogOcclusion(),
            (ctx, v) -> ctx.draft().useFogOcclusion(v)
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.PERFORMANCE, "Entity Culling", "Skip rendering occluded entities behind terrain",
            false,
            ctx -> ctx.draft().build().useEntityCulling(),
            (ctx, v) -> ctx.draft().useEntityCulling(v)
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.PERFORMANCE, "Entity Cull Distance", "Max distance for entity occlusion culling checks",
            false, 16, 512, 16,
            ctx -> ctx.draft().build().entityCullingMaxDistance(),
            (ctx, v) -> ctx.draft().entityCullingMaxDistance(v),
            n -> n.intValue() + " blocks"
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.PERFORMANCE, "Animate Visible Textures", "Only animate sprites visible in the active frustum",
            false,
            ctx -> ctx.draft().build().animateOnlyVisibleTextures(),
            (ctx, v) -> ctx.draft().animateOnlyVisibleTextures(v)
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.PERFORMANCE, "Translucent Face Sorting", "Sort water and stained glass faces back-to-front",
            true,
            ctx -> ctx.draft().build().translucentFaceSorting(),
            (ctx, v) -> ctx.draft().translucentFaceSorting(v)
        ));
        list.add(AnvilOptionEntry.doubleSlider(
            Tab.PERFORMANCE, "Translucent Sort Delta", "Minimum camera movement before resorting translucent quads",
            false, 0.0D, 2.0D, 0.05D,
            ctx -> (double) ctx.draft().build().translucentSortCameraDelta(),
            (ctx, v) -> ctx.draft().translucentSortCameraDelta(v.floatValue()),
            n -> String.format(Locale.ROOT, "%.2f m", n.doubleValue())
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.PERFORMANCE, "Enhanced Block Entities", "Optimize rendering of static block entities",
            true,
            ctx -> ctx.draft().build().enhancedBlockEntities(),
            (ctx, v) -> ctx.draft().enhancedBlockEntities(v)
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.PERFORMANCE, "Cull Particles", "Skip extracting occluded or offscreen particles",
            false,
            ctx -> ctx.draft().build().cullParticles(),
            (ctx, v) -> ctx.draft().cullParticles(v)
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.PERFORMANCE, "Particle Density", "Percentage of particles spawned and rendered",
            false, 0, 100, 5,
            ctx -> ctx.draft().build().particlePercent(),
            (ctx, v) -> ctx.draft().particlePercent(v),
            n -> n.intValue() + "%"
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.PERFORMANCE, "Sign Text Distance", "Max distance to render sign text glyphs",
            false, 8, 256, 8,
            ctx -> ctx.draft().build().signTextCullDistance(),
            (ctx, v) -> ctx.draft().signTextCullDistance(v),
            n -> n.intValue() + " blocks"
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.PERFORMANCE, "Item Frame Distance", "Max distance to render item frame contents",
            false, 8, 256, 8,
            ctx -> ctx.draft().build().itemFrameCullDistance(),
            (ctx, v) -> ctx.draft().itemFrameCullDistance(v),
            n -> n.intValue() + " blocks"
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.PERFORMANCE, "Cache Lightmap", "Skip redundant lightmap texture rebuilds",
            false,
            ctx -> ctx.draft().build().cacheLightmap(),
            (ctx, v) -> ctx.draft().cacheLightmap(v)
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.PERFORMANCE, "Skip Idle Debug Renderers", "Bypass inactive debug overlay render paths",
            false,
            ctx -> ctx.draft().build().skipIdleDebugRenderers(),
            (ctx, v) -> ctx.draft().skipIdleDebugRenderers(v)
        ));

        list.add(AnvilOptionEntry.bool(
            Tab.ADVANCED, "Dynamic FPS", "Throttle framerate when window is unfocused or minimized",
            false,
            ctx -> ctx.draft().build().dynamicFpsEnabled(),
            (ctx, v) -> ctx.draft().dynamicFpsEnabled(v)
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.ADVANCED, "Unfocused FPS", "Framerate limit while window is unfocused",
            false, 1, 260, 1,
            ctx -> ctx.draft().build().unfocusedFps(),
            (ctx, v) -> ctx.draft().unfocusedFps(v),
            n -> n.intValue() + " fps"
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.ADVANCED, "Minimized FPS", "Framerate limit while window is minimized",
            false, 1, 60, 1,
            ctx -> ctx.draft().build().minimizedFps(),
            (ctx, v) -> ctx.draft().minimizedFps(v),
            n -> n.intValue() + " fps"
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.ADVANCED, "Hovered FPS", "Framerate limit while unfocused window is hovered",
            false, 1, 260, 1,
            ctx -> ctx.draft().build().hoveredFps(),
            (ctx, v) -> ctx.draft().hoveredFps(v),
            n -> n.intValue() + " fps"
        ));
        list.add(AnvilOptionEntry.intSlider(
            Tab.ADVANCED, "Unfocused Volume", "Audio volume multiplier while unfocused",
            false, 0, 100, 5,
            ctx -> ctx.draft().build().unfocusedVolumePercent(),
            (ctx, v) -> ctx.draft().unfocusedVolumePercent(v),
            n -> n.intValue() + "%"
        ));

        list.add(AnvilOptionEntry.bool(
            Tab.EXTRAS, "Show FPS Overlay", "Display compact FPS counter in the top-left HUD",
            false,
            ctx -> ctx.draft().build().showFpsOverlay(),
            (ctx, v) -> ctx.draft().showFpsOverlay(v)
        ));
        list.add(AnvilOptionEntry.bool(
            Tab.EXTRAS, "Show Coordinates Overlay", "Display compact player XYZ coordinates in top-left HUD",
            false,
            ctx -> ctx.draft().build().showCoordinatesOverlay(),
            (ctx, v) -> ctx.draft().showCoordinatesOverlay(v)
        ));

        return List.copyOf(list);
    }

    private static String formatAttackIndicator(AttackIndicatorStatus status) {
        if (status == null) {
            return "OFF";
        }
        return switch (status) {
            case OFF -> "OFF";
            case CROSSHAIR -> "Crosshair";
            case HOTBAR -> "Hotbar";
        };
    }
}
