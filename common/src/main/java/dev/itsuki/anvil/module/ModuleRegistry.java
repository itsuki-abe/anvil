package dev.itsuki.anvil.module;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

public final class ModuleRegistry {
    public static final String MIXIN_PACKAGE_PREFIX = "dev.itsuki.anvil.mixin.";
    private static final String MIXIN_RESOURCE_DIR = "dev/itsuki/anvil/mixin/";
    private static final String MANIFEST_RESOURCE_DIR = "META-INF/anvil-mixins/";
    private static final String CLIENT_MANIFEST_RESOURCE_DIR = "META-INF/anvil-client-mixins/";

    private static final List<String> SLICE_MANIFESTS = List.of(
        "offheap",
        "worldgen",
        "worldgen_pipeline",
        "lightredstone",
        "asset",
        "network",
        "spatialv2",
        "spatial",
        "server_tick"
    );

    private static final List<String> CLIENT_SLICE_MANIFESTS = List.of(
        "chunkrender",
        "culling",
        "render_ebe",
        "batch",
        "shader",
        "model_memory",
        "gui_config"
    );

    private static final List<String> CANDIDATE_MIXINS = List.of(
        "offheap.StateHolderMixin",
        "offheap.StateDefinitionMixin",
        "worldgen.GradientNoiseAccessor",
        "worldgen.PerlinNoiseMixin",
        "lightredstone.DataLayerMixin",
        "lightredstone.LayerLightSectionStorageMixin",
        "lightredstone.LevelChunkSectionMixin",
        "lightredstone.LightEngineMixin",
        "asset.ResourceMixin",
        "asset.StrictJsonParserMixin",
        "network.CompressionEncoderMixin",
        "network.CompressionDecoderMixin",
        "network.Varint21FrameDecoderMixin",
        "network.Varint21LengthFieldPrependerMixin",
        "spatial.VoxelShapeCacheMixin",
        "spatial.EntityCollisionMixin",
        "spatial.ShapesCollisionMixin"
    );

    private static final ModuleRegistry GLOBAL = new ModuleRegistry();

    private final EnumMap<AnvilModuleId, AnvilModuleDescriptor> descriptors = new EnumMap<>(AnvilModuleId.class);
    private boolean earlyEvaluated;
    private volatile boolean globallyDisabled;
    private volatile boolean runtimeActivated;
    private volatile int activeNativeMask;
    private volatile int dispatchNativeMask;
    private volatile boolean entitySpatialNativeFastPath;
    private volatile boolean entitySpatialQueryNativeFastPath;
    private volatile boolean forceFallbackOverride;
    private volatile int dispatchFallbackOverrideMask;
    private volatile int syncEpoch;
    private volatile Predicate<String> modLoadedPredicate = modId -> false;

    public ModuleRegistry() {
        for (AnvilModuleId id : AnvilModuleId.values()) {
            descriptors.put(id, new AnvilModuleDescriptor(id, ModuleState.UNINITIALIZED, "pending"));
        }
    }

    public static ModuleRegistry global() {
        return GLOBAL;
    }

    public static boolean isModuleActive(AnvilModuleId id) {
        return GLOBAL.isModuleActiveForDispatch(id);
    }

    public boolean isGloballyDisabled() {
        return globallyDisabled;
    }

    public boolean isModuleActiveForDispatch(AnvilModuleId id) {
        if (id == null || Boolean.getBoolean("anvil.forceJavaFallback") || this.forceFallbackOverride) {
            return false;
        }
        int bit = 1 << id.ordinal();
        if ((this.dispatchFallbackOverrideMask & bit) != 0) {
            return false;
        }
        if ((this.dispatchNativeMask & bit) != 0) {
            return true;
        }
        if (this.runtimeActivated) {
            return false;
        }
        synchronized (this) {
            AnvilModuleDescriptor d = this.descriptors.get(id);
            return d != null && d.state().allowsMixinInjection();
        }
    }

