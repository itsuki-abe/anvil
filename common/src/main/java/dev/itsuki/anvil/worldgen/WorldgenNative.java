package dev.itsuki.anvil.worldgen;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Objects;

public final class WorldgenNative {
    private final MethodHandle abiVersion;
    private final MethodHandle perlinAddToVolume;
    private final MethodHandle smearedPerlinAddToVolume;

    private static final class RuntimeHolder {
        static final SymbolLookup LOOKUP = AnvilBootstrap.symbolLookup();
        static final WorldgenNative INSTANCE = LOOKUP != null ? bind(LOOKUP) : null;
        static final MethodHandle MH_PERLIN = INSTANCE != null ? INSTANCE.perlinAddToVolume : null;
        static final MethodHandle MH_SMEARED_PERLIN = INSTANCE != null ? INSTANCE.smearedPerlinAddToVolume : null;
    }

    private static volatile SymbolLookup fallbackLookup;
    private static volatile WorldgenNative fallbackInstance;

    private WorldgenNative(SymbolLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        WorldgenLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.abiVersion = downcall(linker, lookup, "anvil_abi_version", AnvilLayouts.FN_ABI_VERSION);
        this.perlinAddToVolume = downcall(
            linker,
            lookup,
            "anvil_worldgen_perlin_add_to_volume",
            WorldgenLayouts.FN_PERLIN_ADD_TO_VOLUME
        );
        this.smearedPerlinAddToVolume = downcall(
            linker,
            lookup,
            "anvil_worldgen_smeared_perlin_add_to_volume",
            WorldgenLayouts.FN_SMEARED_PERLIN_ADD_TO_VOLUME
        );
    }

    public static WorldgenNative bind(SymbolLookup lookup) {
        WorldgenNative bound = new WorldgenNative(lookup);
        int version = bound.abiVersion();
        if (version != AnvilLayouts.ANVIL_ABI_VERSION) {
            throw new IllegalStateException(
                "Anvil worldgen ABI mismatch: expected " + AnvilLayouts.ANVIL_ABI_VERSION + " but got " + version
            );
        }
        return bound;
    }

    public static int invokeRuntimePerlinAddToVolume(
        MemorySegment perms256,
        MemorySegment params,
        MemorySegment inoutValuesBits,
        int valuesLen,
        MemorySegment outStats
    ) {
        SymbolLookup live = AnvilBootstrap.symbolLookup();
        if (live == null) {
            return AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED;
        }
        if (live == RuntimeHolder.LOOKUP && RuntimeHolder.MH_PERLIN != null) {
            try {
                return (int) RuntimeHolder.MH_PERLIN.invokeExact(
                    perms256,
                    params,
                    inoutValuesBits,
                    valuesLen,
                    outStats
                );
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        return resolveFallbackInstance(live).perlinAddToVolumeRaw(perms256, params, inoutValuesBits, valuesLen, outStats);
    }

    public static int invokeRuntimeSmearedPerlinAddToVolume(
        MemorySegment perms256,
        MemorySegment params,
        MemorySegment inoutValuesBits,
        int valuesLen,
        MemorySegment outStats
    ) {
        SymbolLookup live = AnvilBootstrap.symbolLookup();
        if (live == null) {
            return AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED;
        }
        if (live == RuntimeHolder.LOOKUP && RuntimeHolder.MH_SMEARED_PERLIN != null) {
            try {
                return (int) RuntimeHolder.MH_SMEARED_PERLIN.invokeExact(
                    perms256,
                    params,
                    inoutValuesBits,
                    valuesLen,
                    outStats
                );
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        return resolveFallbackInstance(live).smearedPerlinAddToVolumeRaw(perms256, params, inoutValuesBits, valuesLen, outStats);
    }

    private static WorldgenNative resolveFallbackInstance(SymbolLookup live) {
        WorldgenNative inst = fallbackInstance;
        if (inst == null || fallbackLookup != live) {
            synchronized (WorldgenNative.class) {
                inst = fallbackInstance;
                if (inst == null || fallbackLookup != live) {
                    inst = bind(live);
                    fallbackLookup = live;
                    fallbackInstance = inst;
                }
            }
        }
        return inst;
    }

    private static MethodHandle downcall(
        Linker linker,
        SymbolLookup lookup,
        String symbol,
        FunctionDescriptor descriptor
    ) {
        MemorySegment addr = lookup.find(symbol)
            .orElseThrow(() -> new IllegalStateException("Missing worldgen native symbol: " + symbol));
        return linker.downcallHandle(addr, descriptor);
    }

    public int abiVersion() {
        try {
            return (int) abiVersion.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int perlinAddToVolumeRaw(
        MemorySegment perms256,
        MemorySegment params,
        MemorySegment inoutValuesBits,
        int valuesLen,
        MemorySegment outStats
    ) {
        try {
            return (int) perlinAddToVolume.invokeExact(
                perms256,
                params,
                inoutValuesBits,
                valuesLen,
                outStats
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int smearedPerlinAddToVolumeRaw(
        MemorySegment perms256,
        MemorySegment params,
        MemorySegment inoutValuesBits,
        int valuesLen,
        MemorySegment outStats
    ) {
        try {
            return (int) smearedPerlinAddToVolume.invokeExact(
                perms256,
                params,
                inoutValuesBits,
                valuesLen,
                outStats
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static WorldgenStatsSnapshot readStats(MemorySegment statsSegment) {
        return new WorldgenStatsSnapshot(
            statsSegment.get(ValueLayout.JAVA_LONG, 0L),
            statsSegment.get(ValueLayout.JAVA_LONG, 8L),
            statsSegment.get(ValueLayout.JAVA_LONG, 16L),
            statsSegment.get(ValueLayout.JAVA_LONG, 24L)
        );
    }
}
