package dev.itsuki.anvil.client.shader;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.client.shader.AnvilShaderProgramLayoutV4Snapshot.ReflectedUniformVar;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class ShaderNative {
    private static final class RuntimeHolder {
        static final SymbolLookup LOOKUP = AnvilBootstrap.symbolLookup();
        static final ShaderNative INSTANCE = LOOKUP != null ? bind(LOOKUP) : null;
        static final MethodHandle MH_PARSE_PROPERTIES = INSTANCE != null ? INSTANCE.parseProperties : null;
        static final MethodHandle MH_PREPROCESS_GLSL = INSTANCE != null ? INSTANCE.preprocessGlsl : null;
        static final MethodHandle MH_PREPROCESS_GLSL_V4 = INSTANCE != null ? INSTANCE.preprocessGlslV4 : null;
        static final MethodHandle MH_CULL_SHADOW_CASCADE = INSTANCE != null ? INSTANCE.cullShadowCascade : null;
    }

    private static volatile SymbolLookup cachedLookup;
    private static volatile ShaderNative cachedInstance;

    private final SymbolLookup lookup;
    private final MethodHandle abiVersion;
    private final MethodHandle parseProperties;
    private final MethodHandle preprocessGlsl;
    private final MethodHandle preprocessGlslV4;
    private final MethodHandle cullShadowCascade;

    private ShaderNative(SymbolLookup lookup) {
        this.lookup = Objects.requireNonNull(lookup, "lookup");
        ShaderLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.abiVersion = downcall(linker, lookup, "anvil_abi_version", AnvilLayouts.FN_ABI_VERSION);
        this.parseProperties = downcall(linker, lookup, "anvil_shader_parse_properties", ShaderLayouts.FN_SHADER_PARSE_PROPERTIES);
        this.preprocessGlsl = downcall(linker, lookup, "anvil_shader_preprocess_glsl", ShaderLayouts.FN_SHADER_PREPROCESS_GLSL);
        this.preprocessGlslV4 = downcall(linker, lookup, "anvil_shader_preprocess_glsl_v4", ShaderLayouts.FN_SHADER_PREPROCESS_GLSL_V4);
        this.cullShadowCascade = downcall(linker, lookup, "anvil_cull_shadow_cascade", ShaderLayouts.FN_CULL_SHADOW_CASCADE);
    }

    private static MethodHandle downcall(
        Linker linker,
        SymbolLookup lookup,
        String symbol,
        FunctionDescriptor descriptor
    ) {
        MemorySegment addr = lookup.find(symbol)
            .orElseThrow(() -> new IllegalStateException("Missing native symbol: " + symbol));
        return linker.downcallHandle(addr, descriptor);
    }

    private int abiVersion() {
        try {
            return (int) abiVersion.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static ShaderNative bind(SymbolLookup lookup) {
        ShaderNative bound = new ShaderNative(lookup);
        int version = bound.abiVersion();
        if (version != AnvilLayouts.ANVIL_ABI_VERSION) {
            throw new IllegalStateException(
                "Anvil shader ABI mismatch: expected " + AnvilLayouts.ANVIL_ABI_VERSION + " but got " + version
            );
        }
        return bound;
    }

    public static ShaderNative globalOrNull() {
        SymbolLookup live = AnvilBootstrap.symbolLookup();
        if (live == null) {
            return null;
        }
        if (live == RuntimeHolder.LOOKUP && RuntimeHolder.INSTANCE != null) {
            return RuntimeHolder.INSTANCE;
        }
        ShaderNative existing = cachedInstance;
        if (existing != null && cachedLookup == live) {
            return existing;
        }
        synchronized (ShaderNative.class) {
            if (cachedInstance != null && cachedLookup == live) {
                return cachedInstance;
            }
            ShaderNative bound = bind(live);
            cachedLookup = live;
            cachedInstance = bound;
            return bound;
        }
    }

    public int parsePropertiesRaw(
        MemorySegment utf8Ptr,
        int utf8Len,
        MemorySegment normBufPtr,
        int normBufCap,
        MemorySegment outNormLenPtr,
        MemorySegment outSpansPtr,
        int spansCap,
        MemorySegment outSpansCountPtr
    ) {
        try {
            if (this.lookup == RuntimeHolder.LOOKUP && RuntimeHolder.MH_PARSE_PROPERTIES != null) {
                return (int) RuntimeHolder.MH_PARSE_PROPERTIES.invokeExact(
                    utf8Ptr,
                    utf8Len,
                    normBufPtr,
                    normBufCap,
                    outNormLenPtr,
                    outSpansPtr,
                    spansCap,
                    outSpansCountPtr
                );
            }
            return (int) parseProperties.invokeExact(
                utf8Ptr,
                utf8Len,
                normBufPtr,
                normBufCap,
                outNormLenPtr,
                outSpansPtr,
                spansCap,
                outSpansCountPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int preprocessGlslRaw(
        MemorySegment blobUtf8Ptr,
        int blobUtf8Len,
        MemorySegment filesPtr,
        int fileCount,
        MemorySegment cfgPtr,
        MemorySegment outGlslUtf8Ptr,
        int outGlslCap,
        MemorySegment outGlslLenPtr,
        MemorySegment outDirectivesPtr,
        MemorySegment outStatsPtr
    ) {
        try {
            if (this.lookup == RuntimeHolder.LOOKUP && RuntimeHolder.MH_PREPROCESS_GLSL != null) {
                return (int) RuntimeHolder.MH_PREPROCESS_GLSL.invokeExact(
                    blobUtf8Ptr,
                    blobUtf8Len,
                    filesPtr,
                    fileCount,
                    cfgPtr,
                    outGlslUtf8Ptr,
                    outGlslCap,
                    outGlslLenPtr,
                    outDirectivesPtr,
                    outStatsPtr
                );
            }
            return (int) preprocessGlsl.invokeExact(
                blobUtf8Ptr,
                blobUtf8Len,
                filesPtr,
                fileCount,
                cfgPtr,
                outGlslUtf8Ptr,
                outGlslCap,
                outGlslLenPtr,
                outDirectivesPtr,
                outStatsPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int preprocessGlslV4Raw(
        MemorySegment blobUtf8Ptr,
        int blobUtf8Len,
        MemorySegment filesPtr,
        int fileCount,
        MemorySegment cfgPtr,
        MemorySegment outGlslUtf8Ptr,
        int outGlslCap,
        MemorySegment outGlslLenPtr,
        MemorySegment outDirectivesPtr,
        MemorySegment outLayoutPtr,
        MemorySegment outUniformsPtr,
        int outUniformsCap,
        MemorySegment outUniformNamesPtr,
        int outUniformNamesCap,
        MemorySegment outStatsPtr
    ) {
        try {
            if (this.lookup == RuntimeHolder.LOOKUP && RuntimeHolder.MH_PREPROCESS_GLSL_V4 != null) {
                return (int) RuntimeHolder.MH_PREPROCESS_GLSL_V4.invokeExact(
                    blobUtf8Ptr,
                    blobUtf8Len,
                    filesPtr,
                    fileCount,
                    cfgPtr,
                    outGlslUtf8Ptr,
                    outGlslCap,
                    outGlslLenPtr,
                    outDirectivesPtr,
                    outLayoutPtr,
                    outUniformsPtr,
                    outUniformsCap,
                    outUniformNamesPtr,
                    outUniformNamesCap,
                    outStatsPtr
                );
            }
            return (int) preprocessGlslV4.invokeExact(
                blobUtf8Ptr,
                blobUtf8Len,
                filesPtr,
                fileCount,
                cfgPtr,
                outGlslUtf8Ptr,
                outGlslCap,
                outGlslLenPtr,
                outDirectivesPtr,
                outLayoutPtr,
                outUniformsPtr,
                outUniformsCap,
                outUniformNamesPtr,
                outUniformNamesCap,
                outStatsPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int cullShadowCascadeRaw(
        MemorySegment paramsPtr,
        MemorySegment minXPtr,
        MemorySegment minYPtr,
        MemorySegment minZPtr,
        MemorySegment maxXPtr,
        MemorySegment maxYPtr,
        MemorySegment maxZPtr,
        int count,
        MemorySegment outCasterFlagsPtr,
        MemorySegment outStatsPtr
    ) {
        try {
            if (this.lookup == RuntimeHolder.LOOKUP && RuntimeHolder.MH_CULL_SHADOW_CASCADE != null) {
                return (int) RuntimeHolder.MH_CULL_SHADOW_CASCADE.invokeExact(
                    paramsPtr,
                    minXPtr,
                    minYPtr,
                    minZPtr,
                    maxXPtr,
                    maxYPtr,
                    maxZPtr,
                    count,
                    outCasterFlagsPtr,
                    outStatsPtr
                );
            }
            return (int) cullShadowCascade.invokeExact(
                paramsPtr,
                minXPtr,
                minYPtr,
                minZPtr,
                maxXPtr,
                maxYPtr,
                maxZPtr,
                count,
                outCasterFlagsPtr,
                outStatsPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static AnvilShaderDirectivesSnapshot readDirectives(MemorySegment seg) {
        int count = seg.get(ValueLayout.JAVA_INT, 0L);
        int capped = Math.max(0, Math.min(8, count));
        List<Integer> targets = new ArrayList<>(capped);
        for (int i = 0; i < capped; i++) {
            targets.add(Byte.toUnsignedInt(seg.get(ValueLayout.JAVA_BYTE, 4L + i)));
        }
        return new AnvilShaderDirectivesSnapshot(
            count,
            Collections.unmodifiableList(targets),
            seg.get(ValueLayout.JAVA_INT, 12L),
            seg.get(ValueLayout.JAVA_INT, 16L),
            seg.get(ValueLayout.JAVA_INT, 20L),
            seg.get(ValueLayout.JAVA_INT, 24L),
            seg.get(ValueLayout.JAVA_INT, 28L),
            seg.get(ValueLayout.JAVA_INT, 32L),
            seg.get(ValueLayout.JAVA_INT, 36L),
            seg.get(ValueLayout.JAVA_INT, 40L)
        );
    }

    public static AnvilShaderProgramLayoutV4Snapshot readLayoutV4(
        MemorySegment layoutSeg,
        MemorySegment uniformsSeg,
        MemorySegment namesSeg,
        int namesCap
    ) {
        int packUboTotalBytes = layoutSeg.get(ValueLayout.JAVA_INT, 0L);
        int uniformCount = layoutSeg.get(ValueLayout.JAVA_INT, 4L);
        int colortexMask = layoutSeg.get(ValueLayout.JAVA_INT, 8L);
        int depthtexMask = layoutSeg.get(ValueLayout.JAVA_INT, 12L);
        int shadowtexMask = layoutSeg.get(ValueLayout.JAVA_INT, 16L);
        int unsupportedFlags = layoutSeg.get(ValueLayout.JAVA_INT, 20L);

        List<ReflectedUniformVar> vars = new ArrayList<>(Math.max(0, uniformCount));
        long stride = ShaderLayouts.UNIFORM_VAR_LAYOUT.byteSize();
        for (int i = 0; i < uniformCount; i++) {
            long base = (long) i * stride;
            int nameOff = uniformsSeg.get(ValueLayout.JAVA_INT, base);
            int nameLen = uniformsSeg.get(ValueLayout.JAVA_INT, base + 4L);
            int typeId = uniformsSeg.get(ValueLayout.JAVA_INT, base + 8L);
            int std140Off = uniformsSeg.get(ValueLayout.JAVA_INT, base + 12L);
            int std140Size = uniformsSeg.get(ValueLayout.JAVA_INT, base + 16L);
            int arrayCount = uniformsSeg.get(ValueLayout.JAVA_INT, base + 20L);
            byte[] nameBytes = new byte[nameLen];
            if (nameLen > 0 && nameOff + nameLen <= namesCap) {
                MemorySegment.copy(namesSeg, ValueLayout.JAVA_BYTE, nameOff, nameBytes, 0, nameLen);
            }
            vars.add(new ReflectedUniformVar(
                new String(nameBytes, StandardCharsets.UTF_8),
                typeId,
                std140Off,
                std140Size,
                arrayCount
            ));
        }

        return new AnvilShaderProgramLayoutV4Snapshot(
            packUboTotalBytes,
            uniformCount,
            colortexMask,
            depthtexMask,
            shadowtexMask,
            unsupportedFlags,
            Collections.unmodifiableList(vars)
        );
    }

    public static AnvilShaderStatsSnapshot readStats(MemorySegment seg) {
        return new AnvilShaderStatsSnapshot(
            seg.get(ValueLayout.JAVA_LONG, 0L),
            seg.get(ValueLayout.JAVA_LONG, 8L),
            seg.get(ValueLayout.JAVA_LONG, 16L),
            seg.get(ValueLayout.JAVA_LONG, 24L),
            seg.get(ValueLayout.JAVA_LONG, 32L)
        );
    }
}