    public static AnvilModuleId resolveMixinOwner(String mixinClassName) {
        if (mixinClassName == null || mixinClassName.isBlank()) {
            return null;
        }
        String rel = mixinClassName.startsWith(MIXIN_PACKAGE_PREFIX)
            ? mixinClassName.substring(MIXIN_PACKAGE_PREFIX.length())
            : mixinClassName;
        if (rel.startsWith("offheap.") || rel.startsWith("client.model_memory.") || rel.startsWith("model_memory.")) {
            return AnvilModuleId.OFFHEAP_CORE;
        }
        if (rel.startsWith("worldgen.") || rel.startsWith("worldgen_pipeline.")) {
            return AnvilModuleId.WORLDGEN_IO;
        }
        if (rel.startsWith("lightredstone.")) {
            return AnvilModuleId.LIGHTING_REDSTONE;
        }
        if (rel.startsWith("asset.")) {
            return AnvilModuleId.ASSET_STARTUP;
        }
        if (rel.startsWith("network.")) {
            return AnvilModuleId.NETWORK_CODEC;
        }
        if (rel.startsWith("spatial.") || rel.startsWith("spatialv2.") || rel.startsWith("server_tick.") || rel.startsWith("server.tick.")) {
            return AnvilModuleId.ENTITY_SPATIAL;
        }
        if (rel.startsWith("client.chunkrender.") || rel.startsWith("chunkrender.")) {
            return AnvilModuleId.CHUNK_RENDER;
        }
        if (rel.startsWith("client.culling.") || rel.startsWith("culling.")) {
            return AnvilModuleId.CLIENT_CULLING;
        }
        if (rel.startsWith("client.render_ebe.") || rel.startsWith("render_ebe.") || rel.startsWith("client.ebe.") || rel.startsWith("ebe.")) {
            return AnvilModuleId.CLIENT_CULLING;
        }
        if (rel.startsWith("client.batch.") || rel.startsWith("batch.")) {
            return AnvilModuleId.BATCH_IMMEDIATE;
        }
        if (rel.startsWith("client.shader.") || rel.startsWith("shader.")) {
            return AnvilModuleId.SHADER_PIPELINE;
        }
        if (rel.startsWith("client.gui_config.") || rel.startsWith("gui_config.") || rel.startsWith("client.gui.") || rel.startsWith("gui.")) {
            return null;
        }
        if (rel.indexOf('.') < 0) {
            if ("AnvilMixinPlugin".equals(rel)) {
                return null;
            }
            return AnvilModuleId.ENTITY_SPATIAL;
        }
        return null;
    }

    public List<String> discoverDynamicMixins(ClassLoader classLoader, Class<?> moduleAnchor) {
        return discoverDynamicMixins(classLoader, moduleAnchor, false);
    }

    public List<String> discoverDynamicMixins(ClassLoader classLoader, Class<?> moduleAnchor, boolean clientSide) {
        ClassLoader effectiveLoader = classLoader != null ? classLoader : ModuleRegistry.class.getClassLoader();
        Class<?> anchor = (moduleAnchor != null && effectiveLoader == moduleAnchor.getClassLoader()) ? moduleAnchor : null;
        Set<String> discovered = new LinkedHashSet<>();

        scanManifestGroup(MANIFEST_RESOURCE_DIR, SLICE_MANIFESTS, false, clientSide, effectiveLoader, anchor, discovered);

        for (String candidate : CANDIDATE_MIXINS) {
            maybeRegisterCandidate(candidate, clientSide, effectiveLoader, anchor, discovered);
        }

        if (clientSide) {
            scanManifestGroup(CLIENT_MANIFEST_RESOURCE_DIR, CLIENT_SLICE_MANIFESTS, true, true, effectiveLoader, anchor, discovered);
        }

        return discovered.isEmpty() ? null : List.copyOf(discovered);
    }

    private void scanManifestGroup(
        String resourceDir,
        List<String> slices,
        boolean clientManifest,
        boolean clientSide,
        ClassLoader effectiveLoader,
        Class<?> anchor,
        Set<String> discovered
    ) {
        for (String slice : slices) {
            String manifestPath = resourceDir + slice + ".txt";
            Set<String> seenUrls = new LinkedHashSet<>();
            if (anchor != null) {
                URL moduleUrl = anchor.getResource("/" + manifestPath);
                if (moduleUrl != null && seenUrls.add(moduleUrl.toExternalForm())) {
                    readManifestUrl(moduleUrl, slice, clientManifest, clientSide, effectiveLoader, anchor, discovered);
                }
            }
            try {
                Enumeration<URL> urls = effectiveLoader.getResources(manifestPath);
                while (urls.hasMoreElements()) {
                    URL url = urls.nextElement();
                    if (seenUrls.add(url.toExternalForm())) {
                        readManifestUrl(url, slice, clientManifest, clientSide, effectiveLoader, anchor, discovered);
                    }
                }
            } catch (IOException ignored) {
            }
        }
    }

