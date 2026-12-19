package dev.itsuki.anvil.client.shader;

import com.mojang.blaze3d.pipeline.GlslCompiler;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.util.ShaderCompileException;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.PreprocessedStage;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.SpvStageArtifact;
import dev.itsuki.anvil.client.shader.AnvilShaderProgramLayoutV4Snapshot.ReflectedUniformVar;
import dev.itsuki.anvil.client.shader.AnvilShaderpackSource.FileEntrySlice;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Stream;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;

public final class AnvilShaderpackLoader {
    public static final int SPIRV_MAGIC_LE = 0x07230203;
    private static final char SLASH_CH = (char) 47;
    private static final char STAR_CH = (char) 42;
    private static final int DEFAULT_MAX_INCLUDE_DEPTH = 32;
    private static final int DEFAULT_TARGET_GLSL_VERSION = 450;

    private static final ShaderDefines EMPTY_SHADER_DEFINES = new ShaderDefines(Map.of(), Set.of());
    private static final ShaderSource EMPTY_SHADER_SOURCE = new ShaderSource() {
        @Override
        public String getShader(Identifier id, ShaderType type) {
            return null;
        }

        @Override
        public CachedIncludeSource getInclude(Identifier id) {
            return null;
        }

        @Override
        public void close() {}
    };

    private static final LongAdder TOTAL_SHADERS_PREPROCESSED = new LongAdder();
    private static final LongAdder TOTAL_BYTES_SCANNED = new LongAdder();
    private static final LongAdder TOTAL_INCLUDES_EXPANDED = new LongAdder();
    private static final LongAdder TOTAL_COMPILER_INVOCATIONS = new LongAdder();
    private static final ThreadLocal<BoundPackContext> BOUND_PACK_CONTEXT = new ThreadLocal<>();

    private record BoundPackContext(AnvilShaderpackSource source, int entryFileIndex, int stageKind, int faultMode) {}

    private static volatile int faultModeOverride = ShaderLayouts.ANVIL_SHADER_FAULT_NONE;
    private static final Map<Path, CachedPackEntry> DISCOVERED_CACHE = new ConcurrentHashMap<>();

    private record CachedPackEntry(long lastModifiedMillis, boolean nativeUsed, AnvilCompiledShaderpack pack) {}

    public record PreprocessOutcome(String glslSource, AnvilShaderDirectivesSnapshot directives) {}

    record PreprocessOutcomeV4(
        String glslSource,
        AnvilShaderDirectivesSnapshot directives,
        AnvilShaderProgramLayoutV4Snapshot layout
    ) {}

    private static final ThreadLocal<NativeScratch> SCRATCH = ThreadLocal.withInitial(NativeScratch::new);

    private static final class NativeScratch {
        private Arena arena = Arena.ofAuto();
        private int propsCap = 16384;
        private int blobCap = 65536;
        private int outCap = 262144;
        private int filesCap = 256;
        private int spansCap = 256;
        private int uniformsCap = 512;
        private int uniformNamesCap = 16384;

        private MemorySegment propsSeg = arena.allocate(propsCap, 8L);
        private MemorySegment blobSeg = arena.allocate(blobCap, 8L);
        private MemorySegment outSeg = arena.allocate(outCap, 8L);
        private MemorySegment filesSeg = arena.allocate(ShaderLayouts.FILE_ENTRY_LAYOUT, filesCap);
        private MemorySegment spansSeg = arena.allocate(ShaderLayouts.PROPERTY_SPAN_LAYOUT, spansCap);
        private MemorySegment uniformsSeg = arena.allocate(ShaderLayouts.UNIFORM_VAR_LAYOUT, uniformsCap);
        private MemorySegment uniformNamesSeg = arena.allocate(uniformNamesCap, 8L);
        private MemorySegment cfgSeg = arena.allocate(ShaderLayouts.PREPROCESS_CONFIG_LAYOUT);
        private MemorySegment directivesSeg = arena.allocate(ShaderLayouts.DIRECTIVES_LAYOUT);
        private MemorySegment layoutV4Seg = arena.allocate(ShaderLayouts.PROGRAM_LAYOUT_V4);
        private MemorySegment statsSeg = arena.allocate(ShaderLayouts.SHADER_STATS_LAYOUT);
        private MemorySegment outLenSeg = arena.allocate(ValueLayout.JAVA_INT);
        private MemorySegment outCountSeg = arena.allocate(ValueLayout.JAVA_INT);
        private AnvilShaderpackSource lastStagedSource;

        void ensureCaps(int reqProps, int reqBlob, int reqOut, int reqFiles, int reqSpans, int reqUniforms, int reqNames) {
            if (reqProps <= propsCap
                && reqBlob <= blobCap
                && reqOut <= outCap
                && reqFiles <= filesCap
                && reqSpans <= spansCap
                && reqUniforms <= uniformsCap
                && reqNames <= uniformNamesCap) {
                return;
            }
            propsCap = Math.max(propsCap, nextPow2(Math.max(64, reqProps)));
            blobCap = Math.max(blobCap, nextPow2(Math.max(64, reqBlob)));
            outCap = Math.max(outCap, nextPow2(Math.max(256, reqOut)));
            filesCap = Math.max(filesCap, nextPow2(Math.max(16, reqFiles)));
            spansCap = Math.max(spansCap, nextPow2(Math.max(32, reqSpans)));
            uniformsCap = Math.max(uniformsCap, nextPow2(Math.max(32, reqUniforms)));
            uniformNamesCap = Math.max(uniformNamesCap, nextPow2(Math.max(512, reqNames)));
            arena = Arena.ofAuto();
            propsSeg = arena.allocate(propsCap, 8L);
            blobSeg = arena.allocate(blobCap, 8L);
            outSeg = arena.allocate(outCap, 8L);
            filesSeg = arena.allocate(ShaderLayouts.FILE_ENTRY_LAYOUT, filesCap);
            spansSeg = arena.allocate(ShaderLayouts.PROPERTY_SPAN_LAYOUT, spansCap);
            uniformsSeg = arena.allocate(ShaderLayouts.UNIFORM_VAR_LAYOUT, uniformsCap);
            uniformNamesSeg = arena.allocate(uniformNamesCap, 8L);
            cfgSeg = arena.allocate(ShaderLayouts.PREPROCESS_CONFIG_LAYOUT);
            directivesSeg = arena.allocate(ShaderLayouts.DIRECTIVES_LAYOUT);
            layoutV4Seg = arena.allocate(ShaderLayouts.PROGRAM_LAYOUT_V4);
            statsSeg = arena.allocate(ShaderLayouts.SHADER_STATS_LAYOUT);
            outLenSeg = arena.allocate(ValueLayout.JAVA_INT);
            outCountSeg = arena.allocate(ValueLayout.JAVA_INT);
            lastStagedSource = null;
        }

        void stageSource(AnvilShaderpackSource source) {
            if (lastStagedSource == source) {
                return;
            }
            byte[] blob = source.blobUtf8();
            List<FileEntrySlice> files = source.files();
            if (blob.length > 0) {
                MemorySegment.copy(blob, 0, blobSeg, ValueLayout.JAVA_BYTE, 0L, blob.length);
            }
            long entryStride = ShaderLayouts.FILE_ENTRY_LAYOUT.byteSize();
            for (int i = 0; i < files.size(); i++) {
                FileEntrySlice f = files.get(i);
                long base = (long) i * entryStride;
                filesSeg.set(ValueLayout.JAVA_INT, base, f.pathOffset());
                filesSeg.set(ValueLayout.JAVA_INT, base + 4L, f.pathLen());
                filesSeg.set(ValueLayout.JAVA_INT, base + 8L, f.dataOffset());
                filesSeg.set(ValueLayout.JAVA_INT, base + 12L, f.dataLen());
            }
            lastStagedSource = source;
        }

        private static int nextPow2(int v) {
            int high = Integer.highestOneBit(Math.max(1, v - 1));
            return (high <= 0 || high >= (1 << 30)) ? v : (high << 1);
        }
    }

    private AnvilShaderpackLoader() {}

    public static void setFaultMode(int faultMode) {
        faultModeOverride = faultMode;
    }

    public static int faultMode() {
        return faultModeOverride;
    }

    public static void resetStats() {
        TOTAL_SHADERS_PREPROCESSED.reset();
        TOTAL_BYTES_SCANNED.reset();
        TOTAL_INCLUDES_EXPANDED.reset();
        TOTAL_COMPILER_INVOCATIONS.reset();
        AnvilShadowCullBridge.resetStats();
    }

    public static void recordCompilerInvocation() {
        TOTAL_COMPILER_INVOCATIONS.increment();
    }

    public static long totalCompilerInvocations() {
        return TOTAL_COMPILER_INVOCATIONS.sum();
    }

