package dev.itsuki.anvil.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Objects;

public final class AnvilConfig {
    public enum LeavesQuality {
        DEFAULT,
        FANCY,
        FAST
    }

    public enum DeferMode {
        NEVER,
        NEARBY,
        ALWAYS
    }

    private static final Gson GSON = new GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create();

    private static final AnvilConfig DEFAULTS = new Builder().build();

    private final boolean showFpsOverlay;
    private final boolean showCoordinatesOverlay;
    private final boolean renderClouds;
    private final int cloudHeightOffset;
    private final boolean renderWeather;
    private final boolean renderVignette;
    private final LeavesQuality leavesQuality;
    private final boolean cullInteriorLeaves;

    private final int chunkUpdateThreads;
    private final DeferMode deferChunkUpdates;
    private final boolean useBlockFaceCulling;
    private final boolean useFogOcclusion;
    private final boolean useEntityCulling;
    private final int entityCullingMaxDistance;
    private final boolean animateOnlyVisibleTextures;
    private final boolean translucentFaceSorting;
    private final float translucentSortCameraDelta;
    private final boolean enhancedBlockEntities;
    private final boolean cullParticles;
    private final int particlePercent;
    private final int signTextCullDistance;
    private final int itemFrameCullDistance;
    private final boolean cacheLightmap;
    private final boolean skipIdleDebugRenderers;

    private final boolean dynamicFpsEnabled;
    private final int unfocusedFps;
    private final int minimizedFps;
    private final int hoveredFps;
    private final int unfocusedVolumePercent;
    private final boolean fastQuitEnabled;

    private final boolean shadersEnabled;
    private final String selectedShaderpack;
    private final int maxShadowDistance;
    private final boolean entityShadowsInShader;
    private final boolean blockEntityShadowsInShader;

    private final boolean optimizeHoppers;
    private final boolean optimizeMobAiAndPoi;
    private final boolean optimizeScheduledTicks;
    private final boolean nativeExplosionRaycast;
    private final boolean directPaletteWorldgen;
    private final boolean nativeAquifer;
    private final boolean nativeRegionCompression;
    private final boolean clumpXpOrbs;
    private final boolean entityActivationRangeEnabled;
    private final int monsterActivationRange;
    private final int animalActivationRange;
    private final int miscActivationRange;