    private void readManifestUrl(
        URL url,
        String slice,
        boolean clientManifest,
        boolean clientSide,
        ClassLoader loader,
        Class<?> anchor,
        Set<String> discovered
    ) {
        try (InputStream in = url.openStream();
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String rawLine;
            while ((rawLine = reader.readLine()) != null) {
                String entry = rawLine.trim();
                if (entry.isEmpty()) {
                    continue;
                }
                if (entry.startsWith(MIXIN_PACKAGE_PREFIX)) {
                    entry = entry.substring(MIXIN_PACKAGE_PREFIX.length());
                }
                if (clientManifest) {
                    if (entry.indexOf('.') < 0) {
                        String clientCandidate = "client." + slice + "." + entry;
                        if (hasMixinClassResource(loader, anchor, clientCandidate)) {
                            maybeRegisterCandidate(clientCandidate, clientSide, loader, anchor, discovered);
                            continue;
                        }
                        entry = slice + "." + entry;
                    } else if (entry.startsWith(slice + ".")
                        && !hasMixinClassResource(loader, anchor, entry)
                        && hasMixinClassResource(loader, anchor, "client." + entry)) {
                        entry = "client." + entry;
                    }
                    maybeRegisterCandidate(entry, clientSide, loader, anchor, discovered);
                    continue;
                }
                if (entry.indexOf('.') < 0) {
                    if ("spatialv2".equals(slice)) {
                        String spatialCandidate = "spatial." + entry;
                        if (hasMixinClassResource(loader, anchor, spatialCandidate)) {
                            maybeRegisterCandidate(spatialCandidate, clientSide, loader, anchor, discovered);
                            continue;
                        }
                    }
                    entry = slice + "." + entry;
                }
                maybeRegisterCandidate(entry, clientSide, loader, anchor, discovered);
            }
        } catch (IOException ignored) {
        }
    }

    private void maybeRegisterCandidate(
        String relativeMixinName,
        boolean clientSide,
        ClassLoader loader,
        Class<?> anchor,
        Set<String> discovered
    ) {
        if (!hasMixinClassResource(loader, anchor, relativeMixinName)) {
            return;
        }
        if (shouldApplyMixin(MIXIN_PACKAGE_PREFIX + relativeMixinName, clientSide)) {
            discovered.add(relativeMixinName);
        }
    }

    private static boolean hasMixinClassResource(ClassLoader loader, Class<?> anchor, String relativeMixinName) {
        String relResource = MIXIN_RESOURCE_DIR + relativeMixinName.replace('.', '/') + ".class";
        if (anchor != null && anchor.getResource("/" + relResource) != null) {
            return true;
        }
        return loader != null && loader.getResource(relResource) != null;
    }

    public synchronized void evaluateEarly(
        Predicate<String> isModLoaded,
        Function<String, String> propertyLookup
    ) {
        Objects.requireNonNull(isModLoaded, "isModLoaded");
        Objects.requireNonNull(propertyLookup, "propertyLookup");

        this.modLoadedPredicate = isModLoaded;
        boolean globalDisabled = isTrue(propertyLookup.apply("anvil.disable"));
        this.globallyDisabled = globalDisabled;

        for (AnvilModuleId id : AnvilModuleId.values()) {
            AnvilModuleDescriptor current = descriptors.get(id);
            if (current.state() != ModuleState.UNINITIALIZED) {
                continue;
            }
            if (globalDisabled || isFalse(propertyLookup.apply("anvil.module." + id.key()))) {
                descriptors.put(id, new AnvilModuleDescriptor(id, ModuleState.DISABLED_CONFIG, "disabled by property"));
                continue;
            }

            String conflictHit = null;
            for (String conflictMod : id.conflictingModIds()) {
                if (isModLoaded.test(conflictMod)) {
                    conflictHit = conflictMod;
                    break;
                }
            }

            if (conflictHit != null) {
                descriptors.put(
                    id,
                    new AnvilModuleDescriptor(id, ModuleState.YIELDED_CONFLICT, "yielded to " + conflictHit)
                );
            }
        }
        this.earlyEvaluated = true;
        refreshFastPathFlags();
    }

    public synchronized void activateRuntime(boolean nativeAvailable, String nativeDetail) {
        activateRuntime(nativeAvailable, nativeDetail, false);
    }

