package dev.itsuki.anvil.worldgen.pipeline;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.AnvilBootstrap;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

public final class AquiferNative {
    public record Nearest4(
        int idx1,
        int idx2,
        int idx3,
        int idx4,
        int dist1,
        int dist2,
        int dist3,
        int dist4,
        double sim12,
        double sim13,
        double sim23,
        double sim14
    ) {}

    private final MethodHandle findNearest3;
    private final MethodHandle computeBatch;

    private AquiferNative(SymbolLookup lookup) {
        AquiferLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.findNearest3 = downcall(linker, lookup, "anvil_aquifer_find_nearest3_v4", AquiferLayouts.FN_AQUIFER_FIND_NEAREST3_V4);
        this.computeBatch = downcall(linker, lookup, "anvil_aquifer_compute_batch_v4", AquiferLayouts.FN_AQUIFER_COMPUTE_BATCH_V4);
    }

    private static final class GlobalHolder {
        static final AquiferNative INSTANCE = init();

        private static AquiferNative init() {
            SymbolLookup lookup = AnvilBootstrap.symbolLookup();
            if (lookup == null) {
                return null;
            }
            try {
                return bind(lookup);
            } catch (RuntimeException | LinkageError ignored) {
                return null;
            }
        }
    }

    public static AquiferNative global() {
        return GlobalHolder.INSTANCE;
    }

    public static AquiferNative bind(SymbolLookup lookup) {
        return new AquiferNative(lookup);
    }

    private static MethodHandle downcall(Linker linker, SymbolLookup lookup, String symbol, FunctionDescriptor descriptor) {
        MemorySegment addr = lookup.find(symbol)
            .orElseThrow(() -> new UnsatisfiedLinkError("Missing native symbol: " + symbol));
        return linker.downcallHandle(addr, descriptor);
    }

    public Nearest4 findNearest4(
        int minGridX,
        int minGridY,
        int minGridZ,
        int gridSizeX,
        int gridSizeY,
        int gridSizeZ,
        long[] locationCache,
        int x,
        int y,
        int z,
        int faultMode
    ) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment gridSeg = arena.allocate(AquiferLayouts.AQUIFER_GRID_PARAMS_LAYOUT);
            gridSeg.set(ValueLayout.JAVA_INT, 0L, minGridX);
            gridSeg.set(ValueLayout.JAVA_INT, 4L, minGridY);
            gridSeg.set(ValueLayout.JAVA_INT, 8L, minGridZ);
            gridSeg.set(ValueLayout.JAVA_INT, 12L, gridSizeX);
            gridSeg.set(ValueLayout.JAVA_INT, 16L, gridSizeY);
            gridSeg.set(ValueLayout.JAVA_INT, 20L, gridSizeZ);
            gridSeg.set(ValueLayout.JAVA_INT, 24L, faultMode);
            gridSeg.set(ValueLayout.JAVA_INT, 28L, 0);

            MemorySegment cacheSeg = arena.allocateFrom(ValueLayout.JAVA_LONG, locationCache);
            MemorySegment outSeg = arena.allocate(AquiferLayouts.AQUIFER_NEAREST4_LAYOUT);
            MemorySegment statsSeg = arena.allocate(AquiferLayouts.AQUIFER_STATS_LAYOUT);

            int rc = (int) findNearest3.invokeExact(
                gridSeg,
                cacheSeg,
                locationCache.length,
                x,
                y,
                z,
                outSeg,
                statsSeg
            );
            if (rc == AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED) {
                return null;
            }
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new IllegalStateException("anvil_aquifer_find_nearest3_v4 failed with code " + rc);
            }
            return readNearest4(outSeg, 0L);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Unexpected error invoking anvil_aquifer_find_nearest3_v4", t);
        }
    }

    public Nearest4[] computeBatch(
        int minGridX,
        int minGridY,
        int minGridZ,
        int gridSizeX,
        int gridSizeY,
        int gridSizeZ,
        long[] locationCache,
        int[] xs,
        int[] ys,
        int[] zs,
        int faultMode
    ) {
        int n = xs.length;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment gridSeg = arena.allocate(AquiferLayouts.AQUIFER_GRID_PARAMS_LAYOUT);
            gridSeg.set(ValueLayout.JAVA_INT, 0L, minGridX);
            gridSeg.set(ValueLayout.JAVA_INT, 4L, minGridY);
            gridSeg.set(ValueLayout.JAVA_INT, 8L, minGridZ);
            gridSeg.set(ValueLayout.JAVA_INT, 12L, gridSizeX);
            gridSeg.set(ValueLayout.JAVA_INT, 16L, gridSizeY);
            gridSeg.set(ValueLayout.JAVA_INT, 20L, gridSizeZ);
            gridSeg.set(ValueLayout.JAVA_INT, 24L, faultMode);
            gridSeg.set(ValueLayout.JAVA_INT, 28L, 0);

            MemorySegment cacheSeg = arena.allocateFrom(ValueLayout.JAVA_LONG, locationCache);
            MemorySegment xsSeg = arena.allocateFrom(ValueLayout.JAVA_INT, xs);
            MemorySegment ysSeg = arena.allocateFrom(ValueLayout.JAVA_INT, ys);
            MemorySegment zsSeg = arena.allocateFrom(ValueLayout.JAVA_INT, zs);
            long stride = AquiferLayouts.AQUIFER_NEAREST4_LAYOUT.byteSize();
            MemorySegment outSeg = arena.allocate(stride * n, 8L);
            MemorySegment statsSeg = arena.allocate(AquiferLayouts.AQUIFER_STATS_LAYOUT);

            int rc = (int) computeBatch.invokeExact(
                gridSeg,
                cacheSeg,
                locationCache.length,
                xsSeg,
                ysSeg,
                zsSeg,
                n,
                outSeg,
                n,
                statsSeg
            );
            if (rc == AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED) {
                return null;
            }
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new IllegalStateException("anvil_aquifer_compute_batch_v4 failed with code " + rc);
            }
            Nearest4[] results = new Nearest4[n];
            for (int i = 0; i < n; i++) {
                results[i] = readNearest4(outSeg, stride * i);
            }
            return results;
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Unexpected error invoking anvil_aquifer_compute_batch_v4", t);
        }
    }

    private static Nearest4 readNearest4(MemorySegment seg, long base) {
        return new Nearest4(
            seg.get(ValueLayout.JAVA_INT, base),
            seg.get(ValueLayout.JAVA_INT, base + 4L),
            seg.get(ValueLayout.JAVA_INT, base + 8L),
            seg.get(ValueLayout.JAVA_INT, base + 12L),
            seg.get(ValueLayout.JAVA_INT, base + 16L),
            seg.get(ValueLayout.JAVA_INT, base + 20L),
            seg.get(ValueLayout.JAVA_INT, base + 24L),
            seg.get(ValueLayout.JAVA_INT, base + 28L),
            seg.get(ValueLayout.JAVA_DOUBLE, base + 32L),
            seg.get(ValueLayout.JAVA_DOUBLE, base + 40L),
            seg.get(ValueLayout.JAVA_DOUBLE, base + 48L),
            seg.get(ValueLayout.JAVA_DOUBLE, base + 56L)
        );
    }
}