    private AnvilConfig(Builder b) {
        this.showFpsOverlay = b.showFpsOverlay;
        this.showCoordinatesOverlay = b.showCoordinatesOverlay;
        this.renderClouds = b.renderClouds;
        this.cloudHeightOffset = clamp(b.cloudHeightOffset, -64, 128);
        this.renderWeather = b.renderWeather;
        this.renderVignette = b.renderVignette;
        this.leavesQuality = b.leavesQuality != null ? b.leavesQuality : LeavesQuality.DEFAULT;
        this.cullInteriorLeaves = b.cullInteriorLeaves;

        this.chunkUpdateThreads = clamp(b.chunkUpdateThreads, 0, 32);
        this.deferChunkUpdates = b.deferChunkUpdates != null ? b.deferChunkUpdates : DeferMode.NEVER;
        this.useBlockFaceCulling = b.useBlockFaceCulling;
        this.useFogOcclusion = b.useFogOcclusion;
        this.useEntityCulling = b.useEntityCulling;
        this.entityCullingMaxDistance = clamp(b.entityCullingMaxDistance, 16, 512);
        this.animateOnlyVisibleTextures = b.animateOnlyVisibleTextures;
        this.translucentFaceSorting = b.translucentFaceSorting;
        this.translucentSortCameraDelta = clamp(b.translucentSortCameraDelta, 0.0F, 2.0F);
        this.enhancedBlockEntities = b.enhancedBlockEntities;
        this.cullParticles = b.cullParticles;
        this.particlePercent = clamp(b.particlePercent, 0, 100);
        this.signTextCullDistance = clamp(b.signTextCullDistance, 8, 256);
        this.itemFrameCullDistance = clamp(b.itemFrameCullDistance, 8, 256);
        this.cacheLightmap = b.cacheLightmap;
        this.skipIdleDebugRenderers = b.skipIdleDebugRenderers;

        this.dynamicFpsEnabled = b.dynamicFpsEnabled;
        this.unfocusedFps = clamp(b.unfocusedFps, 1, 260);
        this.minimizedFps = clamp(b.minimizedFps, 1, 60);
        this.hoveredFps = clamp(b.hoveredFps, 1, 260);
        this.unfocusedVolumePercent = clamp(b.unfocusedVolumePercent, 0, 100);
        this.fastQuitEnabled = b.fastQuitEnabled;

        this.shadersEnabled = b.shadersEnabled;
        this.selectedShaderpack = b.selectedShaderpack != null ? b.selectedShaderpack : "";
        this.maxShadowDistance = clamp(b.maxShadowDistance, 16, 512);
        this.entityShadowsInShader = b.entityShadowsInShader;
        this.blockEntityShadowsInShader = b.blockEntityShadowsInShader;

        this.optimizeHoppers = b.optimizeHoppers;
        this.optimizeMobAiAndPoi = b.optimizeMobAiAndPoi;
        this.optimizeScheduledTicks = b.optimizeScheduledTicks;
        this.nativeExplosionRaycast = b.nativeExplosionRaycast;
        this.directPaletteWorldgen = b.directPaletteWorldgen;
        this.nativeAquifer = b.nativeAquifer;
        this.nativeRegionCompression = b.nativeRegionCompression;
        this.clumpXpOrbs = b.clumpXpOrbs;
        this.entityActivationRangeEnabled = b.entityActivationRangeEnabled;
        this.monsterActivationRange = clamp(b.monsterActivationRange, 8, 128);
        this.animalActivationRange = clamp(b.animalActivationRange, 8, 128);
        this.miscActivationRange = clamp(b.miscActivationRange, 4, 128);
    }

