package dev.itsuki.anvil.client.shader;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.PreprocessedStage;
import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.ParsedPackOptions;
import dev.itsuki.anvil.client.shader.ir.CompiledShaderGraph;
import dev.itsuki.anvil.client.shader.ir.ExternalTextureDesc;
import dev.itsuki.anvil.client.shader.ir.PackFrontendKind;
import dev.itsuki.anvil.client.shader.ir.PostPassDesc;
import dev.itsuki.anvil.client.shader.ir.ResolutionScale;
import dev.itsuki.anvil.client.shader.ir.ShaderOptionSchema;
import dev.itsuki.anvil.client.shader.ir.ShadowPassDesc;
import dev.itsuki.anvil.client.shader.ir.TargetDesc;
import dev.itsuki.anvil.client.shader.ir.TextureFormatSpec;
import dev.itsuki.anvil.client.shader.legacy.AnvilCustomTextureLoader;
import dev.itsuki.anvil.client.shader.legacy.AnvilLegacyGraphAnalyzer;
import dev.itsuki.anvil.client.shader.legacy.AnvilMrtSplitter;
import dev.itsuki.anvil.client.shader.nativepack.AnvilNativePackLoader;
import com.mojang.renderpearl.api.GpuFormat;
import java.util.ArrayList;
import java.util.List;
import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.ModuleState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AnvilShaderPipelineController {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilShaderPipeline");
    static final String SHADERPACK_PROPERTY = "anvil.shaderpack";

    public enum PipelineStatus {
        INACTIVE,
        YIELDED_CONFLICT,
        ACTIVE_PACK,
        FALLBACK_UNSUPPORTED
    }

    private static final Object LOCK = new Object();
    private static volatile AnvilCompiledShaderpack activeCompiledPack;
    private static volatile AnvilShaderpackSource activePackSource;
    private static volatile CompiledShaderGraph activeGraph;
    private static volatile PipelineStatus currentStatus = PipelineStatus.INACTIVE;
    private static volatile String lastFallbackReason = "";
    private static volatile int shadowFaultMode = ShaderLayouts.ANVIL_SHADER_FAULT_NONE;
    private static volatile boolean configuredPropertyChecked;
    private static AnvilShaderPipelineRenderer activeRenderer;

    private AnvilShaderPipelineController() {}

    public static Screen createShaderPacksScreen(Screen parent) {
        return new AnvilShaderPacksScreen(parent);
    }

    public static void toggleShadersEnabled(Path gameDirectory) {
        AnvilConfig next = AnvilConfigHolder.updateAndSave(
            c -> c.toBuilder().shadersEnabled(!c.shadersEnabled()).build()
        );
        if (!next.shadersEnabled()) {
            deactivatePack();
        } else {
            applyConfigAndReload(gameDirectory);
        }
    }

    public static void reloadActivePack(Path gameDirectory) {
        String prop = System.getProperty(SHADERPACK_PROPERTY);
        if (prop != null && !prop.isBlank()) {
            Path resolved = resolvePackPath(gameDirectory, prop.trim());
            if (resolved != null) {
                activatePackWithOverrides(resolved, gameDirectory);
                return;
            }
        }
        applyConfigAndReload(gameDirectory);
    }

    public static void applyConfigAndReload(Path gameDirectory) {
        String prop = System.getProperty(SHADERPACK_PROPERTY);
        if (prop != null && !prop.isBlank()) {
            Path resolved = resolvePackPath(gameDirectory, prop.trim());
            if (resolved != null) {
                activatePackWithOverrides(resolved, gameDirectory);
                return;
            }
        }
        AnvilConfig cfg = AnvilConfigHolder.get();
        if (!cfg.shadersEnabled() || cfg.selectedShaderpack().isBlank()) {
            deactivatePack();
            return;
        }
        String selected = cfg.selectedShaderpack().trim();
        if (AnvilNativePackLoader.isBuiltinId(selected)) {
            activateNativeBuiltin(gameDirectory);
            return;
        }
        Path candidate = resolvePackPath(gameDirectory, selected);
        if (candidate != null) {
            activatePackWithOverrides(candidate, gameDirectory);
        } else {
            LOGGER.warn("Configured shaderpack '{}' not found; keeping Vanilla rendering", cfg.selectedShaderpack());
            deactivatePack();
        }
    }

    private static Path resolvePackPath(Path gameDirectory, String trimmed) {
        Path direct = Path.of(trimmed);
        if (Files.exists(direct)) {
            return direct;
        }
        if (gameDirectory != null) {
            Path inDir = gameDirectory.resolve("shaderpacks").resolve(trimmed);
            if (Files.exists(inDir)) {
                return inDir;
            }
            Path withZip = gameDirectory.resolve("shaderpacks").resolve(trimmed + ".zip");
            if (Files.exists(withZip)) {
                return withZip;
            }
        }
        return null;
    }

    public static AnvilCompiledShaderpack activePack() {
        return activeCompiledPack;
    }

    public static CompiledShaderGraph activeGraph() {
        return activeGraph;
    }

    private static boolean isRegistryConflictYielded(ModuleRegistry registry) {
        return registry.state(AnvilModuleId.SHADER_PIPELINE) == ModuleState.YIELDED_CONFLICT
            || registry.state(AnvilModuleId.CHUNK_RENDER) == ModuleState.YIELDED_CONFLICT;
    }

    private static String conflictDetail(ModuleRegistry registry) {
        if (registry.state(AnvilModuleId.SHADER_PIPELINE) == ModuleState.YIELDED_CONFLICT) {
            return registry.descriptor(AnvilModuleId.SHADER_PIPELINE).detail();
        }
        return registry.descriptor(AnvilModuleId.CHUNK_RENDER).detail();
    }

    public static PipelineStatus status() {
        if (isRegistryConflictYielded(ModuleRegistry.global())) {
            return PipelineStatus.YIELDED_CONFLICT;
        }
        return currentStatus;
    }

    public static String fallbackReason() {
        return lastFallbackReason;
    }

    static PipelineStatus evaluateRegistryStatus(ModuleRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        if (isRegistryConflictYielded(registry)) {
            return PipelineStatus.YIELDED_CONFLICT;
        }
        return PipelineStatus.INACTIVE;
    }

    public static void setShadowFaultMode(int faultMode) {
        if (faultMode < ShaderLayouts.ANVIL_SHADER_FAULT_NONE
            || faultMode > ShaderLayouts.ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS) {
            throw new IllegalArgumentException("Invalid shadow fault mode: " + faultMode);
        }
        shadowFaultMode = faultMode;
    }

    static int shadowFaultMode() {
        return shadowFaultMode;
    }

    public static boolean hasWorkForFrame() {
        if (activeCompiledPack != null || activeGraph != null) {
            return true;
        }
        if (!configuredPropertyChecked) {
            String prop = System.getProperty(SHADERPACK_PROPERTY);
            if (prop != null && !prop.isBlank()) {
                return true;
            }
            AnvilConfig cfg = AnvilConfigHolder.get();
            if (cfg.shadersEnabled() && !cfg.selectedShaderpack().isBlank()) {
                return true;
            }
            configuredPropertyChecked = true;
        }
        return false;
    }

    public static void maybeActivateConfiguredProperty(Path gameDirectory) {
        if (configuredPropertyChecked) {
            return;
        }
        synchronized (LOCK) {
            if (configuredPropertyChecked) {
                return;
            }
            configuredPropertyChecked = true;
            String raw = System.getProperty(SHADERPACK_PROPERTY);
            if (raw != null && !raw.isBlank()) {
                String trimmed = raw.trim();
                Path candidate = resolvePackPath(gameDirectory, trimmed);
                if (candidate != null) {
                    activatePackWithOverrides(candidate, gameDirectory);
                } else {
                    LOGGER.warn("Configured -D{}={} not found; keeping Vanilla rendering", SHADERPACK_PROPERTY, trimmed);
                }
                return;
            }
            AnvilConfig cfg = AnvilConfigHolder.get();
            if (cfg.shadersEnabled() && !cfg.selectedShaderpack().isBlank()) {
                String selected = cfg.selectedShaderpack().trim();
                if (AnvilNativePackLoader.isBuiltinId(selected)) {
                    activateNativeBuiltin(gameDirectory);
                } else {
                    Path candidate = resolvePackPath(gameDirectory, selected);
                    if (candidate != null) {
                        activatePackWithOverrides(candidate, gameDirectory);
                    }
                }
            }
        }
    }

    public static PipelineStatus activatePack(Path packPath) {
        return activatePackWithOverrides(packPath, null);
    }


    public static PipelineStatus activateNativeBuiltin(Path gameDirectory) {
        synchronized (LOCK) {
            configuredPropertyChecked = true;
            ModuleRegistry registry = ModuleRegistry.global();
            if (isRegistryConflictYielded(registry)) {
                closeRendererLocked();
                activeCompiledPack = null;
                activePackSource = null;
                activeGraph = null;
                currentStatus = PipelineStatus.YIELDED_CONFLICT;
                lastFallbackReason = conflictDetail(registry);
                return currentStatus;
            }
            closeRendererLocked();
            Path cfgPath = AnvilShaderOptionParser.optionConfigPath(gameDirectory, AnvilNativePackLoader.BUILTIN_NATIVE_4K_ID);
            Map<String, String> overrides = AnvilShaderOptionParser.loadOverrides(cfgPath);
            CompiledShaderGraph graph;
            try {
                graph = AnvilNativePackLoader.loadBuiltin(null, overrides);
            } catch (IOException | RuntimeException ex) {
                activeCompiledPack = null;
                activePackSource = null;
                activeGraph = null;
                currentStatus = PipelineStatus.FALLBACK_UNSUPPORTED;
                lastFallbackReason = "native pack load failed: " + ex.getMessage();
                return currentStatus;
            }
            return finalizeNativeGraphActivation(graph);
        }
    }

    public static PipelineStatus activateNativePack(Path packPath, Path gameDirectory) {
        Objects.requireNonNull(packPath, "packPath");
        synchronized (LOCK) {
            configuredPropertyChecked = true;
            closeRendererLocked();
            String packName = packPath.getFileName() != null ? packPath.getFileName().toString() : packPath.toString();
            Path cfgPath = AnvilShaderOptionParser.optionConfigPath(gameDirectory, packName);
            Map<String, String> overrides = AnvilShaderOptionParser.loadOverrides(cfgPath);
            CompiledShaderGraph graph;
            try {
                graph = AnvilNativePackLoader.loadFromPath(packPath.toAbsolutePath().normalize(), null, overrides);
            } catch (IOException | RuntimeException ex) {
                activeCompiledPack = null;
                activePackSource = null;
                activeGraph = null;
                currentStatus = PipelineStatus.FALLBACK_UNSUPPORTED;
                lastFallbackReason = "native pack load failed: " + ex.getMessage();
                return currentStatus;
            }
            return finalizeNativeGraphActivation(graph);
        }
    }

    private static PipelineStatus finalizeNativeGraphActivation(CompiledShaderGraph graph) {
        if (RenderSystem.tryGetDevice() != null && RenderSystem.isOnRenderThread()) {
            try {
                activeRenderer = AnvilShaderPipelineRenderer.compileFromGraph(graph);
            } catch (Exception ex) {
                closeRendererLocked();
                activeCompiledPack = null;
                activePackSource = null;
                activeGraph = null;
                currentStatus = PipelineStatus.FALLBACK_UNSUPPORTED;
                lastFallbackReason = "gpu pipeline compile failed: " + ex.getMessage();
                LOGGER.warn("Native shaderpack {} failed GPU compilation; falling back to Vanilla", graph.packId(), ex);
                return currentStatus;
            }
        }
        activePackSource = null;
        activeCompiledPack = null;
        activeGraph = graph;
        currentStatus = PipelineStatus.ACTIVE_PACK;
        lastFallbackReason = "";
        return currentStatus;
    }

    private static TextureFormatSpec toTextureFormatSpec(AnvilLegacyGraphAnalyzer.ColorFormat fmt) {
        if (fmt == null) {
            return TextureFormatSpec.RGBA8;
        }
        return switch (fmt) {
            case RGBA16F -> TextureFormatSpec.RGBA16F;
            case RGBA32F -> TextureFormatSpec.RGBA32F;
            case RG11B10F -> TextureFormatSpec.RG11B10F;
            case RGB10_A2 -> TextureFormatSpec.RGB10A2;
            case R8 -> TextureFormatSpec.R8;
            case RG16F -> TextureFormatSpec.RG16F;
            case R16F -> TextureFormatSpec.R16F;
            case R32F -> TextureFormatSpec.R32F;
            default -> TextureFormatSpec.RGBA8;
        };
    }

    private static ResolutionScale toResolutionScale(AnvilLegacyGraphAnalyzer.ResolutionScale scale) {
        if (scale == null) {
            return ResolutionScale.full();
        }
        return switch (scale) {
            case HALF -> ResolutionScale.half();
            case QUARTER -> ResolutionScale.quarter();
            case EIGHTH -> ResolutionScale.eighth();
            default -> ResolutionScale.full();
        };
    }

    public static CompiledShaderGraph lowerLegacyToGraph(AnvilShaderpackSource source, AnvilCompiledShaderpack pack) {
        Map<String, String> props = pack.properties();
        AnvilLegacyGraphAnalyzer.GraphAnalysis analysis = AnvilLegacyGraphAnalyzer.analyze(pack, props);
        AnvilLegacyGraphAnalyzer.ColorTargetInfo[] analyzedTargets = analysis.colorTargets();
        Map<String, AnvilLegacyGraphAnalyzer.ResolutionScale> passScales = analysis.passScales();
        GpuFormat[] fallbackFormats = AnvilShaderPipelineRenderer.resolveColortexFormats(source, props);
        List<TargetDesc> targets = new ArrayList<>();
        for (int i = 0; i < AnvilShaderPipelineRenderer.COLOR_SLOT_COUNT; i++) {
            AnvilLegacyGraphAnalyzer.ColorTargetInfo info = i < analyzedTargets.length ? analyzedTargets[i] : null;
            TextureFormatSpec fmt = info != null && info.format() != AnvilLegacyGraphAnalyzer.ColorFormat.RGBA8
                ? toTextureFormatSpec(info.format())
                : TextureFormatSpec.fromGpuFormat(fallbackFormats[i]);
            boolean persistentHistory = info != null && info.persistentHistory();
            boolean clearEachFrame = info == null || info.clearEachFrame();
            float[] clearColor = info != null ? info.clearColorCopy() : new float[] { 0.0f, 0.0f, 0.0f, 1.0f };
            ResolutionScale targetScale = toResolutionScale(passScales.get("colortex" + i));
            targets.add(new TargetDesc(i, "colortex" + i, fmt, targetScale, persistentHistory, clearEachFrame, clearColor));
        }
        int noiseRes = AnvilCustomTextureLoader.resolveNoiseResolution(props);
        List<ExternalTextureDesc> ext = new ArrayList<>();
        ext.add(new ExternalTextureDesc("noisetex", "", ExternalTextureDesc.Kind.PROCEDURAL_NOISE_256, noiseRes, noiseRes, true, true));
        if (source != null) {
            java.util.Set<String> seenSamplers = new java.util.LinkedHashSet<>();
            seenSamplers.add("noisetex");
            for (AnvilCustomTextureLoader.CustomTextureBinding binding : AnvilCustomTextureLoader.parseTextureBindings(props)) {
                String sampler = binding.samplerName();
                String rel = binding.relativePath();
                if (sampler == null || sampler.isBlank() || seenSamplers.contains(sampler)) {
                    continue;
                }
                if (rel.startsWith("minecraft:") || rel.startsWith("assets/")) {
                    continue;
                }
                byte[] bytes = source.findTextureBytes(rel);
                if (bytes == null || bytes.length == 0) {
                    continue;
                }
                seenSamplers.add(sampler);
                ext.add(new ExternalTextureDesc(sampler, rel, ExternalTextureDesc.Kind.PNG_RESOURCE, 0, 0, false, false));
            }
        }
        List<PostPassDesc> postPasses = new ArrayList<>();
        for (String stem : AnvilShaderPipelineRenderer.discoverPassStems(pack)) {
            PreprocessedStage vsh = pack.stages().get(stem + ".vsh");
            PreprocessedStage fsh = pack.stages().get(stem + ".fsh");
            if (vsh == null || fsh == null) {
                continue;
            }
            int[] rawTargets = AnvilShaderPipelineRenderer.resolveTargetSlots(fsh.directives());
            String slug = stem.substring(stem.lastIndexOf('/') + 1);
            ResolutionScale passScale = toResolutionScale(passScales.get(slug));
            List<AnvilMrtSplitter.MrtSlice> slices = AnvilMrtSplitter.split(vsh.glslSource(), fsh.glslSource(), rawTargets);
            java.util.LinkedHashSet<Integer> groupFlipSet = new java.util.LinkedHashSet<>();
            for (AnvilMrtSplitter.MrtSlice slice : slices) {
                for (int t : slice.targetSlots()) {
                    groupFlipSet.add(t);
                }
            }
            int[] groupFlipSlots = groupFlipSet.stream().mapToInt(Integer::intValue).toArray();
            for (int i = 0; i < slices.size(); i++) {
                AnvilMrtSplitter.MrtSlice slice = slices.get(i);
                String passName = slices.size() == 1 ? slug : slug + "_mrt" + slice.sliceIndex();
                boolean deferFlip = i < slices.size() - 1;
                int[] flipAfter = deferFlip ? new int[0] : groupFlipSlots;
                postPasses.add(new PostPassDesc(
                    passName,
                    slice.vertexGlsl(),
                    slice.fragmentGlsl(),
                    vsh.path(),
                    fsh.path(),
                    slice.targetSlots(),
                    List.of(),
                    false,
                    true,
                    passScale,
                    deferFlip,
                    flipAfter
                ));
            }
        }
        String finalStem = resolveStageStem(pack, "final");
        PostPassDesc finalPass = null;
        if (finalStem != null) {
            PreprocessedStage vsh = pack.stages().get(finalStem + ".vsh");
            PreprocessedStage fsh = pack.stages().get(finalStem + ".fsh");
            if (vsh != null && fsh != null) {
                finalPass = new PostPassDesc(
                    "final",
                    vsh.glslSource(),
                    fsh.glslSource(),
                    vsh.path(),
                    fsh.path(),
                    new int[0],
                    List.of(),
                    true,
                    false,
                    ResolutionScale.full()
                );
            }
        }
        ShadowPassDesc shadow = null;
        String shadowStem = resolveStageStem(pack, "shadow");
        if (shadowStem != null) {
            PreprocessedStage sv = pack.stages().get(shadowStem + ".vsh");
            PreprocessedStage sf = pack.stages().get(shadowStem + ".fsh");
            if (sv != null && sf != null) {
                shadow = new ShadowPassDesc(true, 1024, 128.0f, -35.0f, sv.glslSource(), sf.glslSource(), sv.path(), sf.path());
            }
        }
        ShaderOptionSchema schema = source != null
            ? ShaderOptionSchema.fromLegacyOptions(AnvilShaderOptionParser.parse(source))
            : ShaderOptionSchema.empty();
        return new CompiledShaderGraph(
            pack.packName(),
            pack.packName(),
            PackFrontendKind.LEGACY_OPTIFINE,
            targets,
            ext,
            shadow,
            postPasses,
            finalPass,
            schema,
            Map.of(),
            Map.of()
        );
    }

    public static PipelineStatus activatePackWithOverrides(Path packPath, Path gameDirectory) {
        Objects.requireNonNull(packPath, "packPath");
        if (AnvilNativePackLoader.isNativePack(packPath)) {
            return activateNativePack(packPath, gameDirectory);
        }
        AnvilShaderpackSource source;
        try {
            source = AnvilShaderpackSource.load(packPath.toAbsolutePath().normalize());
        } catch (IOException e) {
            synchronized (LOCK) {
                closeRendererLocked();
                activeCompiledPack = null;
                activePackSource = null;
                currentStatus = PipelineStatus.FALLBACK_UNSUPPORTED;
                lastFallbackReason = "io error loading pack: " + e.getMessage();
                return currentStatus;
            }
        }
        Path cfgPath = AnvilShaderOptionParser.optionConfigPath(
            gameDirectory != null ? gameDirectory : (packPath.toAbsolutePath().getParent() != null ? packPath.toAbsolutePath().getParent().getParent() : null),
            source.packName()
        );
        Map<String, String> overrides = AnvilShaderOptionParser.loadOverrides(cfgPath);
        if (!overrides.isEmpty()) {
            ParsedPackOptions parsed = AnvilShaderOptionParser.parse(source);
            source = AnvilShaderOptionParser.applyOverridesToSource(source, parsed, overrides, false);
        }
        return activateSource(source);
    }

    static PipelineStatus activateSource(AnvilShaderpackSource source) {
        return activateSource(source, ModuleRegistry.global());
    }

    static PipelineStatus activateSource(AnvilShaderpackSource source, ModuleRegistry registry) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(registry, "registry");
        synchronized (LOCK) {
            configuredPropertyChecked = true;
            ModuleState modState = registry.state(AnvilModuleId.SHADER_PIPELINE);
            if (isRegistryConflictYielded(registry)) {
                closeRendererLocked();
                activeCompiledPack = null;
                activePackSource = null;
                currentStatus = PipelineStatus.YIELDED_CONFLICT;
                lastFallbackReason = conflictDetail(registry);
                return currentStatus;
            }
            if (!modState.allowsMixinInjection()) {
                closeRendererLocked();
                activeCompiledPack = null;
                activePackSource = null;
                currentStatus = PipelineStatus.INACTIVE;
                lastFallbackReason = "module disabled";
                return currentStatus;
            }

            closeRendererLocked();

            ShaderNative api = registry.isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE)
                ? ShaderNative.globalOrNull()
                : null;
            AnvilCompiledShaderpack compiled;
            try {
                compiled = AnvilShaderpackLoader.compileSourceV4WithApi(
                    source,
                    api,
                    AnvilShaderpackLoader.faultMode()
                );
            } catch (RuntimeException ex) {
                activeCompiledPack = null;
                activePackSource = null;
                currentStatus = PipelineStatus.FALLBACK_UNSUPPORTED;
                lastFallbackReason = "preprocess failure: " + ex.getMessage();
                LOGGER.warn("Shaderpack {} failed v4 preprocessing; falling back to Vanilla: {}", source.packName(), ex.getMessage());
                return currentStatus;
            }

            int unsupported = combinedActivePostPassUnsupportedFlags(source, compiled);
            if (unsupported != 0) {
                activeCompiledPack = null;
                activePackSource = null;
                activeGraph = null;
                currentStatus = PipelineStatus.FALLBACK_UNSUPPORTED;
                String formatted = AnvilLegacyGraphAnalyzer.formatUnsupportedReason(source, compiled);
                String flagSuffix = "unsupported_feature_flags=0x" + Integer.toHexString(unsupported);
                lastFallbackReason = (formatted != null && !formatted.isBlank())
                    ? formatted + " (" + flagSuffix + ")"
                    : flagSuffix;
                LOGGER.warn("Shaderpack {} uses unsupported shader features ({}); falling back to Vanilla", source.packName(), lastFallbackReason);
                return currentStatus;
            }

            if (!hasExecutablePostPass(compiled)) {
                activeCompiledPack = null;
                activePackSource = null;
                currentStatus = PipelineStatus.FALLBACK_UNSUPPORTED;
                lastFallbackReason = "missing composite or final post pass";
                return currentStatus;
            }

            if (RenderSystem.tryGetDevice() != null && RenderSystem.isOnRenderThread()) {
                try {
                    activeRenderer = AnvilShaderPipelineRenderer.compile(source, compiled);
                } catch (Exception ex) {
                    closeRendererLocked();
                    activeCompiledPack = null;
                    activePackSource = null;
                    currentStatus = PipelineStatus.FALLBACK_UNSUPPORTED;
                    lastFallbackReason = "gpu pipeline compile failed: " + ex.getMessage();
                    LOGGER.warn("Shaderpack {} failed GPU pipeline compilation; falling back to Vanilla", source.packName(), ex);
                    return currentStatus;
                }
            }

            activePackSource = source;
            activeCompiledPack = compiled;
            activeGraph = lowerLegacyToGraph(source, compiled);
            currentStatus = PipelineStatus.ACTIVE_PACK;
            lastFallbackReason = "";
            return currentStatus;
        }
    }

    public static void deactivatePack() {
        synchronized (LOCK) {
            String prop = System.getProperty(SHADERPACK_PROPERTY);
            configuredPropertyChecked = prop != null && !prop.isBlank();
            closeRendererLocked();
            activeCompiledPack = null;
            activePackSource = null;
            activeGraph = null;
            shadowFaultMode = ShaderLayouts.ANVIL_SHADER_FAULT_NONE;
            currentStatus = isRegistryConflictYielded(ModuleRegistry.global())
                ? PipelineStatus.YIELDED_CONFLICT
                : PipelineStatus.INACTIVE;
            lastFallbackReason = "";
        }
    }

    public static void onRendererResize(int width, int height) {
        synchronized (LOCK) {
            if (activeRenderer != null && RenderSystem.tryGetDevice() != null && RenderSystem.isOnRenderThread()) {
                activeRenderer.resizeColorTargets(width, height);
            }
        }
    }

    public static void onRendererClose() {
        synchronized (LOCK) {
            closeRendererLocked();
        }
    }

    public static void executeFrameIfActive(
        Path gameDirectory,
        RenderTarget mainRenderTarget,
        ViewArea viewArea,
        SectionRenderDispatcher sectionRenderDispatcher,
        TextureManager textureManager,
        LevelRenderState levelRenderState,
        CameraRenderState cameraState
    ) {
        if (!configuredPropertyChecked) {
            maybeActivateConfiguredProperty(gameDirectory);
        }
        if ((activeCompiledPack == null && activeGraph == null) || mainRenderTarget == null) {
            return;
        }
        ModuleRegistry registry = ModuleRegistry.global();
        ModuleState modState = registry.state(AnvilModuleId.SHADER_PIPELINE);
        if (isRegistryConflictYielded(registry) || !modState.allowsMixinInjection()) {
            return;
        }

        synchronized (LOCK) {
            AnvilCompiledShaderpack pack = activeCompiledPack;
            AnvilShaderpackSource source = activePackSource;
            CompiledShaderGraph graph = activeGraph;
            if (pack == null && graph == null) {
                return;
            }
            if (activeRenderer == null) {
                try {
                    if (graph != null && graph.frontendKind() == PackFrontendKind.NATIVE) {
                        activeRenderer = AnvilShaderPipelineRenderer.compileFromGraph(graph);
                    } else if (source != null && pack != null) {
                        activeRenderer = AnvilShaderPipelineRenderer.compile(source, pack);
                    } else {
                        return;
                    }
                } catch (Exception ex) {
                    closeRendererLocked();
                    activeCompiledPack = null;
                    activePackSource = null;
                    activeGraph = null;
                    currentStatus = PipelineStatus.FALLBACK_UNSUPPORTED;
                    lastFallbackReason = "gpu pipeline compile failed: " + ex.getMessage();
                    String failedName = graph != null ? graph.packId() : (pack != null ? pack.packName() : "unknown");
                    LOGGER.warn("Shaderpack {} failed deferred GPU pipeline compilation; falling back to Vanilla", failedName, ex);
                    return;
                }
            }
            try {
                activeRenderer.executeFrame(
                    mainRenderTarget,
                    viewArea,
                    sectionRenderDispatcher,
                    textureManager,
                    levelRenderState,
                    cameraState,
                    shadowFaultMode
                );
            } catch (RuntimeException ex) {
                closeRendererLocked();
                activeCompiledPack = null;
                activePackSource = null;
                activeGraph = null;
                currentStatus = PipelineStatus.FALLBACK_UNSUPPORTED;
                lastFallbackReason = "gpu execution fallback: " + ex.getMessage();
                String failedName = graph != null ? graph.packId() : (pack != null ? pack.packName() : "unknown");
                LOGGER.warn("Shaderpack {} failed during GPU execution; falling back to Vanilla", failedName, ex);
            }
        }
    }

    static String resolveStageStem(AnvilCompiledShaderpack pack, String baseName) {
        String world0 = "shaders/world0/" + baseName;
        if (hasPair(pack, world0)) {
            return world0;
        }
        String root = "shaders/" + baseName;
        if (hasPair(pack, root)) {
            return root;
        }
        return null;
    }

    private static int combinedActivePostPassUnsupportedFlags(AnvilShaderpackSource source, AnvilCompiledShaderpack pack) {
        int mask = 0;
        mask |= unsupportedFlagsForBase(source, pack, "final");
        mask |= unsupportedFlagsForBase(source, pack, "begin");
        mask |= unsupportedFlagsForBase(source, pack, "prepare");
        mask |= unsupportedFlagsForBase(source, pack, "deferred");
        mask |= unsupportedFlagsForBase(source, pack, "composite");
        for (int i = 1; i <= 7; i++) {
            mask |= unsupportedFlagsForBase(source, pack, "begin" + i);
            mask |= unsupportedFlagsForBase(source, pack, "prepare" + i);
        }
        for (int i = 1; i <= 15; i++) {
            mask |= unsupportedFlagsForBase(source, pack, "deferred" + i);
            mask |= unsupportedFlagsForBase(source, pack, "composite" + i);
        }
        return mask;
    }

    private static int unsupportedFlagsForBase(AnvilShaderpackSource source, AnvilCompiledShaderpack pack, String baseName) {
        String stem = resolveStageStem(pack, baseName);
        if (stem == null) {
            return 0;
        }
        int mask = 0;
        PreprocessedStage vsh = pack.stages().get(stem + ".vsh");
        PreprocessedStage fsh = pack.stages().get(stem + ".fsh");
        if (vsh != null && vsh.layoutV4() != null) {
            mask |= vsh.layoutV4().unsupportedFeatureFlags();
        }
        if (fsh != null && fsh.layoutV4() != null) {
            mask |= fsh.layoutV4().unsupportedFeatureFlags();
        }
        if (source.findFileIndex(stem + ".gsh") >= 0) {
            mask |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_GEOMETRY;
        }
        if (source.findFileIndex(stem + ".tcs") >= 0 || source.findFileIndex(stem + ".tes") >= 0) {
            mask |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_TESSELLATION;
        }
        if (source.findFileIndex(stem + ".csh") >= 0) {
            mask |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_COMPUTE;
        }
        return mask;
    }

    private static boolean hasExecutablePostPass(AnvilCompiledShaderpack pack) {
        if (resolveStageStem(pack, "final") != null) {
            return true;
        }
        if (resolveStageStem(pack, "begin") != null
            || resolveStageStem(pack, "prepare") != null
            || resolveStageStem(pack, "deferred") != null
            || resolveStageStem(pack, "composite") != null) {
            return true;
        }
        for (int i = 1; i <= 7; i++) {
            if (resolveStageStem(pack, "begin" + i) != null || resolveStageStem(pack, "prepare" + i) != null) {
                return true;
            }
        }
        for (int i = 1; i <= 15; i++) {
            if (resolveStageStem(pack, "deferred" + i) != null || resolveStageStem(pack, "composite" + i) != null) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasPair(AnvilCompiledShaderpack pack, String stem) {
        PreprocessedStage vsh = pack.stages().get(stem + ".vsh");
        PreprocessedStage fsh = pack.stages().get(stem + ".fsh");
        return vsh != null && fsh != null;
    }

    private static void closeRendererLocked() {
        if (activeRenderer != null) {
            try {
                activeRenderer.close();
            } catch (RuntimeException ignored) {
            }
            activeRenderer = null;
        }
    }
}
