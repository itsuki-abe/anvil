package dev.itsuki.anvil.spatial.v2;

import dev.itsuki.anvil.AnvilBootstrap;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Objects;

public final class SpatialV2Native {
    private static volatile SymbolLookup cachedLookup;
    private static volatile SpatialV2Native cachedInstance;

    private final MethodHandle simdLevel;
    private final MethodHandle hardwareSimdLevel;
    private final MethodHandle setSimdOverride;
    private final MethodHandle collideAxis;
    private final MethodHandle collideMovement;

    private SpatialV2Native(SymbolLookup lookup) {
        SpatialV2Layouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.simdLevel = downcall(linker, lookup, "anvil_spatial_v2_simd_level", SpatialV2Layouts.FN_SIMD_LEVEL, true);
        this.hardwareSimdLevel = downcall(
            linker,
            lookup,
            "anvil_spatial_v2_hardware_simd_level",
            SpatialV2Layouts.FN_HARDWARE_SIMD_LEVEL,
            false
        );
        this.setSimdOverride = downcall(
            linker,
            lookup,
            "anvil_spatial_v2_set_simd_override",
            SpatialV2Layouts.FN_SET_SIMD_OVERRIDE,
            false
        );
        this.collideAxis = downcall(
            linker,
            lookup,
            "anvil_spatial_v2_collide_axis",
            SpatialV2Layouts.FN_COLLIDE_AXIS,
            true
        );
        this.collideMovement = downcall(
            linker,
            lookup,
            "anvil_spatial_v2_collide_movement",
            SpatialV2Layouts.FN_COLLIDE_MOVEMENT,
            true
        );
    }

    public static SpatialV2Native bind(SymbolLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        return new SpatialV2Native(lookup);
    }

    public static SpatialV2Native tryResolveRuntime() {
        SpatialV2Native cur = cachedInstance;
        SymbolLookup lookup = AnvilBootstrap.symbolLookup();
        if (cur != null && cachedLookup == lookup) {
            return cur;
        }
        if (lookup == null) {
            return null;
        }
        synchronized (SpatialV2Native.class) {
            SymbolLookup activeLookup = AnvilBootstrap.symbolLookup();
            if (activeLookup == null) {
                return null;
            }
            if (cachedInstance != null && cachedLookup == activeLookup) {
                return cachedInstance;
            }
            SpatialV2Native bound = new SpatialV2Native(activeLookup);
            cachedLookup = activeLookup;
            cachedInstance = bound;
            return bound;
        }
    }

    private static MethodHandle downcall(
        Linker linker,
        SymbolLookup lookup,
        String symbol,
        FunctionDescriptor descriptor,
        boolean criticalNoHeap
    ) {
        MemorySegment addr = lookup.find(symbol)
            .orElseThrow(() -> new IllegalStateException("Missing native symbol: " + symbol));
        if (criticalNoHeap) {
            return linker.downcallHandle(addr, descriptor, Linker.Option.critical(false));
        }
        return linker.downcallHandle(addr, descriptor);
    }

    public int simdLevel() {
        try {
            return (int) simdLevel.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int hardwareSimdLevel() {
        try {
            return (int) hardwareSimdLevel.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int setSimdOverrideRaw(int overrideMode) {
        try {
            return (int) setSimdOverride.invokeExact(overrideMode);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int collideAxisRaw(
        int axis,
        MemorySegment entityBoxSeg,
        double delta,
        MemorySegment batchSeg,
        MemorySegment outDeltaSeg,
        MemorySegment outStatsSeg
    ) {
        try {
            return (int) collideAxis.invokeExact(
                axis,
                entityBoxSeg,
                delta,
                batchSeg,
                outDeltaSeg,
                outStatsSeg
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int collideMovementRaw(
        MemorySegment movementSeg,
        MemorySegment entityBoxSeg,
        MemorySegment batchSeg,
        MemorySegment outMovementSeg,
        MemorySegment outStatsSeg
    ) {
        try {
            return (int) collideMovement.invokeExact(
                movementSeg,
                entityBoxSeg,
                batchSeg,
                outMovementSeg,
                outStatsSeg
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static AnvilSpatialV2StatsSnapshot readStats(MemorySegment statsSeg) {
        return new AnvilSpatialV2StatsSnapshot(
            statsSeg.get(ValueLayout.JAVA_LONG, 0L),
            statsSeg.get(ValueLayout.JAVA_LONG, 8L),
            statsSeg.get(ValueLayout.JAVA_LONG, 16L),
            statsSeg.get(ValueLayout.JAVA_LONG, 24L),
            statsSeg.get(ValueLayout.JAVA_LONG, 32L),
            statsSeg.get(ValueLayout.JAVA_LONG, 40L)
        );
    }
}