    public static AnvilConfig defaults() {
        return DEFAULTS;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public AnvilConfig clamped() {
        return toBuilder().build();
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    public static AnvilConfig fromJson(String json) {
        if (json == null || json.isBlank()) {
            return defaults();
        }
        JsonElement parsed = JsonParser.parseString(json);
        if (!parsed.isJsonObject()) {
            return defaults();
        }
        JsonObject obj = parsed.getAsJsonObject();
        Builder b = defaults().toBuilder();

        b.showFpsOverlay = readBoolean(obj, "showFpsOverlay", b.showFpsOverlay);
        b.showCoordinatesOverlay = readBoolean(obj, "showCoordinatesOverlay", b.showCoordinatesOverlay);
        b.renderClouds = readBoolean(obj, "renderClouds", b.renderClouds);
        b.cloudHeightOffset = readInt(obj, "cloudHeightOffset", b.cloudHeightOffset);
        b.renderWeather = readBoolean(obj, "renderWeather", b.renderWeather);
        b.renderVignette = readBoolean(obj, "renderVignette", b.renderVignette);
        b.leavesQuality = readEnum(obj, "leavesQuality", LeavesQuality.class, b.leavesQuality);
        b.cullInteriorLeaves = readBoolean(obj, "cullInteriorLeaves", b.cullInteriorLeaves);

        b.chunkUpdateThreads = readInt(obj, "chunkUpdateThreads", b.chunkUpdateThreads);
        b.deferChunkUpdates = readEnum(obj, "deferChunkUpdates", DeferMode.class, b.deferChunkUpdates);
        b.useBlockFaceCulling = readBoolean(obj, "useBlockFaceCulling", b.useBlockFaceCulling);
        b.useFogOcclusion = readBoolean(obj, "useFogOcclusion", b.useFogOcclusion);
        b.useEntityCulling = readBoolean(obj, "useEntityCulling", b.useEntityCulling);
        b.entityCullingMaxDistance = readInt(obj, "entityCullingMaxDistance", b.entityCullingMaxDistance);
        b.animateOnlyVisibleTextures = readBoolean(obj, "animateOnlyVisibleTextures", b.animateOnlyVisibleTextures);
        b.translucentFaceSorting = readBoolean(obj, "translucentFaceSorting", b.translucentFaceSorting);
        b.translucentSortCameraDelta = readFloat(obj, "translucentSortCameraDelta", b.translucentSortCameraDelta);
        b.enhancedBlockEntities = readBoolean(obj, "enhancedBlockEntities", b.enhancedBlockEntities);
        b.cullParticles = readBoolean(obj, "cullParticles", b.cullParticles);
        b.particlePercent = readInt(obj, "particlePercent", b.particlePercent);
        b.signTextCullDistance = readInt(obj, "signTextCullDistance", b.signTextCullDistance);
        b.itemFrameCullDistance = readInt(obj, "itemFrameCullDistance", b.itemFrameCullDistance);
        b.cacheLightmap = readBoolean(obj, "cacheLightmap", b.cacheLightmap);
        b.skipIdleDebugRenderers = readBoolean(obj, "skipIdleDebugRenderers", b.skipIdleDebugRenderers);

        b.dynamicFpsEnabled = readBoolean(obj, "dynamicFpsEnabled", b.dynamicFpsEnabled);
        b.unfocusedFps = readInt(obj, "unfocusedFps", b.unfocusedFps);
        b.minimizedFps = readInt(obj, "minimizedFps", b.minimizedFps);
        b.hoveredFps = readInt(obj, "hoveredFps", b.hoveredFps);
        b.unfocusedVolumePercent = readInt(obj, "unfocusedVolumePercent", b.unfocusedVolumePercent);
        b.fastQuitEnabled = readBoolean(obj, "fastQuitEnabled", b.fastQuitEnabled);

        b.shadersEnabled = readBoolean(obj, "shadersEnabled", b.shadersEnabled);
        b.selectedShaderpack = readString(obj, "selectedShaderpack", b.selectedShaderpack);
        b.maxShadowDistance = readInt(obj, "maxShadowDistance", b.maxShadowDistance);
        b.entityShadowsInShader = readBoolean(obj, "entityShadowsInShader", b.entityShadowsInShader);
        b.blockEntityShadowsInShader = readBoolean(obj, "blockEntityShadowsInShader", b.blockEntityShadowsInShader);

        b.optimizeHoppers = readBoolean(obj, "optimizeHoppers", b.optimizeHoppers);
        b.optimizeMobAiAndPoi = readBoolean(obj, "optimizeMobAiAndPoi", b.optimizeMobAiAndPoi);
        b.optimizeScheduledTicks = readBoolean(obj, "optimizeScheduledTicks", b.optimizeScheduledTicks);
        b.nativeExplosionRaycast = readBoolean(obj, "nativeExplosionRaycast", b.nativeExplosionRaycast);
        b.directPaletteWorldgen = readBoolean(obj, "directPaletteWorldgen", b.directPaletteWorldgen);
        b.nativeAquifer = readBoolean(obj, "nativeAquifer", b.nativeAquifer);
        b.nativeRegionCompression = readBoolean(obj, "nativeRegionCompression", b.nativeRegionCompression);
        b.clumpXpOrbs = readBoolean(obj, "clumpXpOrbs", b.clumpXpOrbs);
        b.entityActivationRangeEnabled = readBoolean(obj, "entityActivationRangeEnabled", b.entityActivationRangeEnabled);
        b.monsterActivationRange = readInt(obj, "monsterActivationRange", b.monsterActivationRange);
        b.animalActivationRange = readInt(obj, "animalActivationRange", b.animalActivationRange);
        b.miscActivationRange = readInt(obj, "miscActivationRange", b.miscActivationRange);

        return b.build();
    }

    public static int clamp(int value, int min, int max) {
        if (value < min) {
            return min;
        }
        return Math.min(value, max);
    }

    public static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return min;
        }
        if (value < min) {
            return min;
        }
        return Math.min(value, max);
    }

