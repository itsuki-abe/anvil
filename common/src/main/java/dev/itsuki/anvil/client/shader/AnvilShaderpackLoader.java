package dev.itsuki.anvil.client.shader;

import com.mojang.blaze3d.pipeline.GlslCompiler;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.util.ShaderCompileException;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.PreprocessedStage;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.SpvStageArtifact;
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
    private static final LongAdder TOTAL_SPV_MODULES_COMPILED = new LongAdder();
    private static final LongAdder TOTAL_SPV_BYTES_EMITTED = new LongAdder();
    private static final LongAdder TOTAL_COMPILER_INVOCATIONS = new LongAdder();
    private static final ThreadLocal<BoundPackContext> BOUND_PACK_CONTEXT = new ThreadLocal<>();

    public record BoundPackContext(AnvilShaderpackSource source, int entryFileIndex, int stageKind, int faultMode) {}

    private static volatile int faultModeOverride = ShaderLayouts.ANVIL_SHADER_FAULT_NONE;
    private static final Map<Path, CachedPackEntry> DISCOVERED_CACHE = new ConcurrentHashMap<>();
    private static volatile List<AnvilCompiledShaderpack> lastDiscoveredPacks = List.of();

    private record CachedPackEntry(long lastModifiedMillis, boolean nativeUsed, AnvilCompiledShaderpack pack) {}

    public record PreprocessOutcome(String glslSource, AnvilShaderDirectivesSnapshot directives) {}

    private static final ThreadLocal<NativeScratch> SCRATCH = ThreadLocal.withInitial(NativeScratch::new);

    private static final class NativeScratch {
        private Arena arena = Arena.ofAuto();
        private int propsCap = 16384;
        private int blobCap = 65536;
        private int outCap = 131072;
        private int filesCap = 128;
        private int spansCap = 256;

        private MemorySegment propsSeg = arena.allocate(propsCap, 8L);
        private MemorySegment blobSeg = arena.allocate(blobCap, 8L);
        private MemorySegment outSeg = arena.allocate(outCap, 8L);
        private MemorySegment filesSeg = arena.allocate(ShaderLayouts.FILE_ENTRY_LAYOUT, filesCap);
        private MemorySegment spansSeg = arena.allocate(ShaderLayouts.PROPERTY_SPAN_LAYOUT, spansCap);
        private MemorySegment cfgSeg = arena.allocate(ShaderLayouts.PREPROCESS_CONFIG_LAYOUT);
        private MemorySegment directivesSeg = arena.allocate(ShaderLayouts.DIRECTIVES_LAYOUT);
        private MemorySegment statsSeg = arena.allocate(ShaderLayouts.SHADER_STATS_LAYOUT);
        private MemorySegment outLenSeg = arena.allocate(ValueLayout.JAVA_INT);
        private MemorySegment outCountSeg = arena.allocate(ValueLayout.JAVA_INT);
        private AnvilShaderpackSource lastStagedSource;

        void ensureCaps(int reqProps, int reqBlob, int reqOut, int reqFiles, int reqSpans) {
            if (reqProps <= propsCap && reqBlob <= blobCap && reqOut <= outCap && reqFiles <= filesCap && reqSpans <= spansCap) {
                return;
            }
            propsCap = Math.max(propsCap, nextPow2(Math.max(64, reqProps)));
            blobCap = Math.max(blobCap, nextPow2(Math.max(64, reqBlob)));
            outCap = Math.max(outCap, nextPow2(Math.max(256, reqOut)));
            filesCap = Math.max(filesCap, nextPow2(Math.max(16, reqFiles)));
            spansCap = Math.max(spansCap, nextPow2(Math.max(32, reqSpans)));
            arena = Arena.ofAuto();
            propsSeg = arena.allocate(propsCap, 8L);
            blobSeg = arena.allocate(blobCap, 8L);
            outSeg = arena.allocate(outCap, 8L);
            filesSeg = arena.allocate(ShaderLayouts.FILE_ENTRY_LAYOUT, filesCap);
            spansSeg = arena.allocate(ShaderLayouts.PROPERTY_SPAN_LAYOUT, spansCap);
            cfgSeg = arena.allocate(ShaderLayouts.PREPROCESS_CONFIG_LAYOUT);
            directivesSeg = arena.allocate(ShaderLayouts.DIRECTIVES_LAYOUT);
            statsSeg = arena.allocate(ShaderLayouts.SHADER_STATS_LAYOUT);
            outLenSeg = arena.allocate(ValueLayout.JAVA_INT);
            outCountSeg = arena.allocate(ValueLayout.JAVA_INT);
            lastStagedSource = null;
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
        TOTAL_SPV_MODULES_COMPILED.reset();
        TOTAL_SPV_BYTES_EMITTED.reset();
        TOTAL_COMPILER_INVOCATIONS.reset();
        AnvilShadowCullBridge.resetStats();
    }

    public static void recordSpvCompilation(int byteCount) {
        TOTAL_SPV_MODULES_COMPILED.increment();
        TOTAL_SPV_BYTES_EMITTED.add(Math.max(0, byteCount));
    }

    public static long totalSpvModulesCompiled() {
        return TOTAL_SPV_MODULES_COMPILED.sum();
    }

    public static long totalSpvBytesEmitted() {
        return TOTAL_SPV_BYTES_EMITTED.sum();
    }

    public static void recordCompilerInvocation(int byteCount) {
        TOTAL_COMPILER_INVOCATIONS.increment();
        if (byteCount > 0) {
            TOTAL_SPV_BYTES_EMITTED.add(byteCount);
        }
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
        lastDiscoveredPacks = List.of();
    }

    public static List<AnvilCompiledShaderpack> lastDiscoveredPacks() {
        return lastDiscoveredPacks;
    }

    public static List<AnvilCompiledShaderpack> discoverAndRefreshCache(Path shaderpacksDir) {
        if (shaderpacksDir == null || !Files.isDirectory(shaderpacksDir)) {
            lastDiscoveredPacks = List.of();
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
            return lastDiscoveredPacks;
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
        List<AnvilCompiledShaderpack> immutable = Collections.unmodifiableList(loaded);
        lastDiscoveredPacks = immutable;
        return immutable;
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

    public static AnvilCompiledShaderpack loadPack(Path packPath, boolean forceJavaFallback) throws IOException {
        AnvilShaderpackSource source = AnvilShaderpackSource.load(packPath);
        return compileSource(source, forceJavaFallback, faultModeOverride);
    }

    public static AnvilCompiledShaderpack compileSource(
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
        Map<String, String> props;
        boolean usedNative = nativeApiOrNull != null;
        if (nativeApiOrNull != null) {
            props = parsePropertiesNative(nativeApiOrNull, source.propertiesUtf8());
        } else {
            props = parsePropertiesJava(source.propertiesUtf8());
        }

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

            PreprocessOutcome outcome;
            if (nativeApiOrNull != null) {
                outcome = preprocessGlslNative(
                    nativeApiOrNull,
                    source,
                    i,
                    stageKind,
                    DEFAULT_MAX_INCLUDE_DEPTH,
                    DEFAULT_TARGET_GLSL_VERSION,
                    ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL,
                    faultMode
                );
            } else {
                outcome = preprocessGlslJava(
                    source,
                    i,
                    stageKind,
                    DEFAULT_MAX_INCLUDE_DEPTH,
                    DEFAULT_TARGET_GLSL_VERSION,
                    ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL,
                    faultMode
                );
            }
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
            recordSpvCompilation(rem);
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
            scratch.ensureCaps(Math.max(16, utf8.length), 16, normCap, 16, spansCap);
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
        scratch.ensureCaps(16, Math.max(16, blob.length), Math.max(16, outCap), Math.max(1, files.size()), 32);

        if (scratch.lastStagedSource != source) {
            if (blob.length > 0) {
                MemorySegment.copy(blob, 0, scratch.blobSeg, ValueLayout.JAVA_BYTE, 0L, blob.length);
            }
            long entryStride = ShaderLayouts.FILE_ENTRY_LAYOUT.byteSize();
            for (int i = 0; i < files.size(); i++) {
                FileEntrySlice f = files.get(i);
                long base = (long) i * entryStride;
                scratch.filesSeg.set(ValueLayout.JAVA_INT, base, f.pathOffset());
                scratch.filesSeg.set(ValueLayout.JAVA_INT, base + 4L, f.pathLen());
                scratch.filesSeg.set(ValueLayout.JAVA_INT, base + 8L, f.dataOffset());
                scratch.filesSeg.set(ValueLayout.JAVA_INT, base + 12L, f.dataLen());
            }
            scratch.lastStagedSource = source;
        }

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

    public static PreprocessOutcome preprocessGlslJava(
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
        JavaPass2State pass2 = new JavaPass2State(stageKind, faultMode, doAdapt);
        if (doAdapt) {
            int ver = targetGlslVersion == 0 ? DEFAULT_TARGET_GLSL_VERSION : targetGlslVersion;
            emitAdaptedHeader(out, ver, stageKind, pass1.fragOutputsMask, pass1.looseUniforms);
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
        final Map<String, UniformField> looseUniforms = new LinkedHashMap<>();

        JavaPass1State(int faultMode) {
            this.faultMode = faultMode;
        }
    }

    private static final class JavaPass2State {
        final int stageKind;
        final int faultMode;
        final boolean doAdapt;
        int nextAttrLocation = 5;
        int usedVaryingMask;

        JavaPass2State(int stageKind, int faultMode, boolean doAdapt) {
            this.stageKind = stageKind;
            this.faultMode = faultMode;
            this.doAdapt = doAdapt;
        }
    }

    private record StrippedLine(String code, boolean inBlockCommentAfter) {}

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
                continue;
            }

            parseConstDirective(trimmed, state);
            collectLooseUniforms(trimmed, state);
            scanFragOutputs(trimmed, state);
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
                if (startsWithKeyword(afterHash, "version")) {
                    if (!state.doAdapt) {
                        out.append(rawLine).append('\n');
                    }
                    continue;
                }
                if (state.doAdapt) {
                    out.append(rewriteExpressions(trimmed)).append('\n');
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

            if (tryRewriteUniformLine(trimmed, out)) {
                continue;
            }
            if (tryRewriteAttributeLine(trimmed, state, out)) {
                continue;
            }
            if (tryRewriteVaryingLine(trimmed, state, out)) {
                continue;
            }

            out.append(rewriteExpressions(trimmed)).append('\n');
        }
    }

    private static void emitAdaptedHeader(
        StringBuilder out,
        int targetVersion,
        int stageKind,
        int fragOutputsMask,
        Map<String, UniformField> looseUniforms
    ) {
        out.append("#version ").append(targetVersion).append('\n');
        out.append("layout(std140, binding = 0) uniform AnvilIrisBuiltins {\n");
        out.append("    mat4 anvil_ModelViewMatrix;\n");
        out.append("    mat4 anvil_ProjectionMatrix;\n");
        out.append("    mat4 anvil_ModelViewProjectionMatrix;\n");
        out.append("    mat3 anvil_NormalMatrix;\n");
        out.append("    vec4 anvil_ChunkOffset;\n");
        out.append("    vec3 anvil_CameraPosition;\n");
        out.append("    float anvil_FrameTimeCounter;\n");
        out.append("};\n");
        out.append("#define gl_ModelViewMatrix anvil_ModelViewMatrix\n");
        out.append("#define gl_ProjectionMatrix anvil_ProjectionMatrix\n");
        out.append("#define gl_ModelViewProjectionMatrix anvil_ModelViewProjectionMatrix\n");
        out.append("#define gl_NormalMatrix anvil_NormalMatrix\n");
        out.append("vec4 anvil_shadow2D(sampler2DShadow s, vec3 c) { return vec4(texture(s, c)); }\n");
        out.append("vec4 anvil_shadow2DLod(sampler2DShadow s, vec3 c, float l) { return vec4(textureLod(s, c, l)); }\n");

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
            out.append("#define ftransform() (anvil_ModelViewProjectionMatrix * anvil_in_Position)\n");
        } else {
            out.append("#define gl_Color vec4(1.0, 1.0, 1.0, 1.0)\n");
            for (int k = 0; k < 8; k++) {
                if ((fragOutputsMask & (1 << k)) != 0) {
                    out.append("layout(location = ").append(k).append(") out vec4 anvil_fragData").append(k).append(";\n");
                }
            }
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

    private static void collectLooseUniforms(String trimmed, JavaPass1State state) {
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
        if (isOpaqueGlslType(type)) {
            return;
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
                    if ("texture".equals(name)) {
                        name = "anvil_sampler_texture";
                    }
                    state.looseUniforms.putIfAbsent(name, new UniformField(type, name, arr));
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

    private static boolean tryRewriteUniformLine(String trimmed, StringBuilder out) {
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
        String decls = trimHorizontal(rest.substring(sp + 1));
        out.append("uniform ").append(type).append(' ').append(rewriteExpressions(decls)).append(";\n");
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
        int loc = state.nextAttrLocation;
        state.nextAttrLocation += locationSlotsForType(type);
        out.append("layout(location = ").append(loc).append(") in ").append(type).append(' ')
            .append(rewriteExpressions(decl)).append(";\n");
        return true;
    }

    private static boolean tryRewriteVaryingLine(String trimmed, JavaPass2State state, StringBuilder out) {
        if (!trimmed.endsWith(";")) {
            return false;
        }
        String body = trimHorizontal(trimmed.substring(0, trimmed.length() - 1));
        StringBuilder quals = new StringBuilder();
        String cursor = body;
        while (true) {
            int sp = findFirstWhitespace(cursor);
            if (sp < 0) {
                return false;
            }
            String word = cursor.substring(0, sp);
            if ("varying".equals(word)) {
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
        String decl = trimHorizontal(cursor.substring(sp + 1));
        int br = decl.indexOf('[');
        String varName = br >= 0 ? trimHorizontal(decl.substring(0, br)) : decl;
        int slots = locationSlotsForType(type);
        int loc = assignVaryingLocation(varName, slots, state);
        String dir = state.stageKind == ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX ? "out" : "in";

        out.append("layout(location = ").append(loc).append(") ");
        if (!quals.isEmpty()) {
            out.append(quals).append(' ');
        }
        out.append(dir).append(' ').append(type).append(' ').append(rewriteExpressions(decl)).append(";\n");
        return true;
    }

    private static int assignVaryingLocation(String name, int slots, JavaPass2State state) {
        int preferred = switch (name) {
            case "texcoord", "vTexCoord" -> 0;
            case "lmcoord", "vLmCoord" -> 1;
            case "color", "glcolor", "vColor" -> 2;
            case "normal", "vNormal" -> 3;
            case "tangent", "vTangent" -> 4;
            case "binormal" -> 5;
            case "viewVector" -> 6;
            case "worldPos" -> 7;
            default -> 8 + (Integer.remainderUnsigned(fnv1a32(name), 8));
        };
        int slotMaskBase = (1 << slots) - 1;
        for (int probe = 0; probe < 16; probe++) {
            int cand = (preferred + probe) & 15;
            if (cand + slots > 16) {
                continue;
            }
            int needed = slotMaskBase << cand;
            if ((state.usedVaryingMask & needed) == 0) {
                state.usedVaryingMask |= needed;
                return cand;
            }
        }
        return preferred & 15;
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

    private static String rewriteExpressions(String line) {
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
                        case "texture2DLod", "texture3DLod", "textureCubeLod" -> {
                            sb.append("textureLod");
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