    public synchronized void activateRuntime(boolean nativeAvailable, String nativeDetail, boolean clientEnvAvailable) {
        if (!earlyEvaluated) {
            evaluateEarly(modId -> false, System::getProperty);
        }
        String fallbackReason = (nativeDetail == null || nativeDetail.isBlank()) ? "java fallback" : nativeDetail;

        for (AnvilModuleId id : AnvilModuleId.values()) {
            AnvilModuleDescriptor current = descriptors.get(id);
            if (current.state() == ModuleState.YIELDED_CONFLICT || current.state() == ModuleState.DISABLED_CONFIG) {
                continue;
            }
            if (id.clientOnly() && !clientEnvAvailable) {
                descriptors.put(id, new AnvilModuleDescriptor(id, ModuleState.FALLBACK_JAVA, "gpu client required"));
            } else if (nativeAvailable && id.nativeKernelImplemented()) {
                descriptors.put(id, new AnvilModuleDescriptor(id, ModuleState.ACTIVE_NATIVE, "zig native active"));
            } else if (!id.nativeKernelImplemented()) {
                descriptors.put(id, new AnvilModuleDescriptor(id, ModuleState.FALLBACK_JAVA, "not implemented"));
            } else {
                descriptors.put(id, new AnvilModuleDescriptor(id, ModuleState.FALLBACK_JAVA, fallbackReason));
            }
        }
        this.runtimeActivated = true;
        refreshFastPathFlags();
    }

    public synchronized boolean shouldApplyMixin(String mixinClassName) {
        return shouldApplyMixin(mixinClassName, false);
    }

    public synchronized boolean shouldApplyMixin(String mixinClassName, boolean clientSide) {
        if (mixinClassName != null && !mixinClassName.isBlank()) {
            String rel = mixinClassName.startsWith(MIXIN_PACKAGE_PREFIX)
                ? mixinClassName.substring(MIXIN_PACKAGE_PREFIX.length())
                : mixinClassName;
            if ("LevelMixin".equals(rel)) {
                return descriptors.get(AnvilModuleId.ENTITY_SPATIAL).state().allowsMixinInjection()
                    || descriptors.get(AnvilModuleId.LIGHTING_REDSTONE).state().allowsMixinInjection();
            }
            if ("client.culling.CompiledSectionMeshMixin".equals(rel) || "culling.CompiledSectionMeshMixin".equals(rel)) {
                return clientSide && (
                    descriptors.get(AnvilModuleId.CHUNK_RENDER).state().allowsMixinInjection()
                        || descriptors.get(AnvilModuleId.CLIENT_CULLING).state().allowsMixinInjection()
                );
            }
            if (rel.equals("client.gui.LevelRendererDeferChunkMixin")
                || rel.equals("client.gui.LevelRendererTranslucentResortMixin")
                || rel.equals("client.gui.SectionRenderDispatcherThreadCapMixin")
                || rel.equals("client.gui.LeavesBlockMixin")) {
                return clientSide
                    && !this.globallyDisabled
                    && descriptors.get(AnvilModuleId.CHUNK_RENDER).state().allowsMixinInjection()
                    && !this.modLoadedPredicate.test("sodium")
                    && !this.modLoadedPredicate.test("embeddium");
            }
            if (rel.equals("client.ebe.SectionCompilerEbeMixin")) {
                return clientSide
                    && descriptors.get(AnvilModuleId.CHUNK_RENDER).state().allowsMixinInjection()
                    && !this.modLoadedPredicate.test("sodium")
                    && !this.modLoadedPredicate.test("embeddium")
                    && !this.modLoadedPredicate.test("enhancedblockentities");
            }
            if (rel.equals("client.ebe.BlockEntityRenderDispatcherMixin")) {
                return clientSide
                    && descriptors.get(AnvilModuleId.CLIENT_CULLING).state().allowsMixinInjection()
                    && !this.modLoadedPredicate.test("enhancedblockentities");
            }
            if (rel.equals("client.ebe.AbstractSignRendererMixin")
                || rel.equals("client.ebe.EntityRendererMixin")
                || rel.equals("client.ebe.BeaconRendererMixin")) {
                return clientSide
                    && descriptors.get(AnvilModuleId.CLIENT_CULLING).state().allowsMixinInjection()
                    && !this.modLoadedPredicate.test("moreculling");
            }
            if (rel.equals("client.ebe.ParticleEngineMixin")
                || rel.equals("client.ebe.QuadParticleGroupMixin")) {
                return clientSide
                    && descriptors.get(AnvilModuleId.CLIENT_CULLING).state().allowsMixinInjection()
                    && !this.modLoadedPredicate.test("particle_core");
            }
            if (rel.equals("server.tick.ExperienceOrbMixin")) {
                return descriptors.get(AnvilModuleId.ENTITY_SPATIAL).state().allowsMixinInjection()
                    && !this.modLoadedPredicate.test("clumps");
            }
            if (rel.equals("worldgen.pipeline.ChunkTerrainBuilderMixin")) {
                return descriptors.get(AnvilModuleId.WORLDGEN_IO).state().allowsMixinInjection()
                    && !this.modLoadedPredicate.test("noisium");
            }
            if (rel.startsWith("client.render_ebe.") || rel.startsWith("render_ebe.") || rel.startsWith("client.ebe.") || rel.startsWith("ebe.")) {
                return clientSide && (
                    descriptors.get(AnvilModuleId.CHUNK_RENDER).state().allowsMixinInjection()
                        || descriptors.get(AnvilModuleId.CLIENT_CULLING).state().allowsMixinInjection()
                );
            }
            if (rel.startsWith("client.gui_config.") || rel.startsWith("gui_config.") || rel.startsWith("client.gui.") || rel.startsWith("gui.")) {
                return clientSide && !this.globallyDisabled;
            }
            if (rel.startsWith("client.model_memory.") || rel.startsWith("model_memory.")) {
                return clientSide && descriptors.get(AnvilModuleId.OFFHEAP_CORE).state().allowsMixinInjection();
            }
        }
        AnvilModuleId owner = resolveMixinOwner(mixinClassName);
        if (owner == null) {
            return true;
        }
        if (owner.clientOnly() && !clientSide) {
            return false;
        }
        return descriptors.get(owner).state().allowsMixinInjection();
    }