    private static boolean readBoolean(JsonObject obj, String key, boolean fallback) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            return fallback;
        }
        return el.getAsBoolean();
    }

    private static int readInt(JsonObject obj, String key, int fallback) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return fallback;
        }
        try {
            return el.getAsInt();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static float readFloat(JsonObject obj, String key, float fallback) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return fallback;
        }
        try {
            float val = el.getAsFloat();
            return Float.isFinite(val) ? val : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static String readString(JsonObject obj, String key, String fallback) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return fallback;
        }
        return el.getAsString();
    }

    private static <E extends Enum<E>> E readEnum(JsonObject obj, String key, Class<E> enumType, E fallback) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return fallback;
        }
        try {
            return Enum.valueOf(enumType, el.getAsString());
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    public boolean showFpsOverlay() {
        return showFpsOverlay;
    }

    public boolean showCoordinatesOverlay() {
        return showCoordinatesOverlay;
    }

    public boolean renderClouds() {
        return renderClouds;
    }

    public int cloudHeightOffset() {
        return cloudHeightOffset;
    }

    public boolean renderWeather() {
        return renderWeather;
    }

    public boolean renderVignette() {
        return renderVignette;
    }

    public LeavesQuality leavesQuality() {
        return leavesQuality;
    }

    public boolean cullInteriorLeaves() {
        return cullInteriorLeaves;
    }

    public int chunkUpdateThreads() {
        return chunkUpdateThreads;
    }

    public DeferMode deferChunkUpdates() {
        return deferChunkUpdates;
    }

    public boolean useBlockFaceCulling() {
        return useBlockFaceCulling;
    }

    public boolean useFogOcclusion() {
        return useFogOcclusion;
    }

    public boolean useEntityCulling() {
        return useEntityCulling;
    }

    public int entityCullingMaxDistance() {
        return entityCullingMaxDistance;
    }

    public boolean animateOnlyVisibleTextures() {
        return animateOnlyVisibleTextures;
    }

    public boolean translucentFaceSorting() {
        return translucentFaceSorting;
    }

    public float translucentSortCameraDelta() {
        return translucentSortCameraDelta;
    }

    public boolean enhancedBlockEntities() {
        return enhancedBlockEntities;
    }

    public boolean cullParticles() {
        return cullParticles;
    }

    public int particlePercent() {
        return particlePercent;
    }

    public int signTextCullDistance() {
        return signTextCullDistance;
    }

    public int itemFrameCullDistance() {
        return itemFrameCullDistance;
    }

    public boolean cacheLightmap() {
        return cacheLightmap;
    }

    public boolean skipIdleDebugRenderers() {
        return skipIdleDebugRenderers;
    }

    public boolean dynamicFpsEnabled() {
        return dynamicFpsEnabled;
    }

    public int unfocusedFps() {
        return unfocusedFps;
    }

    public int minimizedFps() {
        return minimizedFps;
    }

    public int hoveredFps() {
        return hoveredFps;
    }

    public int unfocusedVolumePercent() {
        return unfocusedVolumePercent;
    }

    public boolean fastQuitEnabled() {
        return fastQuitEnabled;
    }

    public boolean shadersEnabled() {
        return shadersEnabled;
    }

    public String selectedShaderpack() {
        return selectedShaderpack;
    }

    public int maxShadowDistance() {
        return maxShadowDistance;
    }

    public boolean entityShadowsInShader() {
        return entityShadowsInShader;
    }

    public boolean blockEntityShadowsInShader() {
        return blockEntityShadowsInShader;
    }

    public boolean optimizeHoppers() {
        return optimizeHoppers;
    }

    public boolean optimizeMobAiAndPoi() {
        return optimizeMobAiAndPoi;
    }

    public boolean optimizeScheduledTicks() {
        return optimizeScheduledTicks;
    }

    public boolean nativeExplosionRaycast() {
        return nativeExplosionRaycast;
    }

    public boolean directPaletteWorldgen() {
        return directPaletteWorldgen;
    }

    public boolean nativeAquifer() {
        return nativeAquifer;
    }

    public boolean nativeRegionCompression() {
        return nativeRegionCompression;
    }

    public boolean clumpXpOrbs() {
        return clumpXpOrbs;
    }

    public boolean entityActivationRangeEnabled() {
        return entityActivationRangeEnabled;
    }

    public int monsterActivationRange() {
        return monsterActivationRange;
    }

    public int animalActivationRange() {
        return animalActivationRange;
    }

    public int miscActivationRange() {
        return miscActivationRange;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof AnvilConfig that)) {
            return false;
        }
        return showFpsOverlay == that.showFpsOverlay
            && showCoordinatesOverlay == that.showCoordinatesOverlay
            && renderClouds == that.renderClouds
            && cloudHeightOffset == that.cloudHeightOffset
            && renderWeather == that.renderWeather
            && renderVignette == that.renderVignette
            && leavesQuality == that.leavesQuality
            && cullInteriorLeaves == that.cullInteriorLeaves
            && chunkUpdateThreads == that.chunkUpdateThreads
            && deferChunkUpdates == that.deferChunkUpdates
            && useBlockFaceCulling == that.useBlockFaceCulling
            && useFogOcclusion == that.useFogOcclusion
            && useEntityCulling == that.useEntityCulling
            && entityCullingMaxDistance == that.entityCullingMaxDistance
            && animateOnlyVisibleTextures == that.animateOnlyVisibleTextures
            && translucentFaceSorting == that.translucentFaceSorting
            && Float.compare(translucentSortCameraDelta, that.translucentSortCameraDelta) == 0
            && enhancedBlockEntities == that.enhancedBlockEntities
            && cullParticles == that.cullParticles
            && particlePercent == that.particlePercent
            && signTextCullDistance == that.signTextCullDistance
            && itemFrameCullDistance == that.itemFrameCullDistance
            && cacheLightmap == that.cacheLightmap
            && skipIdleDebugRenderers == that.skipIdleDebugRenderers
            && dynamicFpsEnabled == that.dynamicFpsEnabled
            && unfocusedFps == that.unfocusedFps
            && minimizedFps == that.minimizedFps
            && hoveredFps == that.hoveredFps
            && unfocusedVolumePercent == that.unfocusedVolumePercent
            && fastQuitEnabled == that.fastQuitEnabled
            && shadersEnabled == that.shadersEnabled
            && Objects.equals(selectedShaderpack, that.selectedShaderpack)
            && maxShadowDistance == that.maxShadowDistance
            && entityShadowsInShader == that.entityShadowsInShader
            && blockEntityShadowsInShader == that.blockEntityShadowsInShader
            && optimizeHoppers == that.optimizeHoppers
            && optimizeMobAiAndPoi == that.optimizeMobAiAndPoi
            && optimizeScheduledTicks == that.optimizeScheduledTicks
            && nativeExplosionRaycast == that.nativeExplosionRaycast
            && directPaletteWorldgen == that.directPaletteWorldgen
            && nativeAquifer == that.nativeAquifer
            && nativeRegionCompression == that.nativeRegionCompression
            && clumpXpOrbs == that.clumpXpOrbs
            && entityActivationRangeEnabled == that.entityActivationRangeEnabled
            && monsterActivationRange == that.monsterActivationRange
            && animalActivationRange == that.animalActivationRange
            && miscActivationRange == that.miscActivationRange;
    }

    @Override
    public int hashCode() {
        return Objects.hash(
            showFpsOverlay,
            showCoordinatesOverlay,
            renderClouds,
            cloudHeightOffset,
            renderWeather,
            renderVignette,
            leavesQuality,
            cullInteriorLeaves,
            chunkUpdateThreads,
            deferChunkUpdates,
            useBlockFaceCulling,
            useFogOcclusion,
            useEntityCulling,
            entityCullingMaxDistance,
            animateOnlyVisibleTextures,
            translucentFaceSorting,
            translucentSortCameraDelta,
            enhancedBlockEntities,
            cullParticles,
            particlePercent,
            signTextCullDistance,
            itemFrameCullDistance,
            cacheLightmap,
            skipIdleDebugRenderers,
            dynamicFpsEnabled,
            unfocusedFps,
            minimizedFps,
            hoveredFps,
            unfocusedVolumePercent,
            fastQuitEnabled,
            shadersEnabled,
            selectedShaderpack,
            maxShadowDistance,
            entityShadowsInShader,
            blockEntityShadowsInShader,
            optimizeHoppers,
            optimizeMobAiAndPoi,
            optimizeScheduledTicks,
            nativeExplosionRaycast,
            directPaletteWorldgen,
            nativeAquifer,
            nativeRegionCompression,
            clumpXpOrbs,
            entityActivationRangeEnabled,
            monsterActivationRange,
            animalActivationRange,
            miscActivationRange
        );
    }

    public static final class Builder {
        private boolean showFpsOverlay = false;
        private boolean showCoordinatesOverlay = false;
        private boolean renderClouds = true;
        private int cloudHeightOffset = 0;
        private boolean renderWeather = true;
        private boolean renderVignette = true;
        private LeavesQuality leavesQuality = LeavesQuality.DEFAULT;
        private boolean cullInteriorLeaves = false;

        private int chunkUpdateThreads = 0;
        private DeferMode deferChunkUpdates = DeferMode.NEVER;
        private boolean useBlockFaceCulling = true;
        private boolean useFogOcclusion = false;
        private boolean useEntityCulling = true;
        private int entityCullingMaxDistance = 128;
        private boolean animateOnlyVisibleTextures = true;
        private boolean translucentFaceSorting = true;
        private float translucentSortCameraDelta = 0.0F;
        private boolean enhancedBlockEntities = true;
        private boolean cullParticles = true;
        private int particlePercent = 100;
        private int signTextCullDistance = 64;
        private int itemFrameCullDistance = 64;
        private boolean cacheLightmap = true;
        private boolean skipIdleDebugRenderers = true;

        private boolean dynamicFpsEnabled = true;
        private int unfocusedFps = 15;
        private int minimizedFps = 1;
        private int hoveredFps = 60;
        private int unfocusedVolumePercent = 100;
        private boolean fastQuitEnabled = true;

        private boolean shadersEnabled = true;
        private String selectedShaderpack = "";
        private int maxShadowDistance = 128;
        private boolean entityShadowsInShader = true;
        private boolean blockEntityShadowsInShader = true;

        private boolean optimizeHoppers = true;
        private boolean optimizeMobAiAndPoi = true;
        private boolean optimizeScheduledTicks = true;
        private boolean nativeExplosionRaycast = true;
        private boolean directPaletteWorldgen = true;
        private boolean nativeAquifer = true;
        private boolean nativeRegionCompression = true;
        private boolean clumpXpOrbs = false;
        private boolean entityActivationRangeEnabled = false;
        private int monsterActivationRange = 32;
        private int animalActivationRange = 24;
        private int miscActivationRange = 16;

        public Builder() {}

        public Builder(AnvilConfig src) {
            this.showFpsOverlay = src.showFpsOverlay;
            this.showCoordinatesOverlay = src.showCoordinatesOverlay;
            this.renderClouds = src.renderClouds;
            this.cloudHeightOffset = src.cloudHeightOffset;
            this.renderWeather = src.renderWeather;
            this.renderVignette = src.renderVignette;
            this.leavesQuality = src.leavesQuality;
            this.cullInteriorLeaves = src.cullInteriorLeaves;

            this.chunkUpdateThreads = src.chunkUpdateThreads;
            this.deferChunkUpdates = src.deferChunkUpdates;
            this.useBlockFaceCulling = src.useBlockFaceCulling;
            this.useFogOcclusion = src.useFogOcclusion;
            this.useEntityCulling = src.useEntityCulling;
            this.entityCullingMaxDistance = src.entityCullingMaxDistance;
            this.animateOnlyVisibleTextures = src.animateOnlyVisibleTextures;
            this.translucentFaceSorting = src.translucentFaceSorting;
            this.translucentSortCameraDelta = src.translucentSortCameraDelta;
            this.enhancedBlockEntities = src.enhancedBlockEntities;
            this.cullParticles = src.cullParticles;
            this.particlePercent = src.particlePercent;
            this.signTextCullDistance = src.signTextCullDistance;
            this.itemFrameCullDistance = src.itemFrameCullDistance;
            this.cacheLightmap = src.cacheLightmap;
            this.skipIdleDebugRenderers = src.skipIdleDebugRenderers;

            this.dynamicFpsEnabled = src.dynamicFpsEnabled;
            this.unfocusedFps = src.unfocusedFps;
            this.minimizedFps = src.minimizedFps;
            this.hoveredFps = src.hoveredFps;
            this.unfocusedVolumePercent = src.unfocusedVolumePercent;
            this.fastQuitEnabled = src.fastQuitEnabled;

            this.shadersEnabled = src.shadersEnabled;
            this.selectedShaderpack = src.selectedShaderpack;
            this.maxShadowDistance = src.maxShadowDistance;
            this.entityShadowsInShader = src.entityShadowsInShader;
            this.blockEntityShadowsInShader = src.blockEntityShadowsInShader;

            this.optimizeHoppers = src.optimizeHoppers;
            this.optimizeMobAiAndPoi = src.optimizeMobAiAndPoi;
            this.optimizeScheduledTicks = src.optimizeScheduledTicks;
            this.nativeExplosionRaycast = src.nativeExplosionRaycast;
            this.directPaletteWorldgen = src.directPaletteWorldgen;
            this.nativeAquifer = src.nativeAquifer;
            this.nativeRegionCompression = src.nativeRegionCompression;
            this.clumpXpOrbs = src.clumpXpOrbs;
            this.entityActivationRangeEnabled = src.entityActivationRangeEnabled;
            this.monsterActivationRange = src.monsterActivationRange;
            this.animalActivationRange = src.animalActivationRange;
            this.miscActivationRange = src.miscActivationRange;
        }

        public Builder showFpsOverlay(boolean v) {
            this.showFpsOverlay = v;
            return this;
        }

        public Builder showCoordinatesOverlay(boolean v) {
            this.showCoordinatesOverlay = v;
            return this;
        }

        public Builder renderClouds(boolean v) {
            this.renderClouds = v;
            return this;
        }

        public Builder cloudHeightOffset(int v) {
            this.cloudHeightOffset = v;
            return this;
        }

        public Builder renderWeather(boolean v) {
            this.renderWeather = v;
            return this;
        }

        public Builder renderVignette(boolean v) {
            this.renderVignette = v;
            return this;
        }

        public Builder leavesQuality(LeavesQuality v) {
            this.leavesQuality = v;
            return this;
        }

        public Builder cullInteriorLeaves(boolean v) {
            this.cullInteriorLeaves = v;
            return this;
        }

        public Builder chunkUpdateThreads(int v) {
            this.chunkUpdateThreads = v;
            return this;
        }

        public Builder deferChunkUpdates(DeferMode v) {
            this.deferChunkUpdates = v;
            return this;
        }

        public Builder useBlockFaceCulling(boolean v) {
            this.useBlockFaceCulling = v;
            return this;
        }

        public Builder useFogOcclusion(boolean v) {
            this.useFogOcclusion = v;
            return this;
        }

        public Builder useEntityCulling(boolean v) {
            this.useEntityCulling = v;
            return this;
        }

        public Builder entityCullingMaxDistance(int v) {
            this.entityCullingMaxDistance = v;
            return this;
        }

        public Builder animateOnlyVisibleTextures(boolean v) {
            this.animateOnlyVisibleTextures = v;
            return this;
        }

        public Builder translucentFaceSorting(boolean v) {
            this.translucentFaceSorting = v;
            return this;
        }

        public Builder translucentSortCameraDelta(float v) {
            this.translucentSortCameraDelta = v;
            return this;
        }

        public Builder enhancedBlockEntities(boolean v) {
            this.enhancedBlockEntities = v;
            return this;
        }

        public Builder cullParticles(boolean v) {
            this.cullParticles = v;
            return this;
        }

        public Builder particlePercent(int v) {
            this.particlePercent = v;
            return this;
        }

        public Builder signTextCullDistance(int v) {
            this.signTextCullDistance = v;
            return this;
        }

        public Builder itemFrameCullDistance(int v) {
            this.itemFrameCullDistance = v;
            return this;
        }

        public Builder cacheLightmap(boolean v) {
            this.cacheLightmap = v;
            return this;
        }

        public Builder skipIdleDebugRenderers(boolean v) {
            this.skipIdleDebugRenderers = v;
            return this;
        }

        public Builder dynamicFpsEnabled(boolean v) {
            this.dynamicFpsEnabled = v;
            return this;
        }

        public Builder unfocusedFps(int v) {
            this.unfocusedFps = v;
            return this;
        }

        public Builder minimizedFps(int v) {
            this.minimizedFps = v;
            return this;
        }

        public Builder hoveredFps(int v) {
            this.hoveredFps = v;
            return this;
        }

        public Builder unfocusedVolumePercent(int v) {
            this.unfocusedVolumePercent = v;
            return this;
        }

        public Builder fastQuitEnabled(boolean v) {
            this.fastQuitEnabled = v;
            return this;
        }

        public Builder shadersEnabled(boolean v) {
            this.shadersEnabled = v;
            return this;
        }

        public Builder selectedShaderpack(String v) {
            this.selectedShaderpack = v;
            return this;
        }

        public Builder maxShadowDistance(int v) {
            this.maxShadowDistance = v;
            return this;
        }

        public Builder entityShadowsInShader(boolean v) {
            this.entityShadowsInShader = v;
            return this;
        }

        public Builder blockEntityShadowsInShader(boolean v) {
            this.blockEntityShadowsInShader = v;
            return this;
        }

        public Builder optimizeHoppers(boolean v) {
            this.optimizeHoppers = v;
            return this;
        }

        public Builder optimizeMobAiAndPoi(boolean v) {
            this.optimizeMobAiAndPoi = v;
            return this;
        }

        public Builder optimizeScheduledTicks(boolean v) {
            this.optimizeScheduledTicks = v;
            return this;
        }

        public Builder nativeExplosionRaycast(boolean v) {
            this.nativeExplosionRaycast = v;
            return this;
        }

        public Builder directPaletteWorldgen(boolean v) {
            this.directPaletteWorldgen = v;
            return this;
        }

        public Builder nativeAquifer(boolean v) {
            this.nativeAquifer = v;
            return this;
        }

        public Builder nativeRegionCompression(boolean v) {
            this.nativeRegionCompression = v;
            return this;
        }

        public Builder clumpXpOrbs(boolean v) {
            this.clumpXpOrbs = v;
            return this;
        }

        public Builder entityActivationRangeEnabled(boolean v) {
            this.entityActivationRangeEnabled = v;
            return this;
        }

        public Builder monsterActivationRange(int v) {
            this.monsterActivationRange = v;
            return this;
        }

        public Builder animalActivationRange(int v) {
            this.animalActivationRange = v;
            return this;
        }

        public Builder miscActivationRange(int v) {
            this.miscActivationRange = v;
            return this;
        }

        public AnvilConfig build() {
            return new AnvilConfig(this);
        }
    }
}