    public static String maybeAdaptBoundPackSource(String rawSource) {
        BoundPackContext ctx = BOUND_PACK_CONTEXT.get();
        if (ctx == null || rawSource == null) {
            return rawSource;
        }
        boolean useNative = ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE)
            && ShaderNative.globalOrNull() != null;
        PreprocessOutcome outcome = useNative
            ? preprocessGlslNative(
                ShaderNative.globalOrNull(),
                ctx.source(),
                ctx.entryFileIndex(),
                ctx.stageKind(),
                DEFAULT_MAX_INCLUDE_DEPTH,
                DEFAULT_TARGET_GLSL_VERSION,
                ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL,
                ctx.faultMode()
            )
            : preprocessGlslJava(
                ctx.source(),
                ctx.entryFileIndex(),
                ctx.stageKind(),
                DEFAULT_MAX_INCLUDE_DEPTH,
                DEFAULT_TARGET_GLSL_VERSION,
                ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL,
                ctx.faultMode()
            );
        return outcome.glslSource();
    }

    public static SpvStageArtifact compileRawWithBoundPack(
        GlslCompiler compiler,
        DeviceInfo deviceInfo,
        AnvilShaderpackSource source,
        int entryFileIndex,
        int stageKind,
        int faultMode
    ) throws ShaderCompileException {
        BOUND_PACK_CONTEXT.set(new BoundPackContext(source, entryFileIndex, stageKind, faultMode));
        try {
            String raw = source.readFileDataString(entryFileIndex);
            String path = source.files().get(entryFileIndex).path();
            return compileStageToSpv(compiler, deviceInfo, path, stageKind, raw, null);
        } finally {
            BOUND_PACK_CONTEXT.remove();
        }
    }

    public static AnvilShaderStatsSnapshot snapshotStats() {
        return new AnvilShaderStatsSnapshot(
            TOTAL_SHADERS_PREPROCESSED.sum(),
            TOTAL_BYTES_SCANNED.sum(),
            TOTAL_INCLUDES_EXPANDED.sum(),
            AnvilShadowCullBridge.totalCandidatesTested(),
            AnvilShadowCullBridge.totalCastersEmitted()
        );
    }

    public static void clearCache() {
        DISCOVERED_CACHE.clear();
    }

    public static List<AnvilCompiledShaderpack> discoverAndRefreshCache(Path shaderpacksDir) {
        if (shaderpacksDir == null || !Files.isDirectory(shaderpacksDir)) {
            return List.of();
        }
        boolean nativeActive = ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE)
            && ShaderNative.globalOrNull() != null;
        List<Path> candidates;
        try (Stream<Path> list = Files.list(shaderpacksDir)) {
            candidates = list
                .filter(AnvilShaderpackLoader::isCandidatePackPath)
                .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                .toList();
        } catch (IOException e) {
            return List.of();
        }

        List<AnvilCompiledShaderpack> loaded = new ArrayList<>(candidates.size());
        for (Path candidate : candidates) {
            try {
                Path abs = candidate.toAbsolutePath().normalize();
                long mtime = Files.getLastModifiedTime(abs).toMillis();
                CachedPackEntry cached = DISCOVERED_CACHE.get(abs);
                if (cached != null && cached.lastModifiedMillis() == mtime && cached.nativeUsed() == nativeActive) {
                    loaded.add(cached.pack());
                    continue;
                }
                AnvilCompiledShaderpack compiled = loadPack(abs, !nativeActive);
                DISCOVERED_CACHE.put(abs, new CachedPackEntry(mtime, compiled.nativePreprocessed(), compiled));
                loaded.add(compiled);
            } catch (IOException | RuntimeException ignored) {
            }
        }
        return Collections.unmodifiableList(loaded);
    }

    private static boolean isCandidatePackPath(Path p) {
        if (Files.isRegularFile(p)) {
            return p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip");
        }
        if (Files.isDirectory(p)) {
            return Files.isDirectory(p.resolve("shaders")) || Files.isRegularFile(p.resolve("shaders.properties"));
        }
        return false;
    }

    private static AnvilCompiledShaderpack loadPack(Path packPath, boolean forceJavaFallback) throws IOException {
        AnvilShaderpackSource source = AnvilShaderpackSource.load(packPath);
        return compileSource(source, forceJavaFallback, faultModeOverride);
    }

    private static AnvilCompiledShaderpack compileSource(
        AnvilShaderpackSource source,
        boolean forceJavaFallback,
        int faultMode
    ) {
        Objects.requireNonNull(source, "source");
        ShaderNative api = (!forceJavaFallback && ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE))
            ? ShaderNative.globalOrNull()
            : null;
        return compileSourceWithApi(source, api, faultMode);
    }

    public static AnvilCompiledShaderpack compileSourceWithApi(
        AnvilShaderpackSource source,
        ShaderNative nativeApiOrNull,
        int faultMode
    ) {
        Objects.requireNonNull(source, "source");
        Map<String, String> props = nativeApiOrNull != null
            ? parsePropertiesNative(nativeApiOrNull, source.propertiesUtf8())
            : parsePropertiesJava(source.propertiesUtf8());
        boolean usedNative = nativeApiOrNull != null;

        Map<String, PreprocessedStage> stages = new LinkedHashMap<>();
        List<FileEntrySlice> files = source.files();
        for (int i = 0; i < files.size(); i++) {
            String path = files.get(i).path();
            String lower = path.toLowerCase(Locale.ROOT);
            int stageKind;
            if (lower.endsWith(".vsh")) {
                stageKind = ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX;
            } else if (lower.endsWith(".fsh")) {
                stageKind = ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT;
            } else {
                continue;
            }

            PreprocessOutcome outcome = nativeApiOrNull != null
                ? preprocessGlslNative(
                    nativeApiOrNull,
                    source,
                    i,
                    stageKind,
                    DEFAULT_MAX_INCLUDE_DEPTH,
                    DEFAULT_TARGET_GLSL_VERSION,
                    ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL,
                    faultMode
                )
                : preprocessGlslJava(
                    source,
                    i,
                    stageKind,
                    DEFAULT_MAX_INCLUDE_DEPTH,
                    DEFAULT_TARGET_GLSL_VERSION,
                    ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL,
                    faultMode
                );
            stages.put(path, new PreprocessedStage(path, stageKind, outcome.glslSource(), outcome.directives()));
        }

        return new AnvilCompiledShaderpack(
            source.packName(),
            source.sourcePath(),
            Collections.unmodifiableMap(props),
            Collections.unmodifiableMap(stages),
            usedNative
        );
    }

    static int defaultV4FlagsForStagePath(String path, int stageKind) {
        String lower = path.toLowerCase(Locale.ROOT);
        int slash = lower.lastIndexOf('/');
        String fileName = slash >= 0 ? lower.substring(slash + 1) : lower;
        int flags = ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL | ShaderLayouts.ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER;
        if (fileName.startsWith("shadow.") || fileName.startsWith("shadow_")) {
            flags |= ShaderLayouts.ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS;
        } else if (stageKind == ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX
            && (fileName.startsWith("composite")
                || fileName.startsWith("final.")
                || fileName.startsWith("deferred")
                || fileName.startsWith("begin")
                || fileName.startsWith("prepare"))) {
            flags |= ShaderLayouts.ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS;
        }
        return flags;
    }

    public static AnvilCompiledShaderpack compileSourceV4WithApi(
        AnvilShaderpackSource source,
        ShaderNative nativeApiOrNull,
        int faultMode
    ) {
        Objects.requireNonNull(source, "source");
        Map<String, String> props = nativeApiOrNull != null
            ? parsePropertiesNative(nativeApiOrNull, source.propertiesUtf8())
            : parsePropertiesJava(source.propertiesUtf8());
        boolean usedNative = nativeApiOrNull != null;

        Map<String, PreprocessedStage> stages = new LinkedHashMap<>();
        List<FileEntrySlice> files = source.files();
        for (int i = 0; i < files.size(); i++) {
            String path = files.get(i).path();
            String lower = path.toLowerCase(Locale.ROOT);
            if (isInactiveDimensionShaderPath(lower)) {
                continue;
            }
            int stageKind;
            if (lower.endsWith(".vsh")) {
                stageKind = ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX;
            } else if (lower.endsWith(".fsh")) {
                stageKind = ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT;
            } else {
                continue;
            }

            int flags = defaultV4FlagsForStagePath(path, stageKind);
            PreprocessOutcomeV4 outcome = nativeApiOrNull != null
                ? preprocessGlslV4Native(
                    nativeApiOrNull,
                    source,
                    i,
                    stageKind,
                    DEFAULT_MAX_INCLUDE_DEPTH,
                    DEFAULT_TARGET_GLSL_VERSION,
                    flags,
                    faultMode
                )
                : preprocessGlslV4Java(
                    source,
                    i,
                    stageKind,
                    DEFAULT_MAX_INCLUDE_DEPTH,
                    DEFAULT_TARGET_GLSL_VERSION,
                    flags,
                    faultMode
                );
            stages.put(
                path,
                new PreprocessedStage(path, stageKind, outcome.glslSource(), outcome.directives(), outcome.layout())
            );
        }

        return new AnvilCompiledShaderpack(
            source.packName(),
            source.sourcePath(),
            Collections.unmodifiableMap(props),
            Collections.unmodifiableMap(stages),
            usedNative
        );
    }

    private static boolean isInactiveDimensionShaderPath(String lowerPath) {
        if (!lowerPath.startsWith("shaders/world")) {
            return false;
        }
        int slash = lowerPath.indexOf('/', "shaders/".length());
        if (slash < 0) {
            return false;
        }
        String dimDir = lowerPath.substring("shaders/".length(), slash);
        return dimDir.startsWith("world") && !"world0".equals(dimDir);
    }

    public static List<SpvStageArtifact> compilePackToSpv(
        AnvilCompiledShaderpack pack,
        GlslCompiler compiler,
        DeviceInfo deviceInfo
    ) throws ShaderCompileException {
        Objects.requireNonNull(pack, "pack");
        Objects.requireNonNull(compiler, "compiler");
        Objects.requireNonNull(deviceInfo, "deviceInfo");

        List<SpvStageArtifact> artifacts = new ArrayList<>(pack.stages().size());
        for (PreprocessedStage stage : pack.stages().values()) {
            SpvStageArtifact art = compileStageToSpv(
                compiler,
                deviceInfo,
                stage.path(),
                stage.stageKind(),
                stage.glslSource(),
                stage.directives()
            );
            artifacts.add(art);
        }
        return Collections.unmodifiableList(artifacts);
    }

    public static SpvStageArtifact compileStageToSpv(
        GlslCompiler compiler,
        DeviceInfo deviceInfo,
        String stageName,
        int stageKind,
        String glslSource,
        AnvilShaderDirectivesSnapshot directives
    ) throws ShaderCompileException {
        ShaderType type = stageKind == ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT
            ? ShaderType.FRAGMENT
            : ShaderType.VERTEX;
        ByteBuffer spv = compiler.compileToSpv(
            stageName,
            glslSource,
            type,
            EMPTY_SHADER_DEFINES,
            EMPTY_SHADER_SOURCE,
            deviceInfo
        );
        try {
            int rem = spv.remaining();
            if (rem < 20) {
                throw new IllegalStateException("SPIR-V binary too short for " + stageName + ": " + rem);
            }
            int pos = spv.position();
            int magic = spv.duplicate().order(ByteOrder.LITTLE_ENDIAN).getInt(pos);
            if (magic != SPIRV_MAGIC_LE) {
                throw new IllegalStateException(
                    "Invalid SPIR-V magic for " + stageName + ": 0x" + Integer.toHexString(magic)
                );
            }
            return new SpvStageArtifact(stageName, stageKind, rem, magic, directives);
        } finally {
            MemoryUtil.memFree(spv);
        }
    }

    public static Map<String, String> parsePropertiesNative(ShaderNative api, byte[] utf8) {
        Objects.requireNonNull(api, "api");
        Objects.requireNonNull(utf8, "utf8");
        if (utf8.length == 0) {
            return Map.of();
        }
        NativeScratch scratch = SCRATCH.get();
        int normCap = Math.max(256, utf8.length * 2 + 64);
        int spansCap = Math.max(32, countNewlines(utf8) + 8);
        while (true) {
            scratch.ensureCaps(Math.max(16, utf8.length), 16, normCap, 16, spansCap, 32, 512);
            MemorySegment.copy(utf8, 0, scratch.propsSeg, ValueLayout.JAVA_BYTE, 0L, utf8.length);
            scratch.outLenSeg.set(ValueLayout.JAVA_INT, 0L, 0);
            scratch.outCountSeg.set(ValueLayout.JAVA_INT, 0L, 0);

            int rc = api.parsePropertiesRaw(
                scratch.propsSeg,
                utf8.length,
                scratch.outSeg,
                normCap,
                scratch.outLenSeg,
                scratch.spansSeg,
                spansCap,
                scratch.outCountSeg
            );
            if (rc == AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL) {
                normCap = Math.multiplyExact(normCap, 2);
                spansCap = Math.multiplyExact(spansCap, 2);
                continue;
            }
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new IllegalArgumentException("anvil_shader_parse_properties failed with rc=" + rc);
            }
            int normLen = scratch.outLenSeg.get(ValueLayout.JAVA_INT, 0L);
            int spanCount = scratch.outCountSeg.get(ValueLayout.JAVA_INT, 0L);
            byte[] normBytes = new byte[normLen];
            if (normLen > 0) {
                MemorySegment.copy(scratch.outSeg, ValueLayout.JAVA_BYTE, 0L, normBytes, 0, normLen);
            }
            Map<String, String> out = new LinkedHashMap<>(spanCount);
            long stride = ShaderLayouts.PROPERTY_SPAN_LAYOUT.byteSize();
            for (int i = 0; i < spanCount; i++) {
                long base = (long) i * stride;
                int kOff = scratch.spansSeg.get(ValueLayout.JAVA_INT, base);
                int kLen = scratch.spansSeg.get(ValueLayout.JAVA_INT, base + 4L);
                int vOff = scratch.spansSeg.get(ValueLayout.JAVA_INT, base + 8L);
                int vLen = scratch.spansSeg.get(ValueLayout.JAVA_INT, base + 12L);
                String key = new String(normBytes, kOff, kLen, StandardCharsets.UTF_8);
                String val = new String(normBytes, vOff, vLen, StandardCharsets.UTF_8);
                out.put(key, val);
            }
            return Collections.unmodifiableMap(out);
        }
    }

    public static Map<String, String> parsePropertiesJava(byte[] utf8) {
        Objects.requireNonNull(utf8, "utf8");
        if (utf8.length == 0) {
            return Map.of();
        }
        int start = 0;
        if (utf8.length >= 3
            && (utf8[0] & 0xFF) == 0xEF
            && (utf8[1] & 0xFF) == 0xBB
            && (utf8[2] & 0xFF) == 0xBF) {
            start = 3;
        }
        String text = new String(utf8, start, utf8.length - start, StandardCharsets.UTF_8);
        List<String> lines = splitPhysicalLines(text);
        Map<String, String> out = new LinkedHashMap<>();

        int idx = 0;
        while (idx < lines.size()) {
            String raw = lines.get(idx);
            String leadTrim = trimLeadingHorizontal(raw);
            if (leadTrim.isEmpty() || leadTrim.charAt(0) == '#') {
                idx++;
                continue;
            }
            StringBuilder logical = new StringBuilder(raw);
            while (endsWithOddBackslashes(logical)) {
                logical.setLength(logical.length() - 1);
                idx++;
                if (idx >= lines.size()) {
                    break;
                }
                logical.append(trimLeadingHorizontal(lines.get(idx)));
            }
            idx++;

            String full = trimHorizontal(logical.toString());
            if (full.isEmpty() || full.charAt(0) == '#') {
                continue;
            }
            int eqIdx = full.indexOf('=');
            int sepIdx = eqIdx >= 0 ? eqIdx : full.indexOf(':');
            String key;
            String val;
            if (sepIdx >= 0) {
                key = trimHorizontal(full.substring(0, sepIdx));
                val = trimHorizontal(full.substring(sepIdx + 1));
            } else {
                key = full;
                val = "";
            }
            if (!key.isEmpty()) {
                out.put(key, val);
            }
        }
        return Collections.unmodifiableMap(out);
    }

    public static PreprocessOutcome preprocessGlslNative(
        ShaderNative api,
        AnvilShaderpackSource source,
        int entryFileIndex,
        int stageKind,
        int maxIncludeDepth,
        int targetGlslVersion,
        int flags,
        int faultMode
    ) {
        int outCap = Math.max(8192, source.blobUtf8().length * 2 + 4096);
        while (true) {
            NativePreprocessAttempt attempt = tryPreprocessGlslNative(
                api,
                source,
                entryFileIndex,
                stageKind,
                maxIncludeDepth,
                targetGlslVersion,
                flags,
                faultMode,
                outCap
            );
            if (attempt.rc() == AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL) {
                outCap = Math.multiplyExact(outCap, 2);
                continue;
            }
            if (attempt.rc() != AnvilLayouts.ANVIL_OK) {
                throw new IllegalArgumentException("anvil_shader_preprocess_glsl failed with rc=" + attempt.rc());
            }
            return attempt.outcome();
        }
    }

    public record NativePreprocessAttempt(int rc, PreprocessOutcome outcome) {}

    public static NativePreprocessAttempt tryPreprocessGlslNative(
        ShaderNative api,
        AnvilShaderpackSource source,
        int entryFileIndex,
        int stageKind,
        int maxIncludeDepth,
        int targetGlslVersion,
        int flags,
        int faultMode,
        int outCap
    ) {
        Objects.requireNonNull(api, "api");
        Objects.requireNonNull(source, "source");

        byte[] blob = source.blobUtf8();
        List<FileEntrySlice> files = source.files();
        NativeScratch scratch = SCRATCH.get();
        scratch.ensureCaps(16, Math.max(16, blob.length), Math.max(16, outCap), Math.max(1, files.size()), 32, 32, 512);
        scratch.stageSource(source);

        scratch.cfgSeg.set(ValueLayout.JAVA_INT, 0L, entryFileIndex);
        scratch.cfgSeg.set(ValueLayout.JAVA_INT, 4L, stageKind);
        scratch.cfgSeg.set(ValueLayout.JAVA_INT, 8L, maxIncludeDepth);
        scratch.cfgSeg.set(ValueLayout.JAVA_INT, 12L, targetGlslVersion);
        scratch.cfgSeg.set(ValueLayout.JAVA_INT, 16L, flags);
        scratch.cfgSeg.set(ValueLayout.JAVA_INT, 20L, faultMode);
        scratch.directivesSeg.fill((byte) 0);
        scratch.statsSeg.fill((byte) 0);
        scratch.outLenSeg.set(ValueLayout.JAVA_INT, 0L, 0);

        int rc = api.preprocessGlslRaw(
            scratch.blobSeg,
            blob.length,
            scratch.filesSeg,
            files.size(),
            scratch.cfgSeg,
            scratch.outSeg,
            outCap,
            scratch.outLenSeg,
            scratch.directivesSeg,
            scratch.statsSeg
        );
        if (rc != AnvilLayouts.ANVIL_OK) {
            return new NativePreprocessAttempt(rc, null);
        }

        int outLen = scratch.outLenSeg.get(ValueLayout.JAVA_INT, 0L);
        byte[] glslBytes = new byte[outLen];
        if (outLen > 0) {
            MemorySegment.copy(scratch.outSeg, ValueLayout.JAVA_BYTE, 0L, glslBytes, 0, outLen);
        }
        AnvilShaderDirectivesSnapshot directives = ShaderNative.readDirectives(scratch.directivesSeg);
        AnvilShaderStatsSnapshot stats = ShaderNative.readStats(scratch.statsSeg);
        TOTAL_SHADERS_PREPROCESSED.add(stats.shadersPreprocessed());
        TOTAL_BYTES_SCANNED.add(stats.bytesScanned());
        TOTAL_INCLUDES_EXPANDED.add(stats.includesExpanded());

        return new NativePreprocessAttempt(
            AnvilLayouts.ANVIL_OK,
            new PreprocessOutcome(new String(glslBytes, StandardCharsets.UTF_8), directives)
        );
    }

    static PreprocessOutcomeV4 preprocessGlslV4Native(
        ShaderNative api,
        AnvilShaderpackSource source,
        int entryFileIndex,
        int stageKind,
        int maxIncludeDepth,
        int targetGlslVersion,
        int flags,
        int faultMode
    ) {
        Objects.requireNonNull(api, "api");
        Objects.requireNonNull(source, "source");

        int outCap = Math.max(262144, source.blobUtf8().length * 2 + 16384);
        int uniformsCap = 512;
        int namesCap = 16384;
        byte[] blob = source.blobUtf8();
        List<FileEntrySlice> files = source.files();
        NativeScratch scratch = SCRATCH.get();

        while (true) {
            scratch.ensureCaps(
                16,
                Math.max(16, blob.length),
                Math.max(16, outCap),
                Math.max(1, files.size()),
                32,
                uniformsCap,
                namesCap
            );
            scratch.stageSource(source);

            scratch.cfgSeg.set(ValueLayout.JAVA_INT, 0L, entryFileIndex);
            scratch.cfgSeg.set(ValueLayout.JAVA_INT, 4L, stageKind);
            scratch.cfgSeg.set(ValueLayout.JAVA_INT, 8L, maxIncludeDepth);
            scratch.cfgSeg.set(ValueLayout.JAVA_INT, 12L, targetGlslVersion);
            scratch.cfgSeg.set(ValueLayout.JAVA_INT, 16L, flags);
            scratch.cfgSeg.set(ValueLayout.JAVA_INT, 20L, faultMode);
            scratch.directivesSeg.fill((byte) 0);
            scratch.layoutV4Seg.fill((byte) 0);
            scratch.statsSeg.fill((byte) 0);
            scratch.outLenSeg.set(ValueLayout.JAVA_INT, 0L, 0);

            int rc = api.preprocessGlslV4Raw(
                scratch.blobSeg,
                blob.length,
                scratch.filesSeg,
                files.size(),
                scratch.cfgSeg,
                scratch.outSeg,
                outCap,
                scratch.outLenSeg,
                scratch.directivesSeg,
                scratch.layoutV4Seg,
                scratch.uniformsSeg,
                uniformsCap,
                scratch.uniformNamesSeg,
                namesCap,
                scratch.statsSeg
            );
            if (rc == AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL) {
                outCap = Math.multiplyExact(outCap, 2);
                uniformsCap = Math.multiplyExact(uniformsCap, 2);
                namesCap = Math.multiplyExact(namesCap, 2);
                continue;
            }
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new IllegalArgumentException("anvil_shader_preprocess_glsl_v4 failed with rc=" + rc);
            }

            int outLen = scratch.outLenSeg.get(ValueLayout.JAVA_INT, 0L);
            byte[] glslBytes = new byte[outLen];
            if (outLen > 0) {
                MemorySegment.copy(scratch.outSeg, ValueLayout.JAVA_BYTE, 0L, glslBytes, 0, outLen);
            }
            AnvilShaderDirectivesSnapshot directives = ShaderNative.readDirectives(scratch.directivesSeg);
            AnvilShaderProgramLayoutV4Snapshot layout = ShaderNative.readLayoutV4(
                scratch.layoutV4Seg,
                scratch.uniformsSeg,
                scratch.uniformNamesSeg,
                namesCap
            );
            AnvilShaderStatsSnapshot stats = ShaderNative.readStats(scratch.statsSeg);
            TOTAL_SHADERS_PREPROCESSED.add(stats.shadersPreprocessed());
            TOTAL_BYTES_SCANNED.add(stats.bytesScanned());
            TOTAL_INCLUDES_EXPANDED.add(stats.includesExpanded());

            return new PreprocessOutcomeV4(
                new String(glslBytes, StandardCharsets.UTF_8),
                directives,
                layout
            );
        }
    }

    static PreprocessOutcomeV4 preprocessGlslV4Java(
        AnvilShaderpackSource source,
        int entryFileIndex,
        int stageKind,
        int maxIncludeDepth,
        int targetGlslVersion,
        int flags,
        int faultMode
    ) {
        Objects.requireNonNull(source, "source");
        List<FileEntrySlice> files = source.files();
        if (files.isEmpty() || entryFileIndex < 0 || entryFileIndex >= files.size() || stageKind < 0 || stageKind > 1) {
            throw new IllegalArgumentException("Invalid preprocess config");
        }
        if (faultMode < 0 || faultMode > 3) {
            throw new IllegalArgumentException("Invalid fault mode: " + faultMode);
        }

        String[] canonicalPaths = new String[files.size()];
        for (int i = 0; i < files.size(); i++) {
            String canon = canonicalizePath(files.get(i).path());
            if (canon == null) {
                throw new IllegalArgumentException("Invalid file entry path: " + files.get(i).path());
            }
            canonicalPaths[i] = canon;
        }

        int effectiveMaxDepth = maxIncludeDepth <= 0 ? DEFAULT_MAX_INCLUDE_DEPTH : Math.min(maxIncludeDepth, 64);
        JavaPass1State pass1 = new JavaPass1State(faultMode);
        Deque<Integer> activeStack = new ArrayDeque<>();
        activeStack.push(entryFileIndex);
        walkPass1(source, canonicalPaths, entryFileIndex, 0, effectiveMaxDepth, activeStack, pass1);
        activeStack.pop();

        int v4Flags = flags & (
            ShaderLayouts.ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS
                | ShaderLayouts.ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER
                | ShaderLayouts.ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS
        );
        boolean isLegacy = pass1.sawCompatibility
            || pass1.detectedSourceVersion == 0
            || pass1.detectedSourceVersion == 110
            || pass1.detectedSourceVersion == 120
            || pass1.detectedSourceVersion == 130
            || pass1.detectedSourceVersion == 140
            || pass1.detectedSourceVersion == 150
            || pass1.detectedSourceVersion == 330;
        boolean doAdapt = (((flags & ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL) != 0)
            && (isLegacy || !pass1.looseUniforms.isEmpty() || v4Flags != 0))
            || v4Flags != 0;
        if (((flags & ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL) != 0) && isLegacy) {
            pass1.directiveFlags |= ShaderLayouts.ANVIL_SHADER_FLAG_LEGACY_LOWERED;
        }

        List<ReflectedUniformVar> reflectedVars = new ArrayList<>(pass1.looseUniforms.size());
        int uboCursor = 0;
        for (UniformField uf : pass1.looseUniforms.values()) {
            Std140TypeInfo tinfo = classifyStd140Type(uf.type());
            ArraySuffixInfo arrInfo = parseArraySuffixCount(uf.arraySuffix());
            int fieldOffset;
            int fieldSize;
            if (arrInfo.isArray()) {
                int arrAlign = Math.max(tinfo.baseAlign(), 16);
                int elemStride = alignUp(tinfo.elemSize(), 16);
                fieldOffset = alignUp(uboCursor, arrAlign);
                fieldSize = elemStride * arrInfo.count();
                uboCursor = alignUp(fieldOffset + fieldSize, 16);
            } else if (tinfo.isMatrix()) {
                fieldOffset = alignUp(uboCursor, 16);
                fieldSize = tinfo.matrixCols() * 16;
                uboCursor = fieldOffset + fieldSize;
            } else {
                fieldOffset = alignUp(uboCursor, tinfo.baseAlign());
                fieldSize = tinfo.elemSize();
                uboCursor = fieldOffset + fieldSize;
            }
            reflectedVars.add(new ReflectedUniformVar(
                uf.name(),
                tinfo.typeId(),
                fieldOffset,
                fieldSize,
                arrInfo.count()
            ));
        }
        int packTotalBytes = reflectedVars.isEmpty() ? 0 : alignUp(uboCursor, 16);
        AnvilShaderProgramLayoutV4Snapshot layout = new AnvilShaderProgramLayoutV4Snapshot(
            packTotalBytes,
            reflectedVars.size(),
            pass1.sampledColortexMask,
            pass1.sampledDepthtexMask,
            pass1.sampledShadowtexMask,
            pass1.unsupportedFeatureFlags,
            Collections.unmodifiableList(reflectedVars)
        );

        StringBuilder out = new StringBuilder(source.blobUtf8().length + 2048);
        JavaPass2State pass2 = new JavaPass2State(stageKind, faultMode, flags, true, doAdapt);
        finalizeVaryingLocations(pass1, pass2);
        if (doAdapt) {
            int ver = targetGlslVersion == 0 ? DEFAULT_TARGET_GLSL_VERSION : targetGlslVersion;
            emitAdaptedHeaderV4(out, ver, stageKind, flags, pass1);
        }

        activeStack.push(entryFileIndex);
        walkPass2(source, canonicalPaths, entryFileIndex, 0, effectiveMaxDepth, activeStack, pass2, out);
        activeStack.pop();

        List<Integer> targets = new ArrayList<>(pass1.drawbuffersCount);
        for (int i = 0; i < pass1.drawbuffersCount; i++) {
            targets.add(pass1.renderTargets[i]);
        }
        AnvilShaderDirectivesSnapshot directives = new AnvilShaderDirectivesSnapshot(
            pass1.drawbuffersCount,
            Collections.unmodifiableList(targets),
            pass1.rendertargetsMask,
            pass1.shadowMapResolution,
            pass1.shadowDistanceBits,
            pass1.sunPathRotationBits,
            pass1.ambientOcclusionLevelBits,
            pass1.detectedSourceVersion,
            pass1.directiveFlags,
            pass1.includesResolved
        );
        return new PreprocessOutcomeV4(out.toString(), directives, layout);
    }

    private static PreprocessOutcome preprocessGlslJava(
        AnvilShaderpackSource source,
        int entryFileIndex,
        int stageKind,
        int maxIncludeDepth,
        int targetGlslVersion,
        int flags,
        int faultMode
    ) {
        Objects.requireNonNull(source, "source");
        List<FileEntrySlice> files = source.files();
        if (files.isEmpty() || entryFileIndex < 0 || entryFileIndex >= files.size() || stageKind < 0 || stageKind > 1) {
            throw new IllegalArgumentException("Invalid preprocess config");
        }
        if (faultMode < 0 || faultMode > 3) {
            throw new IllegalArgumentException("Invalid fault mode: " + faultMode);
        }

        String[] canonicalPaths = new String[files.size()];
        for (int i = 0; i < files.size(); i++) {
            String canon = canonicalizePath(files.get(i).path());
            if (canon == null) {
                throw new IllegalArgumentException("Invalid file entry path: " + files.get(i).path());
            }
            canonicalPaths[i] = canon;
        }

        int effectiveMaxDepth = maxIncludeDepth <= 0 ? DEFAULT_MAX_INCLUDE_DEPTH : Math.min(maxIncludeDepth, 64);
        JavaPass1State pass1 = new JavaPass1State(faultMode);
        Deque<Integer> activeStack = new ArrayDeque<>();
        activeStack.push(entryFileIndex);
        walkPass1(source, canonicalPaths, entryFileIndex, 0, effectiveMaxDepth, activeStack, pass1);
        activeStack.pop();

        boolean isLegacy = pass1.sawCompatibility
            || pass1.detectedSourceVersion == 0
            || pass1.detectedSourceVersion == 110
            || pass1.detectedSourceVersion == 120
            || pass1.detectedSourceVersion == 130
            || pass1.detectedSourceVersion == 140
            || pass1.detectedSourceVersion == 150
            || pass1.detectedSourceVersion == 330;
        boolean doAdapt = ((flags & ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL) != 0) && isLegacy;
        if (doAdapt) {
            pass1.directiveFlags |= ShaderLayouts.ANVIL_SHADER_FLAG_LEGACY_LOWERED;
        }

        StringBuilder out = new StringBuilder(source.blobUtf8().length + 1024);
        JavaPass2State pass2 = new JavaPass2State(stageKind, faultMode, flags, false, doAdapt);
        finalizeVaryingLocations(pass1, pass2);
        if (doAdapt) {
            int ver = targetGlslVersion == 0 ? DEFAULT_TARGET_GLSL_VERSION : targetGlslVersion;
            emitAdaptedHeaderV3(out, ver, stageKind, pass1);
        }

        activeStack.push(entryFileIndex);
        walkPass2(source, canonicalPaths, entryFileIndex, 0, effectiveMaxDepth, activeStack, pass2, out);
        activeStack.pop();

        List<Integer> targets = new ArrayList<>(pass1.drawbuffersCount);
        for (int i = 0; i < pass1.drawbuffersCount; i++) {
            targets.add(pass1.renderTargets[i]);
        }
        AnvilShaderDirectivesSnapshot directives = new AnvilShaderDirectivesSnapshot(
            pass1.drawbuffersCount,
            Collections.unmodifiableList(targets),
            pass1.rendertargetsMask,
            pass1.shadowMapResolution,
            pass1.shadowDistanceBits,
            pass1.sunPathRotationBits,
            pass1.ambientOcclusionLevelBits,
            pass1.detectedSourceVersion,
            pass1.directiveFlags,
            pass1.includesResolved
        );
        return new PreprocessOutcome(out.toString(), directives);
    }

    private record UniformField(String type, String name, String arraySuffix) {}

    private record Std140TypeInfo(int typeId, int baseAlign, int elemSize, boolean isMatrix, int matrixCols) {}

    private record ArraySuffixInfo(boolean isArray, int count) {}

    private static final class JavaPass1State {
        final int faultMode;
        int drawbuffersCount;
        final int[] renderTargets = new int[8];
        int rendertargetsMask;
        int shadowMapResolution;
        int shadowDistanceBits;
        int sunPathRotationBits;
        int ambientOcclusionLevelBits;
        int detectedSourceVersion;
        boolean sawCompatibility;
        int directiveFlags;
        int includesResolved;
        int fragOutputsMask;
        int sampledColortexMask;
        int sampledDepthtexMask;
        int sampledShadowtexMask;
        int unsupportedFeatureFlags;
        final StringBuilder hoistedExtensions = new StringBuilder();
        final Map<String, UniformField> looseUniforms = new LinkedHashMap<>();
        final Map<String, Integer> varyings = new LinkedHashMap<>();

        JavaPass1State(int faultMode) {
            this.faultMode = faultMode;
        }
    }

    private static final class JavaPass2State {
        final int stageKind;
        final int faultMode;
        final int flags;
        final boolean v4Mode;
        final boolean doAdapt;
        int nextAttrLocation = 5;
        int usedVaryingMask;
        final Map<String, Integer> assignedVaryings = new LinkedHashMap<>();

        JavaPass2State(int stageKind, int faultMode, int flags, boolean v4Mode, boolean doAdapt) {
            this.stageKind = stageKind;
            this.faultMode = faultMode;
            this.flags = flags;
            this.v4Mode = v4Mode;
            this.doAdapt = doAdapt;
        }
    }

    private record StrippedLine(String code, boolean inBlockCommentAfter) {}

    private static int alignUp(int v, int alignment) {
        int mask = alignment - 1;
        return (v + mask) & ~mask;
    }

    private static Std140TypeInfo classifyStd140Type(String type) {
        return switch (type) {
            case "float" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_FLOAT, 4, 4, false, 0);
            case "vec2" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_VEC2, 8, 8, false, 0);
            case "vec3" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_VEC3, 16, 12, false, 0);
            case "vec4" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_VEC4, 16, 16, false, 0);
            case "int" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_INT, 4, 4, false, 0);
            case "ivec2" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_IVEC2, 8, 8, false, 0);
            case "ivec3" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_IVEC3, 16, 12, false, 0);
            case "ivec4" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_IVEC4, 16, 16, false, 0);
            case "uint" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_UINT, 4, 4, false, 0);
            case "uvec2" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_UVEC2, 8, 8, false, 0);
            case "uvec3" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_UVEC3, 16, 12, false, 0);
            case "uvec4" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_UVEC4, 16, 16, false, 0);
            case "bool" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_BOOL, 4, 4, false, 0);
            case "bvec2" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_BVEC2, 8, 8, false, 0);
            case "bvec3" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_BVEC3, 16, 12, false, 0);
            case "bvec4" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_BVEC4, 16, 16, false, 0);
            case "mat2", "mat2x2", "mat2x3", "mat2x4" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_MAT2, 16, 32, true, 2);
            case "mat3", "mat3x2", "mat3x3", "mat3x4" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_MAT3, 16, 48, true, 3);
            case "mat4", "mat4x2", "mat4x3", "mat4x4" -> new Std140TypeInfo(ShaderLayouts.ANVIL_GLSL_TYPE_MAT4, 16, 64, true, 4);
            default -> new Std140TypeInfo(0, 16, 16, false, 0);
        };
    }

    private static ArraySuffixInfo parseArraySuffixCount(String arrSuffix) {
        if (arrSuffix == null || arrSuffix.isEmpty()) {
            return new ArraySuffixInfo(false, 1);
        }
        int open = arrSuffix.indexOf('[');
        if (open < 0) {
            return new ArraySuffixInfo(false, 1);
        }
        int close = arrSuffix.indexOf(']', open + 1);
        if (close < 0) {
            return new ArraySuffixInfo(true, 1);
        }
        String inner = trimHorizontal(arrSuffix.substring(open + 1, close));
        try {
            int parsed = Integer.parseUnsignedInt(inner);
            return new ArraySuffixInfo(true, parsed == 0 ? 1 : parsed);
        } catch (NumberFormatException e) {
            return new ArraySuffixInfo(true, 1);
        }
    }

    private static StrippedLine stripCommentsAndScanDirectives(
        String rawLine,
        boolean inBlockCommentStart,
        JavaPass1State pass1OrNull
    ) {
        StringBuilder code = new StringBuilder(rawLine.length());
        StringBuilder commentChunk = pass1OrNull != null ? new StringBuilder() : null;
        boolean inBlock = inBlockCommentStart;
        int i = 0;
        int n = rawLine.length();

        while (i < n) {
            char c = rawLine.charAt(i);
            if (inBlock) {
                if (c == STAR_CH && i + 1 < n && rawLine.charAt(i + 1) == SLASH_CH) {
                    if (commentChunk != null) {
                        scanBlockCommentDirectives(commentChunk.toString(), pass1OrNull);
                        commentChunk.setLength(0);
                    }
                    inBlock = false;
                    code.append(' ');
                    i += 2;
                } else {
                    if (commentChunk != null) {
                        commentChunk.append(c);
                    }
                    i++;
                }
            } else {
                if (c == SLASH_CH && i + 1 < n && rawLine.charAt(i + 1) == SLASH_CH) {
                    break;
                }
                if (c == SLASH_CH && i + 1 < n && rawLine.charAt(i + 1) == STAR_CH) {
                    inBlock = true;
                    i += 2;
                } else {
                    code.append(c);
                    i++;
                }
            }
        }
        if (inBlock && commentChunk != null && !commentChunk.isEmpty()) {
            scanBlockCommentDirectives(commentChunk.toString(), pass1OrNull);
        }
        return new StrippedLine(code.toString(), inBlock);
    }

    private static void walkPass1(
        AnvilShaderpackSource source,
        String[] canonicalPaths,
        int fileIndex,
        int depth,
        int maxDepth,
        Deque<Integer> activeStack,
        JavaPass1State state
    ) {
        String curCanonLower = canonicalPaths[fileIndex].toLowerCase(Locale.ROOT);
        if (curCanonLower.endsWith(".gsh")) {
            state.unsupportedFeatureFlags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_GEOMETRY;
        } else if (curCanonLower.endsWith(".tcs") || curCanonLower.endsWith(".tes")) {
            state.unsupportedFeatureFlags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_TESSELLATION;
        } else if (curCanonLower.endsWith(".csh")) {
            state.unsupportedFeatureFlags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_COMPUTE;
        }

        String content = source.readFileDataString(fileIndex);
        List<String> lines = splitPhysicalLines(content);
        boolean inBlock = false;

        for (String rawLine : lines) {
            StrippedLine stripped = stripCommentsAndScanDirectives(rawLine, inBlock, state);
            inBlock = stripped.inBlockCommentAfter();
            String trimmed = trimHorizontal(stripped.code());
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.charAt(0) == '#') {
                String afterHash = trimLeadingHorizontal(trimmed.substring(1));
                if (startsWithKeyword(afterHash, "include")) {
                    String incTarget = parseIncludeTarget(afterHash.substring(7));
                    if (incTarget == null) {
                        throw new IllegalArgumentException("Malformed #include directive");
                    }
                    if (state.faultMode == ShaderLayouts.ANVIL_SHADER_FAULT_SKIP_INCLUDES) {
                        continue;
                    }
                    int targetIdx = resolveIncludeIndex(canonicalPaths[fileIndex], incTarget, canonicalPaths);
                    if (targetIdx < 0) {
                        throw new IllegalStateException("Missing #include target: " + incTarget);
                    }
                    if (activeStack.contains(targetIdx) || depth + 1 > maxDepth) {
                        throw new IllegalArgumentException("Include cycle or depth overflow on: " + incTarget);
                    }
                    state.includesResolved++;
                    activeStack.push(targetIdx);
                    walkPass1(source, canonicalPaths, targetIdx, depth + 1, maxDepth, activeStack, state);
                    activeStack.pop();
                    continue;
                }
                if (startsWithKeyword(afterHash, "version")) {
                    parseVersionDirective(afterHash.substring(7), state);
                    continue;
                }
                if (startsWithKeyword(afterHash, "extension")) {
                    parseExtensionDirective(afterHash.substring(9), state);
                    continue;
                }
                continue;
            }

            parseConstDirective(trimmed, state);
            collectUniformsAndSamplers(trimmed, state);
            collectVaryings(trimmed, state);
            scanFragOutputs(trimmed, state);
            scanUnsupportedTokens(trimmed, state);
        }
    }

    private static final Set<String> CORE_IN_450_EXTENSIONS = Set.of(
        "GL_ARB_shader_texture_lod",
        "GL_EXT_gpu_shader4",
        "GL_ARB_gpu_shader5",
        "GL_ARB_explicit_attrib_location",
        "GL_ARB_shading_language_420pack",
        "GL_ARB_uniform_buffer_object",
        "GL_ARB_draw_buffers",
        "GL_ARB_texture_rg",
        "GL_ARB_texture_float",
        "GL_ARB_framebuffer_object",
        "GL_ARB_shading_language_packing",
        "GL_ARB_arrays_of_arrays",
        "GL_ARB_derivative_control",
        "GL_ARB_shader_image_load_store",
        "GL_ARB_shader_storage_buffer_object"
    );

    private static void recordHoistedExtension(String rest, JavaPass1State state) {
        String s = trimHorizontal(rest);
        if (s.isEmpty()) {
            return;
        }
        int nameEnd = 0;
        while (nameEnd < s.length()) {
            char ch = s.charAt(nameEnd);
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch == '_') {
                nameEnd++;
            } else {
                break;
            }
        }
        String extName = s.substring(0, nameEnd);
        if (extName.isEmpty() || CORE_IN_450_EXTENSIONS.contains(extName)) {
            return;
        }
        if (state.hoistedExtensions.indexOf(extName) >= 0) {
            return;
        }
        if (state.hoistedExtensions.length() + 11 + s.length() + 1 > 2048) {
            return;
        }
        state.hoistedExtensions.append("#extension ").append(s).append('\n');
    }

    private static void parseExtensionDirective(String rest, JavaPass1State state) {
        String s = trimHorizontal(rest);
        if (s.contains("geometry_shader")) {
            state.unsupportedFeatureFlags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_GEOMETRY;
        }
        if (s.contains("tessellation_shader")) {
            state.unsupportedFeatureFlags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_TESSELLATION;
        }
        if (s.contains("compute_shader")) {
            state.unsupportedFeatureFlags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_COMPUTE;
        }
        if (s.contains("ray_tracing") || s.contains("ray_query") || s.contains("mesh_shader")) {
            state.unsupportedFeatureFlags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_EXT;
        }
        recordHoistedExtension(s, state);
    }

    private static void scanUnsupportedTokens(String trimmed, JavaPass1State state) {
        if (containsIdentifier(trimmed, "EmitVertex") || containsIdentifier(trimmed, "EndPrimitive")) {
            state.unsupportedFeatureFlags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_GEOMETRY;
        }
        if (containsIdentifier(trimmed, "gl_TessLevelOuter") || containsIdentifier(trimmed, "gl_TessLevelInner")) {
            state.unsupportedFeatureFlags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_TESSELLATION;
        }
        if (containsIdentifier(trimmed, "local_size_x")
            || containsIdentifier(trimmed, "imageStore")
            || containsIdentifier(trimmed, "imageLoad")) {
            state.unsupportedFeatureFlags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_COMPUTE;
        }
    }

    private static void walkPass2(
        AnvilShaderpackSource source,
        String[] canonicalPaths,
        int fileIndex,
        int depth,
        int maxDepth,
        Deque<Integer> activeStack,
        JavaPass2State state,
        StringBuilder out
    ) {
        String content = source.readFileDataString(fileIndex);
        List<String> lines = splitPhysicalLines(content);
        boolean inBlock = false;
        boolean lowerShadow = state.v4Mode && ((state.flags & ShaderLayouts.ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER) != 0);

        for (String rawLine : lines) {
            StrippedLine stripped = stripCommentsAndScanDirectives(rawLine, inBlock, null);
            inBlock = stripped.inBlockCommentAfter();
            String trimmed = trimHorizontal(stripped.code());

            if (!trimmed.isEmpty() && trimmed.charAt(0) == '#') {
                String afterHash = trimLeadingHorizontal(trimmed.substring(1));
                if (startsWithKeyword(afterHash, "include")) {
                    String incTarget = parseIncludeTarget(afterHash.substring(7));
                    if (state.faultMode == ShaderLayouts.ANVIL_SHADER_FAULT_SKIP_INCLUDES) {
                        continue;
                    }
                    int targetIdx = resolveIncludeIndex(canonicalPaths[fileIndex], incTarget, canonicalPaths);
                    if (targetIdx < 0 || activeStack.contains(targetIdx) || depth + 1 > maxDepth) {
                        throw new IllegalArgumentException("Include resolution mismatch in pass 2");
                    }
                    activeStack.push(targetIdx);
                    walkPass2(source, canonicalPaths, targetIdx, depth + 1, maxDepth, activeStack, state, out);
                    activeStack.pop();
                    continue;
                }
                if (startsWithKeyword(afterHash, "version") || startsWithKeyword(afterHash, "extension")) {
                    if (!state.doAdapt) {
                        out.append(rawLine).append('\n');
                    }
                    continue;
                }
                if (state.doAdapt) {
                    out.append(rewriteExpressions(trimmed, lowerShadow)).append('\n');
                } else {
                    out.append(rawLine).append('\n');
                }
                continue;
            }

            if (!state.doAdapt) {
                out.append(rawLine).append('\n');
                continue;
            }

            if (trimmed.isEmpty()) {
                continue;
            }

            if (tryRewriteUniformLine(trimmed, state, out)) {
                continue;
            }
            if (tryRewriteAttributeLine(trimmed, state, out)) {
                continue;
            }
            if (tryRewriteVaryingLine(trimmed, state, out)) {
                continue;
            }

            out.append(rewriteExpressions(trimmed, lowerShadow)).append('\n');
        }
    }

    private static int findDrawbufferLocationJava(JavaPass1State pass1, int slot) {
        int cnt = Math.min(pass1.drawbuffersCount, 8);
        for (int idx = 0; idx < cnt; idx++) {
            if (pass1.renderTargets[idx] == slot) {
                return idx;
            }
        }
        return -1;
    }

    private static void emitFragOutputsJava(
        StringBuilder out,
        JavaPass1State pass1,
        boolean pulledTerrain,
        boolean forceDefaultZero
    ) {
        int effMask = (forceDefaultZero && pass1.fragOutputsMask == 0) ? 1 : pass1.fragOutputsMask;
        if (pulledTerrain) {
            for (int k = 0; k < 8; k++) {
                if ((effMask & (1 << k)) != 0) {
                    out.append("vec4 anvil_fragData").append(k).append(" = vec4(0.0);\n");
                }
            }
            return;
        }
        int seqLoc = 0;
        for (int k = 0; k < 8; k++) {
            if ((effMask & (1 << k)) != 0) {
                if (pass1.drawbuffersCount > 0) {
                    int loc = findDrawbufferLocationJava(pass1, k);
                    if (loc >= 0) {
                        out.append("layout(location = ").append(loc).append(") out vec4 anvil_fragData").append(k).append(";\n");
                    } else {
                        out.append("vec4 anvil_fragData").append(k).append(" = vec4(0.0);\n");
                    }
                } else {
                    out.append("layout(location = ").append(seqLoc).append(") out vec4 anvil_fragData").append(k).append(";\n");
                    seqLoc++;
                }
            }
        }
    }

    private static void emitAdaptedHeaderV3(
        StringBuilder out,
        int targetVersion,
        int stageKind,
        JavaPass1State pass1
    ) {
        Map<String, UniformField> looseUniforms = pass1.looseUniforms;
        out.append("#version ").append(targetVersion).append('\n');
        if (!pass1.hoistedExtensions.isEmpty()) {
            out.append(pass1.hoistedExtensions);
        }
        out.append("struct anvil_FogParameters {\n");
        out.append("    vec4 color;\n");
        out.append("    float density;\n");
        out.append("    float start;\n");
        out.append("    float end;\n");
        out.append("    float scale;\n");
        out.append("};\n");
        out.append("const anvil_FogParameters anvil_Fog = anvil_FogParameters(vec4(0.7, 0.8, 1.0, 1.0), 0.0, 0.0, 128.0, 1.0 / 128.0);\n");
        out.append("#define gl_Fog anvil_Fog\n");
        out.append("layout(std140, binding = 0) uniform AnvilIrisBuiltins {\n");
        out.append("    mat4 anvil_ModelViewMatrix;\n");
        out.append("    mat4 anvil_ProjectionMatrix;\n");
        out.append("    mat4 anvil_ModelViewProjectionMatrix;\n");
        out.append("    mat3 anvil_NormalMatrix;\n");
        out.append("    vec4 anvil_ChunkOffset;\n");
        out.append("    vec3 anvil_CameraPosition;\n");
        out.append("    float anvil_FrameTimeCounter;\n");
        out.append("};\n");
        out.append("const mat4 anvil_TextureMatrix[8] = mat4[8](mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0));\n");
        out.append("#define gl_ModelViewMatrix anvil_ModelViewMatrix\n");
        out.append("#define gl_ProjectionMatrix anvil_ProjectionMatrix\n");
        out.append("#define gl_ModelViewProjectionMatrix anvil_ModelViewProjectionMatrix\n");
        out.append("#define gl_ModelViewMatrixInverse inverse(anvil_ModelViewMatrix)\n");
        out.append("#define gl_ProjectionMatrixInverse inverse(anvil_ProjectionMatrix)\n");
        out.append("#define gl_ModelViewProjectionMatrixInverse inverse(anvil_ProjectionMatrix * anvil_ModelViewMatrix)\n");
        out.append("#define gl_NormalMatrix anvil_NormalMatrix\n");
        out.append("#define gl_TextureMatrix anvil_TextureMatrix\n");
        out.append("vec4 anvil_shadow2D(sampler2DShadow s, vec3 c) { return vec4(texture(s, c)); }\n");
        out.append("vec4 anvil_shadow2DLod(sampler2DShadow s, vec3 c, float l) { return vec4(textureLod(s, c, l)); }\n");
        out.append("vec4 anvil_shadow2DGrad(sampler2DShadow s, vec3 c, vec2 dx, vec2 dy) { return vec4(textureGrad(s, c, dx, dy)); }\n");
        out.append("vec4 anvil_shadow2DProj(sampler2DShadow s, vec4 c) { return vec4(textureProj(s, c)); }\n");
        out.append("vec4 anvil_shadow2DProjLod(sampler2DShadow s, vec4 c, float l) { return vec4(textureProjLod(s, c, l)); }\n");

        if (stageKind == ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX) {
            out.append("layout(location = 0) in vec4 anvil_in_Position;\n");
            out.append("layout(location = 1) in vec4 anvil_in_Color;\n");
            out.append("layout(location = 2) in vec3 anvil_in_Normal;\n");
            out.append("layout(location = 3) in vec4 anvil_in_TexCoord0;\n");
            out.append("layout(location = 4) in vec4 anvil_in_TexCoord1;\n");
            out.append("#define gl_Vertex anvil_in_Position\n");
            out.append("#define gl_Color anvil_in_Color\n");
            out.append("#define gl_Normal anvil_in_Normal\n");
            out.append("#define gl_MultiTexCoord0 anvil_in_TexCoord0\n");
            out.append("#define gl_MultiTexCoord1 anvil_in_TexCoord1\n");
            out.append("#define gl_MultiTexCoord2 vec4(0.0, 0.0, 0.0, 1.0)\n");
            out.append("#define gl_MultiTexCoord3 vec4(0.0, 0.0, 0.0, 1.0)\n");
            out.append("#define gl_SecondaryColor vec4(0.0, 0.0, 0.0, 1.0)\n");
            out.append("#define gl_FogCoord 0.0\n");
            out.append("#define ftransform() (anvil_ModelViewProjectionMatrix * anvil_in_Position)\n");
        } else {
            out.append("#define gl_Color vec4(1.0, 1.0, 1.0, 1.0)\n");
            emitFragOutputsJava(out, pass1, false, false);
        }

        if (!looseUniforms.isEmpty()) {
            out.append("layout(std140, binding = 1) uniform AnvilPackUniforms {\n");
            for (UniformField uf : looseUniforms.values()) {
                out.append("    ").append(uf.type()).append(' ').append(uf.name()).append(uf.arraySuffix()).append(";\n");
            }
            out.append("};\n");
        }
    }

    private static void emitAdaptedHeaderV4(
        StringBuilder out,
        int targetVersion,
        int stageKind,
        int flags,
        JavaPass1State pass1
    ) {
        Map<String, UniformField> looseUniforms = pass1.looseUniforms;
        out.append("#version ").append(targetVersion).append('\n');
        if (!pass1.hoistedExtensions.isEmpty()) {
            out.append(pass1.hoistedExtensions);
        }
        out.append("struct anvil_FogParameters {\n");
        out.append("    vec4 color;\n");
        out.append("    float density;\n");
        out.append("    float start;\n");
        out.append("    float end;\n");
        out.append("    float scale;\n");
        out.append("};\n");
        out.append("const anvil_FogParameters anvil_Fog = anvil_FogParameters(vec4(0.7, 0.8, 1.0, 1.0), 0.0, 0.0, 128.0, 1.0 / 128.0);\n");
        out.append("#define gl_Fog anvil_Fog\n");
        out.append("layout(std140, binding = 0) uniform AnvilIrisBuiltins {\n");
        out.append("    mat4 anvil_ModelViewMatrix;\n");
        out.append("    mat4 anvil_ProjectionMatrix;\n");
        out.append("    mat4 anvil_ModelViewProjectionMatrix;\n");
        out.append("    mat3 anvil_NormalMatrix;\n");
        out.append("    vec4 anvil_ChunkOffset;\n");
        out.append("    vec3 anvil_CameraPosition;\n");
        out.append("    float anvil_FrameTimeCounter;\n");
        out.append("    mat4 anvil_GbufferProjectionInverse;\n");
        out.append("    mat4 anvil_GbufferModelViewInverse;\n");
        out.append("    mat4 anvil_ShadowModelViewProjection;\n");
        out.append("    vec3 anvil_SunPosition;\n");
        out.append("    float anvil_ShadowBias;\n");
        out.append("};\n");
        out.append("const mat4 anvil_TextureMatrix[8] = mat4[8](mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0));\n");
        out.append("#define gl_ModelViewMatrix anvil_ModelViewMatrix\n");
        out.append("#define gl_ProjectionMatrix anvil_ProjectionMatrix\n");
        out.append("#define gl_ModelViewProjectionMatrix anvil_ModelViewProjectionMatrix\n");
        out.append("#define gl_ModelViewMatrixInverse anvil_GbufferModelViewInverse\n");
        out.append("#define gl_ProjectionMatrixInverse anvil_GbufferProjectionInverse\n");
        out.append("#define gl_ModelViewProjectionMatrixInverse inverse(anvil_ProjectionMatrix * anvil_ModelViewMatrix)\n");
        out.append("#define gl_NormalMatrix anvil_NormalMatrix\n");
        out.append("#define gl_TextureMatrix anvil_TextureMatrix\n");

        if ((flags & ShaderLayouts.ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER) != 0) {
            out.append("vec4 anvil_shadow2D(sampler2D s, vec3 c) { return vec4(c.z >= texture(s, c.xy).r - anvil_ShadowBias ? 1.0 : 0.0); }\n");
            out.append("vec4 anvil_shadow2DLod(sampler2D s, vec3 c, float l) { return vec4(c.z >= textureLod(s, c.xy, l).r - anvil_ShadowBias ? 1.0 : 0.0); }\n");
            out.append("vec4 anvil_shadow2DGrad(sampler2D s, vec3 c, vec2 dx, vec2 dy) { return vec4(c.z >= textureGrad(s, c.xy, dx, dy).r - anvil_ShadowBias ? 1.0 : 0.0); }\n");
            out.append("vec4 anvil_shadow2DProj(sampler2D s, vec4 c) { vec3 p = c.xyz / max(c.w, 1e-6); return anvil_shadow2D(s, p); }\n");
            out.append("vec4 anvil_shadow2DProjLod(sampler2D s, vec4 c, float l) { vec3 p = c.xyz / max(c.w, 1e-6); return anvil_shadow2DLod(s, p, l); }\n");
        } else {
            out.append("vec4 anvil_shadow2D(sampler2DShadow s, vec3 c) { return vec4(texture(s, c)); }\n");
            out.append("vec4 anvil_shadow2DLod(sampler2DShadow s, vec3 c, float l) { return vec4(textureLod(s, c, l)); }\n");
            out.append("vec4 anvil_shadow2DGrad(sampler2DShadow s, vec3 c, vec2 dx, vec2 dy) { return vec4(textureGrad(s, c, dx, dy)); }\n");
            out.append("vec4 anvil_shadow2DProj(sampler2DShadow s, vec4 c) { return vec4(textureProj(s, c)); }\n");
            out.append("vec4 anvil_shadow2DProjLod(sampler2DShadow s, vec4 c, float l) { return vec4(textureProjLod(s, c, l)); }\n");
        }

        if (stageKind == ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX) {
            if ((flags & ShaderLayouts.ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS) != 0) {
                out.append("#define anvil_fullscreen_uv vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2)\n");
                out.append("#define gl_Vertex vec4(anvil_fullscreen_uv, 0.0, 1.0)\n");
                out.append("#define gl_Color vec4(1.0, 1.0, 1.0, 1.0)\n");
                out.append("#define gl_Normal vec3(0.0, 0.0, 1.0)\n");
                out.append("#define gl_MultiTexCoord0 vec4(anvil_fullscreen_uv, 0.0, 1.0)\n");
                out.append("#define gl_MultiTexCoord1 vec4(0.0, 0.0, 0.0, 1.0)\n");
                out.append("#define ftransform() (anvil_ModelViewProjectionMatrix * gl_Vertex)\n");
            } else if ((flags & ShaderLayouts.ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS) != 0) {
                out.append("layout(std140, binding = 2) uniform ChunkSection {\n");
                out.append("    ivec3 anvil_ChunkPosition;\n");
                out.append("    float anvil_ChunkVisibility;\n");
                out.append("    ivec2 anvil_BufferStartOffsets;\n");
                out.append("};\n");
                out.append("uniform usamplerBuffer TerrainVertexBuffer;\n");
                out.append("vec4 anvil_unpackUnorm4x8(uint p) {\n");
                out.append("    return vec4(float(p & 0xFFu), float((p >> 8u) & 0xFFu), float((p >> 16u) & 0xFFu), float((p >> 24u) & 0xFFu)) / 255.0;\n");
                out.append("}\n");
                out.append("vec4 anvil_pullPosition() {\n");
                out.append("    int faceId = gl_VertexIndex >> 2;\n");
                out.append("    int cornerId = gl_VertexIndex & 3;\n");
                out.append("    int startOff = anvil_BufferStartOffsets.x + faceId * 2;\n");
                out.append("    uvec4 pd1 = texelFetch(TerrainVertexBuffer, startOff);\n");
                out.append("    uvec4 pd2 = texelFetch(TerrainVertexBuffer, startOff + 1);\n");
                out.append("    int posPacked = int(pd1.x);\n");
                out.append("    int bakedOff = anvil_BufferStartOffsets.y + int(pd2.y) * 8 + cornerId * 2;\n");
                out.append("    vec4 b1 = uintBitsToFloat(texelFetch(TerrainVertexBuffer, bakedOff));\n");
                out.append("    vec3 localPos = vec3(float((posPacked & 0xFF) - 7), float(((posPacked >> 8) & 0xFF) - 7), float(((posPacked >> 16) & 0xFF) - 7)) / 15.0 + b1.xyz;\n");
                out.append("    vec3 relPos = localPos + (vec3(anvil_ChunkPosition) - anvil_CameraPosition) + anvil_ChunkOffset.xyz;\n");
                out.append("    return vec4(relPos, 1.0);\n");
                out.append("}\n");
                out.append("vec4 anvil_pullColor() {\n");
                out.append("    int faceId = gl_VertexIndex >> 2;\n");
                out.append("    int cornerId = gl_VertexIndex & 3;\n");
                out.append("    int startOff = anvil_BufferStartOffsets.x + faceId * 2;\n");
                out.append("    uvec4 pd1 = texelFetch(TerrainVertexBuffer, startOff);\n");
                out.append("    uint br = (pd1.z >> (8u * uint(cornerId))) & 0xFFu;\n");
                out.append("    return vec4(anvil_unpackUnorm4x8(pd1.y).yzw * (float(br) / 255.0), 1.0);\n");
                out.append("}\n");
                out.append("vec4 anvil_pullTexCoord0() {\n");
                out.append("    int faceId = gl_VertexIndex >> 2;\n");
                out.append("    int cornerId = gl_VertexIndex & 3;\n");
                out.append("    int startOff = anvil_BufferStartOffsets.x + faceId * 2;\n");
                out.append("    uvec4 pd2 = texelFetch(TerrainVertexBuffer, startOff + 1);\n");
                out.append("    int bakedOff = anvil_BufferStartOffsets.y + int(pd2.y) * 8 + cornerId * 2;\n");
                out.append("    vec4 b1 = uintBitsToFloat(texelFetch(TerrainVertexBuffer, bakedOff));\n");
                out.append("    float v = uintBitsToFloat(texelFetch(TerrainVertexBuffer, bakedOff + 1).r);\n");
                out.append("    return vec4(b1.w, v, 0.0, 1.0);\n");
                out.append("}\n");
                out.append("#define gl_Vertex anvil_pullPosition()\n");
                out.append("#define gl_Color anvil_pullColor()\n");
                out.append("#define gl_Normal vec3(0.0, 1.0, 0.0)\n");
                out.append("#define gl_MultiTexCoord0 anvil_pullTexCoord0()\n");
                out.append("#define gl_MultiTexCoord1 vec4(0.0, 0.0, 0.0, 1.0)\n");
                out.append("#define ftransform() (anvil_ModelViewProjectionMatrix * anvil_pullPosition())\n");
            } else {
                out.append("layout(location = 0) in vec4 anvil_in_Position;\n");
                out.append("layout(location = 1) in vec4 anvil_in_Color;\n");
                out.append("layout(location = 2) in vec3 anvil_in_Normal;\n");
                out.append("layout(location = 3) in vec4 anvil_in_TexCoord0;\n");
                out.append("layout(location = 4) in vec4 anvil_in_TexCoord1;\n");
                out.append("#define gl_Vertex anvil_in_Position\n");
                out.append("#define gl_Color anvil_in_Color\n");
                out.append("#define gl_Normal anvil_in_Normal\n");
                out.append("#define gl_MultiTexCoord0 anvil_in_TexCoord0\n");
                out.append("#define gl_MultiTexCoord1 anvil_in_TexCoord1\n");
                out.append("#define ftransform() (anvil_ModelViewProjectionMatrix * anvil_in_Position)\n");
            }
        } else {
            out.append("#define gl_Color vec4(1.0, 1.0, 1.0, 1.0)\n");
            emitFragOutputsJava(
                out,
                pass1,
                (flags & ShaderLayouts.ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS) != 0,
                true
            );
        }

        if (stageKind == ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX) {
            out.append("#define gl_MultiTexCoord2 vec4(0.0, 0.0, 0.0, 1.0)\n");
            out.append("#define gl_MultiTexCoord3 vec4(0.0, 0.0, 0.0, 1.0)\n");
            out.append("#define gl_SecondaryColor vec4(0.0, 0.0, 0.0, 1.0)\n");
            out.append("#define gl_FogCoord 0.0\n");
        }

        if (!looseUniforms.isEmpty()) {
            out.append("layout(std140, binding = 1) uniform AnvilPackUniforms {\n");
            for (UniformField uf : looseUniforms.values()) {
                out.append("    ").append(uf.type()).append(' ').append(uf.name()).append(uf.arraySuffix()).append(";\n");
            }
            out.append("};\n");
        }
    }

    private static void scanBlockCommentDirectives(String commentText, JavaPass1State state) {
        int rtIdx = commentText.indexOf("RENDERTARGETS:");
        if (rtIdx >= 0 && state.faultMode != ShaderLayouts.ANVIL_SHADER_FAULT_DROP_RENDERTARGETS) {
            int pos = rtIdx + "RENDERTARGETS:".length();
            int count = 0;
            int[] parsed = new int[8];
            int n = commentText.length();
            while (pos < n && count < 8) {
                while (pos < n && (commentText.charAt(pos) == ' ' || commentText.charAt(pos) == '\t' || commentText.charAt(pos) == ',')) {
                    pos++;
                }
                if (pos >= n || !isDigit(commentText.charAt(pos))) {
                    break;
                }
                int val = 0;
                while (pos < n && isDigit(commentText.charAt(pos))) {
                    val = val * 10 + (commentText.charAt(pos) - '0');
                    pos++;
                }
                parsed[count++] = val;
            }
            if (count > 0) {
                state.drawbuffersCount = count;
                state.rendertargetsMask = 0;
                for (int k = 0; k < 8; k++) {
                    state.renderTargets[k] = k < count ? parsed[k] : 0;
                    if (k < count && parsed[k] < 32) {
                        state.rendertargetsMask |= (1 << parsed[k]);
                    }
                }
                state.directiveFlags |= ShaderLayouts.ANVIL_SHADER_FLAG_DIRECTIVE_RENDERTARGETS;
            }
        }

        int dbIdx = commentText.indexOf("DRAWBUFFERS:");
        if (dbIdx >= 0) {
            int pos = dbIdx + "DRAWBUFFERS:".length();
            int n = commentText.length();
            while (pos < n && (commentText.charAt(pos) == ' ' || commentText.charAt(pos) == '\t')) {
                pos++;
            }
            int count = 0;
            int[] parsed = new int[8];
            while (pos < n && count < 8 && isDigit(commentText.charAt(pos))) {
                parsed[count++] = commentText.charAt(pos) - '0';
                pos++;
            }
            if (count > 0) {
                state.directiveFlags |= ShaderLayouts.ANVIL_SHADER_FLAG_DIRECTIVE_DRAWBUFFERS;
                if ((state.directiveFlags & ShaderLayouts.ANVIL_SHADER_FLAG_DIRECTIVE_RENDERTARGETS) == 0) {
                    state.drawbuffersCount = count;
                    state.rendertargetsMask = 0;
                    for (int k = 0; k < 8; k++) {
                        state.renderTargets[k] = k < count ? parsed[k] : 0;
                        if (k < count) {
                            state.rendertargetsMask |= (1 << parsed[k]);
                        }
                    }
                }
            }
        }
    }

    private static void parseVersionDirective(String rest, JavaPass1State state) {
        String s = trimLeadingHorizontal(rest);
        int i = 0;
        int val = 0;
        while (i < s.length() && isDigit(s.charAt(i))) {
            val = val * 10 + (s.charAt(i) - '0');
            i++;
        }
        if (val > 0 && state.detectedSourceVersion == 0) {
            state.detectedSourceVersion = val;
        }
        String tail = trimHorizontal(s.substring(i));
        if (containsIdentifier(tail, "compatibility")) {
            state.sawCompatibility = true;
        }
    }

    private static void parseConstDirective(String trimmed, JavaPass1State state) {
        if (!startsWithKeyword(trimmed, "const") || !trimmed.endsWith(";")) {
            return;
        }
        String body = trimHorizontal(trimmed.substring(5, trimmed.length() - 1));
        int eqIdx = body.indexOf('=');
        if (eqIdx < 0) {
            return;
        }
        String lhs = trimHorizontal(body.substring(0, eqIdx));
        String rhs = trimHorizontal(body.substring(eqIdx + 1));
        int sp = findFirstWhitespace(lhs);
        if (sp < 0) {
            return;
        }
        String type = trimHorizontal(lhs.substring(0, sp));
        String name = trimHorizontal(lhs.substring(sp + 1));

        if ("int".equals(type) && "shadowMapResolution".equals(name)) {
            try {
                state.shadowMapResolution = Integer.parseUnsignedInt(rhs);
            } catch (NumberFormatException ignored) {
            }
        } else if ("float".equals(type)) {
            String num = (rhs.endsWith("f") || rhs.endsWith("F")) ? rhs.substring(0, rhs.length() - 1) : rhs;
            try {
                int bits = Float.floatToRawIntBits(Float.parseFloat(num));
                if ("shadowDistance".equals(name)) {
                    state.shadowDistanceBits = bits;
                } else if ("sunPathRotation".equals(name)) {
                    state.sunPathRotationBits = bits;
                } else if ("ambientOcclusionLevel".equals(name)) {
                    state.ambientOcclusionLevelBits = bits;
                }
            } catch (NumberFormatException ignored) {
            }
        } else if ("bool".equals(type) && "shadowHardwareFiltering".equals(name)) {
            if ("true".equals(rhs)) {
                state.directiveFlags |= ShaderLayouts.ANVIL_SHADER_FLAG_SHADOW_HW_FILTERING;
            } else if ("false".equals(rhs)) {
                state.directiveFlags &= ~ShaderLayouts.ANVIL_SHADER_FLAG_SHADOW_HW_FILTERING;
            }
        }
    }

    private static void recordSamplerName(String name, JavaPass1State state) {
        if (name.startsWith("colortex")) {
            try {
                int idx = Integer.parseUnsignedInt(name.substring("colortex".length()));
                if (idx < 32) {
                    state.sampledColortexMask |= (1 << idx);
                }
            } catch (NumberFormatException ignored) {
            }
        } else if ("gcolor".equals(name)) {
            state.sampledColortexMask |= 1;
        } else if ("gdepth".equals(name)) {
            state.sampledColortexMask |= 2;
        } else if ("gnormal".equals(name)) {
            state.sampledColortexMask |= 4;
        } else if ("composite".equals(name)) {
            state.sampledColortexMask |= 8;
        } else if ("gaux1".equals(name)) {
            state.sampledColortexMask |= 16;
        } else if ("gaux2".equals(name)) {
            state.sampledColortexMask |= 32;
        } else if ("gaux3".equals(name)) {
            state.sampledColortexMask |= 64;
        } else if ("gaux4".equals(name)) {
            state.sampledColortexMask |= 128;
        } else if (name.startsWith("depthtex")) {
            try {
                int idx = Integer.parseUnsignedInt(name.substring("depthtex".length()));
                if (idx < 32) {
                    state.sampledDepthtexMask |= (1 << idx);
                }
            } catch (NumberFormatException ignored) {
            }
        } else if ("gdepthtex".equals(name)) {
            state.sampledDepthtexMask |= 1;
        } else if (name.startsWith("shadowtex")) {
            try {
                int idx = Integer.parseUnsignedInt(name.substring("shadowtex".length()));
                if (idx < 32) {
                    state.sampledShadowtexMask |= (1 << idx);
                }
            } catch (NumberFormatException ignored) {
            }
        } else if ("shadow".equals(name) || "watershadow".equals(name)) {
            state.sampledShadowtexMask |= 1;
        }
    }

    private static void collectUniformsAndSamplers(String trimmed, JavaPass1State state) {
        if (!startsWithKeyword(trimmed, "uniform") || !trimmed.endsWith(";") || trimmed.indexOf('{') >= 0) {
            return;
        }
        String rest = trimHorizontal(trimmed.substring(7, trimmed.length() - 1));
        rest = stripPrecisionQualifier(rest);
        int sp = findFirstWhitespace(rest);
        if (sp < 0) {
            return;
        }
        String type = rest.substring(0, sp);
        boolean opaqueType = isOpaqueGlslType(type);
        if (opaqueType) {
            if (type.startsWith("image")
                || type.startsWith("iimage")
                || type.startsWith("uimage")
                || "atomic_uint".equals(type)) {
                state.unsupportedFeatureFlags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_COMPUTE;
            }
        }
        String decls = rest.substring(sp + 1);
        int start = 0;
        int bracketDepth = 0;
        int parenDepth = 0;
        for (int i = 0; i <= decls.length(); i++) {
            char ch = i < decls.length() ? decls.charAt(i) : ',';
            if (ch == '[') {
                bracketDepth++;
            } else if (ch == ']') {
                bracketDepth--;
            } else if (ch == '(') {
                parenDepth++;
            } else if (ch == ')') {
                parenDepth--;
            } else if (ch == ',' && bracketDepth == 0 && parenDepth == 0) {
                String item = trimHorizontal(decls.substring(start, i));
                int eq = item.indexOf('=');
                if (eq >= 0) {
                    item = trimHorizontal(item.substring(0, eq));
                }
                if (!item.isEmpty()) {
                    int br = item.indexOf('[');
                    String name = br >= 0 ? trimHorizontal(item.substring(0, br)) : item;
                    String arr = br >= 0 ? trimHorizontal(item.substring(br)) : "";
                    if (opaqueType) {
                        recordSamplerName(name, state);
                    } else {
                        if ("texture".equals(name)) {
                            name = "anvil_sampler_texture";
                        }
                        state.looseUniforms.putIfAbsent(name, new UniformField(type, name, arr));
                    }
                }
                start = i + 1;
            }
        }
    }

    private static void scanFragOutputs(String trimmed, JavaPass1State state) {
        int n = trimmed.length();
        int i = 0;
        while (i < n) {
            if (isIdentStart(trimmed.charAt(i))) {
                int start = i;
                i++;
                while (i < n && isIdentPart(trimmed.charAt(i))) {
                    i++;
                }
                String ident = trimmed.substring(start, i);
                if ("gl_FragColor".equals(ident)) {
                    state.fragOutputsMask |= 1;
                } else if ("gl_FragData".equals(ident)) {
                    int j = skipHorizontal(trimmed, i);
                    if (j < n && trimmed.charAt(j) == '[') {
                        j = skipHorizontal(trimmed, j + 1);
                        if (j < n && trimmed.charAt(j) >= '0' && trimmed.charAt(j) <= '7') {
                            int slot = trimmed.charAt(j) - '0';
                            int k = skipHorizontal(trimmed, j + 1);
                            if (k < n && trimmed.charAt(k) == ']') {
                                state.fragOutputsMask |= (1 << slot);
                                i = k + 1;
                            }
                        }
                    }
                }
            } else {
                i++;
            }
        }
    }

    private static boolean tryRewriteUniformLine(String trimmed, JavaPass2State state, StringBuilder out) {
        if (!startsWithKeyword(trimmed, "uniform") || !trimmed.endsWith(";") || trimmed.indexOf('{') >= 0) {
            return false;
        }
        String rest = trimHorizontal(trimmed.substring(7, trimmed.length() - 1));
        rest = stripPrecisionQualifier(rest);
        int sp = findFirstWhitespace(rest);
        if (sp < 0) {
            return false;
        }
        String type = rest.substring(0, sp);
        if (!isOpaqueGlslType(type)) {
            return true;
        }
        boolean lowerShadow = state.v4Mode && ((state.flags & ShaderLayouts.ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER) != 0);
        String emittedType = (lowerShadow && "sampler2DShadow".equals(type)) ? "sampler2D" : type;
        String decls = trimHorizontal(rest.substring(sp + 1));
        out.append("uniform ").append(emittedType).append(' ').append(rewriteExpressions(decls, lowerShadow)).append(";\n");
        return true;
    }

    private static boolean tryRewriteAttributeLine(String trimmed, JavaPass2State state, StringBuilder out) {
        if (!startsWithKeyword(trimmed, "attribute") || !trimmed.endsWith(";")) {
            return false;
        }
        String rest = trimHorizontal(trimmed.substring(9, trimmed.length() - 1));
        rest = stripPrecisionQualifier(rest);
        int sp = findFirstWhitespace(rest);
        if (sp < 0) {
            return false;
        }
        String type = rest.substring(0, sp);
        String decl = trimHorizontal(rest.substring(sp + 1));
        int eq = decl.indexOf('=');
        if (eq >= 0) {
            decl = trimHorizontal(decl.substring(0, eq));
        }
        boolean lowerShadow = state.v4Mode && ((state.flags & ShaderLayouts.ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER) != 0);
        boolean vboFree = state.v4Mode && ((state.flags & (
            ShaderLayouts.ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS | ShaderLayouts.ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS
        )) != 0);
        if (vboFree) {
            out.append(type).append(' ').append(rewriteExpressions(decl, lowerShadow))
                .append(" = ").append(type).append("(0.0);\n");
            return true;
        }
        int loc = state.nextAttrLocation;
        state.nextAttrLocation += locationSlotsForType(type);
        out.append("layout(location = ").append(loc).append(") in ").append(type).append(' ')
            .append(rewriteExpressions(decl, lowerShadow)).append(";\n");
        return true;
    }

    private static boolean tryRewriteVaryingLine(String trimmed, JavaPass2State state, StringBuilder out) {
        if (!trimmed.endsWith(";")) {
            return false;
        }
        String body = trimHorizontal(trimmed.substring(0, trimmed.length() - 1));
        StringBuilder quals = new StringBuilder();
        String cursor = body;
        String expectedDir = state.stageKind == ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX ? "out" : "in";
        while (true) {
            int sp = findFirstWhitespace(cursor);
            if (sp < 0) {
                return false;
            }
            String word = cursor.substring(0, sp);
            if ("varying".equals(word) || (state.v4Mode && expectedDir.equals(word))) {
                cursor = trimHorizontal(cursor.substring(sp + 1));
                break;
            }
            if ("flat".equals(word) || "noperspective".equals(word) || "smooth".equals(word) || "centroid".equals(word)) {
                if (!quals.isEmpty()) {
                    quals.append(' ');
                }
                quals.append(word);
                cursor = trimHorizontal(cursor.substring(sp + 1));
            } else {
                return false;
            }
        }
        cursor = stripPrecisionQualifier(cursor);
        int sp = findFirstWhitespace(cursor);
        if (sp < 0) {
            return false;
        }
        String type = cursor.substring(0, sp);
        String decls = trimHorizontal(cursor.substring(sp + 1));
        int slots = locationSlotsForType(type);
        String dir = state.stageKind == ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX ? "out" : "in";
        boolean lowerShadow = state.v4Mode && ((state.flags & ShaderLayouts.ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER) != 0);

        int start = 0;
        int bracketDepth = 0;
        int parenDepth = 0;
        for (int i = 0; i <= decls.length(); i++) {
            char ch = i < decls.length() ? decls.charAt(i) : ',';
            if (ch == '[') {
                bracketDepth++;
            } else if (ch == ']') {
                bracketDepth--;
            } else if (ch == '(') {
                parenDepth++;
            } else if (ch == ')') {
                parenDepth--;
            } else if (ch == ',' && bracketDepth == 0 && parenDepth == 0) {
                String decl = trimHorizontal(decls.substring(start, i));
                int eq = decl.indexOf('=');
                if (eq >= 0) {
                    decl = trimHorizontal(decl.substring(0, eq));
                }
                if (!decl.isEmpty()) {
                    int br = decl.indexOf('[');
                    String varName = br >= 0 ? trimHorizontal(decl.substring(0, br)) : decl;
                    int loc = assignVaryingLocation(varName, slots, state);
                    out.append("layout(location = ").append(loc).append(") ");
                    if (!quals.isEmpty()) {
                        out.append(quals).append(' ');
                    }
                    out.append(dir).append(' ').append(type).append(' ').append(rewriteExpressions(decl, lowerShadow)).append(";\n");
                }
                start = i + 1;
            }
        }
        return true;
    }

    private static int fixedVaryingLocation(String name) {
        return switch (name) {
            case "texcoord", "vTexCoord" -> 0;
            case "lmcoord", "vLmCoord" -> 1;
            case "color", "glcolor", "vColor" -> 2;
            case "normal", "vNormal" -> 3;
            case "tangent", "vTangent" -> 4;
            case "binormal" -> 5;
            case "viewVector" -> 6;
            case "worldPos" -> 7;
            default -> -1;
        };
    }

    private static void collectVaryings(String trimmed, JavaPass1State state) {
        if (trimmed.isEmpty() || !trimmed.endsWith(";")) {
            return;
        }
        String body = trimHorizontal(trimmed.substring(0, trimmed.length() - 1));
        String cursor = body;
        while (true) {
            int sp = findFirstWhitespace(cursor);
            if (sp < 0) {
                return;
            }
            String word = cursor.substring(0, sp);
            if ("varying".equals(word) || "in".equals(word) || "out".equals(word)) {
                cursor = trimHorizontal(cursor.substring(sp + 1));
                break;
            }
            if ("flat".equals(word) || "noperspective".equals(word) || "smooth".equals(word) || "centroid".equals(word)) {
                cursor = trimHorizontal(cursor.substring(sp + 1));
            } else {
                return;
            }
        }
        cursor = stripPrecisionQualifier(cursor);
        int sp = findFirstWhitespace(cursor);
        if (sp < 0) {
            return;
        }
        String type = cursor.substring(0, sp);
        String decls = trimHorizontal(cursor.substring(sp + 1));
        int slots = locationSlotsForType(type);
        int start = 0;
        int bracketDepth = 0;
        int parenDepth = 0;
        for (int i = 0; i <= decls.length(); i++) {
            char ch = i < decls.length() ? decls.charAt(i) : ',';
            if (ch == '[') {
                bracketDepth++;
            } else if (ch == ']') {
                bracketDepth--;
            } else if (ch == '(') {
                parenDepth++;
            } else if (ch == ')') {
                parenDepth--;
            } else if (ch == ',' && bracketDepth == 0 && parenDepth == 0) {
                String decl = trimHorizontal(decls.substring(start, i));
                int eq = decl.indexOf('=');
                if (eq >= 0) {
                    decl = trimHorizontal(decl.substring(0, eq));
                }
                if (!decl.isEmpty()) {
                    int br = decl.indexOf('[');
                    String varName = br >= 0 ? trimHorizontal(decl.substring(0, br)) : decl;
                    if (!varName.isEmpty()) {
                        state.varyings.merge(varName, slots, Math::max);
                    }
                }
                start = i + 1;
            }
        }
    }

    private static int allocateCustomVaryingLocation(String name, int slots, JavaPass2State state) {
        int clampedSlots = Math.max(1, Math.min(8, slots));
        int slotMaskBase = (1 << clampedSlots) - 1;
        int preferred = 8 + Integer.remainderUnsigned(fnv1a32(name), 16);
        for (int probe = 0; probe < 16; probe++) {
            int cand = 8 + ((preferred - 8 + probe) & 15);
            if (cand + clampedSlots > 24) {
                continue;
            }
            int needed = slotMaskBase << cand;
            if ((state.usedVaryingMask & needed) == 0) {
                state.usedVaryingMask |= needed;
                return cand;
            }
        }
        for (int hi = 24; hi + clampedSlots <= 32; hi++) {
            int needed = slotMaskBase << hi;
            if ((state.usedVaryingMask & needed) == 0) {
                state.usedVaryingMask |= needed;
                return hi;
            }
        }
        return preferred;
    }

    private static void finalizeVaryingLocations(JavaPass1State pass1, JavaPass2State pass2) {
        pass2.usedVaryingMask |= 0xFF;
        List<String> customNames = new ArrayList<>();
        for (String name : pass1.varyings.keySet()) {
            int fixed = fixedVaryingLocation(name);
            if (fixed >= 0) {
                pass2.assignedVaryings.put(name, fixed);
            } else {
                customNames.add(name);
            }
        }
        Collections.sort(customNames);
        for (String name : customNames) {
            int slots = pass1.varyings.get(name);
            pass2.assignedVaryings.put(name, allocateCustomVaryingLocation(name, slots, pass2));
        }
    }

    private static int assignVaryingLocation(String name, int slots, JavaPass2State state) {
        int fixed = fixedVaryingLocation(name);
        if (fixed >= 0) {
            return fixed;
        }
        Integer assigned = state.assignedVaryings.get(name);
        if (assigned != null) {
            return assigned;
        }
        return allocateCustomVaryingLocation(name, slots, state);
    }

    record LinkedStageGlsl(String vertexGlsl, String fragmentGlsl) {}

    private record ParsedStageVarying(
        int location,
        String qualifiers,
        String type,
        String name,
        String arraySuffix,
        int arrayCount,
        int slots,
        int lineIndex
    ) {
        int totalSlots() {
            return slots * Math.max(1, arrayCount);
        }
    }

    private static ParsedStageVarying parseStageVaryingLine(String line, String expectedDir, int lineIndex) {
        String trimmed = trimHorizontal(line);
        if (!trimmed.startsWith("layout(") || !trimmed.endsWith(";")) {
            return null;
        }
        int closeParen = trimmed.indexOf(')');
        if (closeParen < 0) {
            return null;
        }
        String layoutBody = trimmed.substring(7, closeParen).replaceAll("\s+", "");
        if (!layoutBody.startsWith("location=")) {
            return null;
        }
        int loc;
        try {
            loc = Integer.parseInt(layoutBody.substring("location=".length()));
        } catch (NumberFormatException e) {
            return null;
        }
        String cursor = trimHorizontal(trimmed.substring(closeParen + 1, trimmed.length() - 1));
        StringBuilder quals = new StringBuilder();
        while (true) {
            int sp = findFirstWhitespace(cursor);
            if (sp < 0) {
                return null;
            }
            String word = cursor.substring(0, sp);
            if (expectedDir.equals(word)) {
                cursor = trimHorizontal(cursor.substring(sp + 1));
                break;
            }
            if ("flat".equals(word) || "noperspective".equals(word) || "smooth".equals(word) || "centroid".equals(word)) {
                if (!quals.isEmpty()) {
                    quals.append(' ');
                }
                quals.append(word);
                cursor = trimHorizontal(cursor.substring(sp + 1));
            } else {
                return null;
            }
        }
        int sp = findFirstWhitespace(cursor);
        if (sp < 0) {
            return null;
        }
        String type = cursor.substring(0, sp);
        String decl = trimHorizontal(cursor.substring(sp + 1));
        if (decl.contains(",") || decl.contains("=")) {
            return null;
        }
        int br = decl.indexOf('[');
        String name = br >= 0 ? trimHorizontal(decl.substring(0, br)) : decl;
        String arraySuffix = br >= 0 ? trimHorizontal(decl.substring(br)) : "";
        int arrayCount = 1;
        if (br >= 0) {
            int endBr = arraySuffix.indexOf(']');
            if (endBr > 1) {
                try {
                    arrayCount = Math.max(1, Integer.parseInt(trimHorizontal(arraySuffix.substring(1, endBr))));
                } catch (NumberFormatException e) {
                    arrayCount = 1;
                }
            }
        }
        if (name.isEmpty()) {
            return null;
        }
        return new ParsedStageVarying(loc, quals.toString(), type, name, arraySuffix, arrayCount, locationSlotsForType(type), lineIndex);
    }

    private static long slotMaskFor(int location, int totalSlots) {
        if (location < 0 || totalSlots <= 0 || location + totalSlots > 64) {
            return -1L;
        }
        long base = totalSlots == 64 ? -1L : ((1L << totalSlots) - 1L);
        return base << location;
    }

    private static int allocateFreeStageLocation(int preferred, int totalSlots, long usedMask) {
        long prefMask = slotMaskFor(preferred, totalSlots);
        if (preferred >= 0 && preferred + totalSlots <= 32 && prefMask != -1L && (usedMask & prefMask) == 0L) {
            return preferred;
        }
        for (int cand = 8; cand + totalSlots <= 24; cand++) {
            long mask = slotMaskFor(cand, totalSlots);
            if ((usedMask & mask) == 0L) {
                return cand;
            }
        }
        for (int cand = 24; cand + totalSlots <= 32; cand++) {
            long mask = slotMaskFor(cand, totalSlots);
            if ((usedMask & mask) == 0L) {
                return cand;
            }
        }
        for (int cand = 0; cand + totalSlots <= 8; cand++) {
            long mask = slotMaskFor(cand, totalSlots);
            if ((usedMask & mask) == 0L) {
                return cand;
            }
        }
        return Math.max(0, preferred);
    }

    private static String defaultZeroExpr(String type) {
        return switch (type) {
            case "float" -> "0.0";
            case "double" -> "0.0";
            case "int" -> "0";
            case "uint" -> "0u";
            case "bool" -> "false";
            default -> {
                if (type.startsWith("vec") || type.startsWith("mat") || type.startsWith("dvec") || type.startsWith("dmat")) {
                    yield type + "(0.0)";
                }
                if (type.startsWith("ivec")) {
                    yield type + "(0)";
                }
                if (type.startsWith("uvec")) {
                    yield type + "(0u)";
                }
                if (type.startsWith("bvec")) {
                    yield type + "(false)";
                }
                yield type + "(0)";
            }
        };
    }

    private static String texcoordCopyExpr(String varName, String varType) {
        return switch (varType) {
            case "vec4" -> varName;
            case "vec3" -> "vec4(" + varName + ", 1.0)";
            case "vec2" -> "vec4(" + varName + ", 0.0, 1.0)";
            default -> "vec4(0.0, 0.0, 0.0, 1.0)";
        };
    }

    private static int findMainOpenBrace(String glsl) {
        int searchFrom = 0;
        while (searchFrom < glsl.length()) {
            int idx = glsl.indexOf("main", searchFrom);
            if (idx < 0) {
                return -1;
            }
            boolean leftOk = idx == 0 || !isIdentPart(glsl.charAt(idx - 1));
            int after = idx + 4;
            boolean rightOk = after >= glsl.length() || !isIdentPart(glsl.charAt(after));
            if (leftOk && rightOk) {
                int p = after;
                while (p < glsl.length() && Character.isWhitespace(glsl.charAt(p))) {
                    p++;
                }
                if (p < glsl.length() && glsl.charAt(p) == '(') {
                    int closeP = glsl.indexOf(')', p + 1);
                    if (closeP >= 0) {
                        int b = closeP + 1;
                        while (b < glsl.length() && Character.isWhitespace(glsl.charAt(b))) {
                            b++;
                        }
                        if (b < glsl.length() && glsl.charAt(b) == '{') {
                            return b;
                        }
                    }
                }
            }
            searchFrom = idx + 4;
        }
        return -1;
    }

    private static int findMainDeclStart(String glsl, int mainOpenBrace) {
        int idx = glsl.lastIndexOf("void", mainOpenBrace);
        if (idx >= 0) {
            return idx;
        }
        return Math.max(0, mainOpenBrace);
    }

    private static int findMatchingCloseBrace(String glsl, int openBrace) {
        int depth = 0;
        for (int i = openBrace; i < glsl.length(); i++) {
            char c = glsl.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    static LinkedStageGlsl reconcileLinkedStageInterfaces(String vertexGlsl, String fragmentGlsl) {
        if (vertexGlsl == null || fragmentGlsl == null || vertexGlsl.isEmpty() || fragmentGlsl.isEmpty()) {
            return new LinkedStageGlsl(vertexGlsl, fragmentGlsl);
        }
        String[] vLines = vertexGlsl.split("\n", -1);
        String[] fLines = fragmentGlsl.split("\n", -1);
        Map<String, ParsedStageVarying> vOuts = new LinkedHashMap<>();
        Map<String, ParsedStageVarying> fIns = new LinkedHashMap<>();
        long usedVertexMask = 0L;
        for (int i = 0; i < vLines.length; i++) {
            ParsedStageVarying pv = parseStageVaryingLine(vLines[i], "out", i);
            if (pv != null) {
                vOuts.putIfAbsent(pv.name(), pv);
                long mask = slotMaskFor(pv.location(), pv.totalSlots());
                if (mask != -1L) {
                    usedVertexMask |= mask;
                }
            }
        }
        for (int i = 0; i < fLines.length; i++) {
            ParsedStageVarying pf = parseStageVaryingLine(fLines[i], "in", i);
            if (pf != null) {
                fIns.putIfAbsent(pf.name(), pf);
            }
        }
        if (fIns.isEmpty()) {
            return new LinkedStageGlsl(vertexGlsl, fragmentGlsl);
        }

        boolean fragChanged = false;
        StringBuilder injectedDecls = new StringBuilder();
        StringBuilder injectedHeadInits = new StringBuilder();
        StringBuilder injectedTailInits = new StringBuilder();
        for (ParsedStageVarying pf : fIns.values()) {
            ParsedStageVarying pv = vOuts.get(pf.name());
            if (pv != null) {
                if (pf.location() != pv.location()) {
                    fLines[pf.lineIndex()] = rewriteLayoutLocation(fLines[pf.lineIndex()], pv.location());
                    fragChanged = true;
                }
            } else {
                int targetLoc = allocateFreeStageLocation(pf.location(), pf.totalSlots(), usedVertexMask);
                long mask = slotMaskFor(targetLoc, pf.totalSlots());
                if (mask != -1L) {
                    usedVertexMask |= mask;
                }
                if (targetLoc != pf.location()) {
                    fLines[pf.lineIndex()] = rewriteLayoutLocation(fLines[pf.lineIndex()], targetLoc);
                    fragChanged = true;
                }
                injectedDecls.append("layout(location = ").append(targetLoc).append(") ");
                if (!pf.qualifiers().isEmpty()) {
                    injectedDecls.append(pf.qualifiers()).append(' ');
                }
                injectedDecls.append("out ").append(pf.type()).append(' ').append(pf.name()).append(pf.arraySuffix()).append(";\n");
                if ("anvil_TexCoord".equals(pf.name()) && "[8]".equals(pf.arraySuffix())) {
                    ParsedStageVarying tex = vOuts.get("texcoord");
                    if (tex == null) {
                        tex = vOuts.get("vTexCoord");
                    }
                    if (tex != null) {
                        injectedHeadInits.append("    anvil_TexCoord[0] = vec4(0.0, 0.0, 0.0, 1.0);\n");
                        injectedTailInits.append("    anvil_TexCoord[0] = ").append(texcoordCopyExpr(tex.name(), tex.type())).append(";\n");
                    } else if (vertexGlsl.contains("anvil_fullscreen_uv")) {
                        injectedHeadInits.append("    anvil_TexCoord[0] = vec4(anvil_fullscreen_uv, 0.0, 1.0);\n");
                    } else {
                        injectedHeadInits.append("    anvil_TexCoord[0] = vec4(0.0, 0.0, 0.0, 1.0);\n");
                    }
                    for (int k = 1; k < 8; k++) {
                        injectedHeadInits.append("    anvil_TexCoord[").append(k).append("] = vec4(0.0);\n");
                    }
                } else if (pf.arraySuffix().isEmpty()) {
                    injectedHeadInits.append("    ").append(pf.name()).append(" = ").append(defaultZeroExpr(pf.type())).append(";\n");
                } else {
                    for (int k = 0; k < pf.arrayCount(); k++) {
                        injectedHeadInits.append("    ").append(pf.name()).append("[").append(k).append("] = ").append(defaultZeroExpr(pf.type())).append(";\n");
                    }
                }
            }
        }

        String outFrag = fragChanged ? String.join("\n", fLines) : fragmentGlsl;
        String outVert = vertexGlsl;
        if (!injectedDecls.isEmpty()) {
            int mainOpen = findMainOpenBrace(outVert);
            if (mainOpen >= 0) {
                int mainDecl = findMainDeclStart(outVert, mainOpen);
                int mainClose = findMatchingCloseBrace(outVert, mainOpen);
                StringBuilder vb = new StringBuilder(outVert.length() + injectedDecls.length() + injectedHeadInits.length() + injectedTailInits.length());
                vb.append(outVert, 0, mainDecl);
                vb.append(injectedDecls);
                vb.append(outVert, mainDecl, mainOpen + 1);
                vb.append('\n').append(injectedHeadInits);
                if (!injectedTailInits.isEmpty() && mainClose > mainOpen) {
                    vb.append(outVert, mainOpen + 1, mainClose);
                    vb.append('\n').append(injectedTailInits);
                    vb.append(outVert, mainClose, outVert.length());
                } else {
                    vb.append(outVert, mainOpen + 1, outVert.length());
                }
                outVert = vb.toString();
            } else {
                outVert = outVert + "\n" + injectedDecls;
            }
        }
        return new LinkedStageGlsl(outVert, outFrag);
    }

    private static String rewriteLayoutLocation(String line, int newLocation) {
        int start = line.indexOf("layout(");
        if (start < 0) {
            return line;
        }
        int end = line.indexOf(')', start);
        if (end < 0) {
            return line;
        }
        return line.substring(0, start) + "layout(location = " + newLocation + ")" + line.substring(end + 1);
    }

    private static int fnv1a32(String s) {
        int h = 0x811c9dc5;
        for (int i = 0; i < s.length(); i++) {
            h ^= (s.charAt(i) & 0xFF);
            h *= 0x01000193;
        }
        return h;
    }

    private static int locationSlotsForType(String type) {
        return switch (type) {
            case "mat4", "mat4x4", "dmat4" -> 4;
            case "mat3", "mat3x3", "mat3x4", "dmat3" -> 3;
            case "mat2", "mat2x2", "mat2x3", "mat2x4", "dmat2" -> 2;
            default -> 1;
        };
    }

    private static boolean isOpaqueGlslType(String type) {
        return type.startsWith("sampler")
            || type.startsWith("isampler")
            || type.startsWith("usampler")
            || type.startsWith("image")
            || type.startsWith("iimage")
            || type.startsWith("uimage")
            || "atomic_uint".equals(type)
            || type.startsWith("subpassInput");
    }

    private static String stripPrecisionQualifier(String s) {
        if (startsWithKeyword(s, "highp")) {
            return trimHorizontal(s.substring(5));
        }
        if (startsWithKeyword(s, "mediump")) {
            return trimHorizontal(s.substring(7));
        }
        if (startsWithKeyword(s, "lowp")) {
            return trimHorizontal(s.substring(4));
        }
        return s;
    }

    private static String rewriteExpressions(String line, boolean lowerShadowSampler) {
        StringBuilder sb = new StringBuilder(line.length() + 16);
        int n = line.length();
        int i = 0;
        while (i < n) {
            char c = line.charAt(i);
            if (isIdentStart(c)) {
                boolean precededByDot = prevNonSpaceChar(line, i) == '.';
                int start = i;
                i++;
                while (i < n && isIdentPart(line.charAt(i))) {
                    i++;
                }
                String ident = line.substring(start, i);
                int afterSpaces = skipHorizontal(line, i);
                boolean followedByCall = afterSpaces < n && line.charAt(afterSpaces) == '(';

                if (lowerShadowSampler && !precededByDot && "sampler2DShadow".equals(ident)) {
                    sb.append("sampler2D");
                    continue;
                }
                if ("gl_FragColor".equals(ident)) {
                    sb.append("anvil_fragData0");
                    continue;
                }
                if ("gl_FragData".equals(ident)) {
                    int j = afterSpaces;
                    if (j < n && line.charAt(j) == '[') {
                        int dPos = skipHorizontal(line, j + 1);
                        if (dPos < n && line.charAt(dPos) >= '0' && line.charAt(dPos) <= '7') {
                            int closePos = skipHorizontal(line, dPos + 1);
                            if (closePos < n && line.charAt(closePos) == ']') {
                                sb.append("anvil_fragData").append(line.charAt(dPos));
                                i = closePos + 1;
                                continue;
                            }
                        }
                    }
                }
                if (!precededByDot && followedByCall) {
                    switch (ident) {
                        case "texture2D", "texture3D", "textureCube" -> {
                            sb.append("texture");
                            continue;
                        }
                        case "texture2DLod", "texture3DLod", "textureCubeLod", "texture2DLodARB", "texture3DLodARB", "textureCubeLodARB", "texture2DLodEXT" -> {
                            sb.append("textureLod");
                            continue;
                        }
                        case "texture2DGradARB", "texture3DGradARB", "textureCubeGradARB", "texture2DGradEXT" -> {
                            sb.append("textureGrad");
                            continue;
                        }
                        case "texture2DProjLod", "texture2DProjLodARB" -> {
                            sb.append("textureProjLod");
                            continue;
                        }
                        case "texture2DProjGradARB" -> {
                            sb.append("textureProjGrad");
                            continue;
                        }
                        case "shadow2DGradARB" -> {
                            sb.append("anvil_shadow2DGrad");
                            continue;
                        }
                        case "texture2DProj" -> {
                            sb.append("textureProj");
                            continue;
                        }
                        case "shadow2D" -> {
                            sb.append("anvil_shadow2D");
                            continue;
                        }
                        case "shadow2DLod" -> {
                            sb.append("anvil_shadow2DLod");
                            continue;
                        }
                        default -> {}
                    }
                }
                if (!precededByDot && !followedByCall && "texture".equals(ident)) {
                    sb.append("anvil_sampler_texture");
                    continue;
                }
                sb.append(ident);
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    private static char prevNonSpaceChar(String s, int idx) {
        int k = idx - 1;
        while (k >= 0 && (s.charAt(k) == ' ' || s.charAt(k) == '\t')) {
            k--;
        }
        return k >= 0 ? s.charAt(k) : '\0';
    }

    static String canonicalizePath(String raw) {
        if (raw == null) {
            return null;
        }
        String norm = raw.replace('\\', '/');
        List<String> stack = new ArrayList<>();
        int start = 0;
        int n = norm.length();
        while (start <= n) {
            int slash = norm.indexOf('/', start);
            String seg = slash < 0 ? norm.substring(start) : norm.substring(start, slash);
            if (!seg.isEmpty() && !".".equals(seg)) {
                if ("..".equals(seg)) {
                    if (stack.isEmpty()) {
                        return null;
                    }
                    stack.removeLast();
                } else {
                    stack.add(seg);
                }
            }
            if (slash < 0) {
                break;
            }
            start = slash + 1;
        }
        if (stack.isEmpty()) {
            return "/";
        }
        return "/" + String.join("/", stack);
    }

    private static int resolveIncludeIndex(String curCanonicalPath, String rawTarget, String[] canonicalFilePaths) {
        String target = trimHorizontal(rawTarget).replace('\\', '/');
        if (target.isEmpty()) {
            return -1;
        }
        if (target.charAt(0) == '/') {
            String cand1 = canonicalizePath(target);
            if (cand1 == null) {
                return -1;
            }
            for (int i = 0; i < canonicalFilePaths.length; i++) {
                if (canonicalFilePaths[i].equals(cand1)) {
                    return i;
                }
            }
            String cand2;
            if ("/shaders".equals(cand1)) {
                cand2 = "/";
            } else if (cand1.startsWith("/shaders/")) {
                cand2 = cand1.substring("/shaders".length());
            } else if ("/".equals(cand1)) {
                cand2 = "/shaders";
            } else {
                cand2 = "/shaders" + cand1;
            }
            for (int i = 0; i < canonicalFilePaths.length; i++) {
                if (canonicalFilePaths[i].equals(cand2)) {
                    return i;
                }
            }
            return -1;
        }

        int lastSlash = curCanonicalPath.lastIndexOf('/');
        String baseDir = lastSlash <= 0 ? "" : curCanonicalPath.substring(0, lastSlash);
        String cand = canonicalizePath(baseDir + "/" + target);
        if (cand == null) {
            return -1;
        }
        for (int i = 0; i < canonicalFilePaths.length; i++) {
            if (canonicalFilePaths[i].equals(cand)) {
                return i;
            }
        }
        return -1;
    }

    private static String parseIncludeTarget(String afterKeyword) {
        String s = trimHorizontal(afterKeyword);
        if (s.length() < 3) {
            return null;
        }
        char open = s.charAt(0);
        char close = open == '"' ? '"' : (open == '<' ? '>' : '\0');
        if (close == '\0') {
            return null;
        }
        int end = s.indexOf(close, 1);
        if (end <= 1) {
            return null;
        }
        return s.substring(1, end);
    }

    private static List<String> splitPhysicalLines(String s) {
        if (s.isEmpty()) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        int start = 0;
        int n = s.length();
        while (start < n) {
            int nl = s.indexOf('\n', start);
            int end = nl < 0 ? n : nl;
            int cleanEnd = (end > start && s.charAt(end - 1) == '\r') ? end - 1 : end;
            lines.add(s.substring(start, cleanEnd));
            if (nl < 0) {
                break;
            }
            start = nl + 1;
        }
        return lines;
    }

    private static boolean endsWithOddBackslashes(CharSequence s) {
        int count = 0;
        for (int i = s.length() - 1; i >= 0 && s.charAt(i) == '\\'; i--) {
            count++;
        }
        return (count & 1) == 1;
    }

    private static int countNewlines(byte[] utf8) {
        int c = 0;
        for (byte b : utf8) {
            if (b == '\n') {
                c++;
            }
        }
        return c;
    }

    private static boolean startsWithKeyword(String s, String kw) {
        if (!s.startsWith(kw)) {
            return false;
        }
        return s.length() == kw.length() || !isIdentPart(s.charAt(kw.length()));
    }

    private static boolean containsIdentifier(String s, String kw) {
        int idx = 0;
        while ((idx = s.indexOf(kw, idx)) >= 0) {
            boolean okBefore = idx == 0 || !isIdentPart(s.charAt(idx - 1));
            int end = idx + kw.length();
            boolean okAfter = end == s.length() || !isIdentPart(s.charAt(end));
            if (okBefore && okAfter) {
                return true;
            }
            idx = end;
        }
        return false;
    }

    private static int findFirstWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t') {
                return i;
            }
        }
        return -1;
    }

    private static int skipHorizontal(String s, int from) {
        int i = from;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) {
            i++;
        }
        return i;
    }

    private static String trimLeadingHorizontal(String s) {
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) {
            i++;
        }
        return i == 0 ? s : s.substring(i);
    }

    private static String trimHorizontal(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && (s.charAt(start) == ' ' || s.charAt(start) == '\t' || s.charAt(start) == '\r')) {
            start++;
        }
        while (end > start && (s.charAt(end - 1) == ' ' || s.charAt(end - 1) == '\t' || s.charAt(end - 1) == '\r')) {
            end--;
        }
        return (start == 0 && end == s.length()) ? s : s.substring(start, end);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return isIdentStart(c) || isDigit(c);
    }
}
