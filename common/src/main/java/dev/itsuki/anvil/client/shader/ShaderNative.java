package dev.itsuki.anvil.client.shader;

import dev.itsuki.anvil.AnvilBootstrap;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class ShaderNative {
    private static volatile SymbolLookup cachedLookup;
    private static volatile ShaderNative cachedInstance;

    private final MethodHandle parseProperties;
    private final MethodHandle preprocessGlsl;
    private final MethodHandle cullShadowCascade;

    private ShaderNative(SymbolLookup lookup) {
        ShaderLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        MemorySegment parseAddr = lookup.find("anvil_shader_parse_properties")
            .orElseThrow(() -> new IllegalStateException("Missing native symbol: anvil_shader_parse_properties"));
        MemorySegment preprocessAddr = lookup.find("anvil_shader_preprocess_glsl")
            .orElseThrow(() -> new IllegalStateException("Missing native symbol: anvil_shader_preprocess_glsl"));
        MemorySegment cullAddr = lookup.find("anvil_cull_shadow_cascade")
            .orElseThrow(() -> new IllegalStateException("Missing native symbol: anvil_cull_shadow_cascade"));

        this.parseProperties = linker.downcallHandle(parseAddr, ShaderLayouts.FN_SHADER_PARSE_PROPERTIES);
        this.preprocessGlsl = linker.downcallHandle(preprocessAddr, ShaderLayouts.FN_SHADER_PREPROCESS_GLSL);
        this.cullShadowCascade = linker.downcallHandle(cullAddr, ShaderLayouts.FN_CULL_SHADOW_CASCADE);
    }

    public static ShaderNative bind(SymbolLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        return new ShaderNative(lookup);
    }

    public static ShaderNative globalOrNull() {
        SymbolLookup lookup = AnvilBootstrap.symbolLookup();
        if (lookup == null) {
            return null;
        }
        ShaderNative existing = cachedInstance;
        if (existing != null && cachedLookup == lookup) {
            return existing;
        }
        synchronized (ShaderNative.class) {
            if (cachedInstance != null && cachedLookup == lookup) {
                return cachedInstance;
            }
            ShaderNative bound = new ShaderNative(lookup);
            cachedLookup = lookup;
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