    public synchronized AnvilModuleDescriptor descriptor(AnvilModuleId id) {
        return descriptors.get(id);
    }

    public synchronized ModuleState state(AnvilModuleId id) {
        Objects.requireNonNull(id, "id");
        int bit = 1 << id.ordinal();
        if (forceFallbackOverride || (dispatchFallbackOverrideMask & bit) != 0) {
            AnvilModuleDescriptor d = descriptors.get(id);
            if (d.state() == ModuleState.ACTIVE_NATIVE) {
                return ModuleState.FALLBACK_JAVA;
            }
        }
        return descriptors.get(id).state();
    }

    public synchronized List<AnvilModuleDescriptor> snapshot() {
        return List.copyOf(descriptors.values());
    }

    public boolean isModuleNativeActive(AnvilModuleId id) {
        return (activeNativeMask & (1 << id.ordinal())) != 0;
    }

    public boolean isModuleDispatchNativeActive(AnvilModuleId id) {
        return (dispatchNativeMask & (1 << id.ordinal())) != 0;
    }

    public synchronized void setModuleDispatchFallbackOverride(AnvilModuleId id, boolean fallback) {
        Objects.requireNonNull(id, "id");
        int bit = 1 << id.ordinal();
        int nextMask = fallback ? (dispatchFallbackOverrideMask | bit) : (dispatchFallbackOverrideMask & ~bit);
        if (nextMask != dispatchFallbackOverrideMask) {
            dispatchFallbackOverrideMask = nextMask;
            refreshFastPathFlags();
        }
    }

    public boolean isEntitySpatialNativeActive() {
        return entitySpatialNativeFastPath;
    }

    public boolean isEntitySpatialQueryNativeActive() {
        return entitySpatialQueryNativeFastPath;
    }

    public synchronized void setForceFallbackOverride(boolean forceFallback) {
        if (this.forceFallbackOverride != forceFallback) {
            this.forceFallbackOverride = forceFallback;
            this.syncEpoch++;
            refreshFastPathFlags();
        }
    }

    public synchronized void setQueryDispatchFallbackOverride(boolean queryFallback) {
        setModuleDispatchFallbackOverride(AnvilModuleId.ENTITY_SPATIAL, queryFallback);
    }

    public int syncEpoch() {
        return syncEpoch;
    }

    private void refreshFastPathFlags() {
        int nextActive = 0;
        if (!forceFallbackOverride) {
            for (AnvilModuleId id : AnvilModuleId.values()) {
                AnvilModuleDescriptor d = descriptors.get(id);
                if (d != null && d.state() == ModuleState.ACTIVE_NATIVE) {
                    nextActive |= (1 << id.ordinal());
                }
            }
        }
        int nextDispatch = nextActive & ~dispatchFallbackOverrideMask;
        int spatialBit = 1 << AnvilModuleId.ENTITY_SPATIAL.ordinal();
        this.activeNativeMask = nextActive;
        this.dispatchNativeMask = nextDispatch;
        this.entitySpatialNativeFastPath = (nextActive & spatialBit) != 0;
        this.entitySpatialQueryNativeFastPath = (nextDispatch & spatialBit) != 0;
    }

    private static boolean isTrue(String value) {
        return value != null && "true".equalsIgnoreCase(value.trim());
    }

    private static boolean isFalse(String value) {
        return value != null && "false".equalsIgnoreCase(value.trim());
    }
}
