package dev.itsuki.anvil.client.culling;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

public final class CullingNative {
    private static final AtomicInteger ACTIVE_FAULT_MODE = new AtomicInteger(CullingLayouts.ANVIL_CULL_FAULT_NONE);
    private static final LongAdder ACC_BATCHES = new LongAdder();
    private static final LongAdder ACC_CANDIDATES = new LongAdder();
    private static final LongAdder ACC_FRUSTUM_PASSED = new LongAdder();
    private static final LongAdder ACC_OCCLUSION_CULLED = new LongAdder();
    private static final LongAdder ACC_DDA_RAYS = new LongAdder();
    private static final LongAdder ACC_SIMD_VECTORS = new LongAdder();
    private static final ThreadLocal<long[]> STATS_SCRATCH = ThreadLocal.withInitial(() -> new long[5]);

    private final MethodHandle abiVersion;
    private final MethodHandle cullAabbs;

    private static final class RuntimeHolder {
        static final SymbolLookup LOOKUP = AnvilBootstrap.symbolLookup();
        static final CullingNative INSTANCE = LOOKUP != null ? bind(LOOKUP) : null;
        static final MethodHandle MH_CULL = INSTANCE != null ? INSTANCE.cullAabbs : null;
    }

    private static volatile SymbolLookup fallbackLookup;
    private static volatile CullingNative fallbackInstance;

    private CullingNative(SymbolLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        CullingLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.abiVersion = downcall(linker, lookup, "anvil_abi_version", AnvilLayouts.FN_ABI_VERSION);
        this.cullAabbs = downcall(
            linker,
            lookup,
            "anvil_cull_aabbs_frustum_occlusion",
            CullingLayouts.FN_CULL_AABBS_FRUSTUM_OCCLUSION
        );
    }

    public static CullingNative bind(SymbolLookup lookup) {
        CullingNative bound = new CullingNative(lookup);
        int version = bound.abiVersion();
        if (version != AnvilLayouts.ANVIL_ABI_VERSION) {
            throw new IllegalStateException(
                "Anvil ABI mismatch: expected " + AnvilLayouts.ANVIL_ABI_VERSION + " but native reported " + version
            );
        }
        return bound;
    }

    public static int invokeRuntimeCullAabbs(
        MemorySegment params,
        MemorySegment minX,
        MemorySegment minY,
        MemorySegment minZ,
        MemorySegment maxX,
        MemorySegment maxY,
        MemorySegment maxZ,
        int count,
        MemorySegment sortedSections,
        int sectionCount,
        MemorySegment outVisibleFlags,
        MemorySegment outStats
    ) {
        SymbolLookup live = AnvilBootstrap.symbolLookup();
        if (live == null) {
            return AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED;
        }
        int rc;
        if (live == RuntimeHolder.LOOKUP && RuntimeHolder.MH_CULL != null) {
            try {
                rc = (int) RuntimeHolder.MH_CULL.invokeExact(
                    params,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ,
                    count,
                    sortedSections,
                    sectionCount,
                    outVisibleFlags,
                    outStats
                );
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        } else {
            CullingNative inst = fallbackInstance;
            if (inst == null || fallbackLookup != live) {
                synchronized (CullingNative.class) {
                    inst = fallbackInstance;
                    if (inst == null || fallbackLookup != live) {
                        inst = bind(live);
                        fallbackLookup = live;
                        fallbackInstance = inst;
                    }
                }
            }
            rc = inst.cullAabbsRaw(
                params,
                minX,
                minY,
                minZ,
                maxX,
                maxY,
                maxZ,
                count,
                sortedSections,
                sectionCount,
                outVisibleFlags,
                outStats
            );
        }
        if (rc == AnvilLayouts.ANVIL_OK && outStats != null && !MemorySegment.NULL.equals(outStats)) {
            recordStats(outStats);
        }
        return rc;
    }

    private static MethodHandle downcall(
        Linker linker,
        SymbolLookup lookup,
        String symbol,
        FunctionDescriptor descriptor
    ) {
        MemorySegment addr = lookup.find(symbol)
            .orElseThrow(() -> new IllegalStateException("Missing culling native symbol: " + symbol));
        return linker.downcallHandle(addr, descriptor);
    }

    public int abiVersion() {
        try {
            return (int) abiVersion.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int cullAabbsRaw(
        MemorySegment params,
        MemorySegment minX,
        MemorySegment minY,
        MemorySegment minZ,
        MemorySegment maxX,
        MemorySegment maxY,
        MemorySegment maxZ,
        int count,
        MemorySegment sortedSections,
        int sectionCount,
        MemorySegment outVisibleFlags,
        MemorySegment outStats
    ) {
        try {
            return (int) cullAabbs.invokeExact(
                params,
                minX,
                minY,
                minZ,
                maxX,
                maxY,
                maxZ,
                count,
                sortedSections,
                sectionCount,
                outVisibleFlags,
                outStats
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static CullingStatsSnapshot readStats(MemorySegment statsSegment) {
        return new CullingStatsSnapshot(
            1L,
            statsSegment.get(ValueLayout.JAVA_LONG, 0L),
            statsSegment.get(ValueLayout.JAVA_LONG, 8L),
            statsSegment.get(ValueLayout.JAVA_LONG, 16L),
            statsSegment.get(ValueLayout.JAVA_LONG, 24L),
            statsSegment.get(ValueLayout.JAVA_LONG, 32L)
        );
    }

    public static void recordStats(MemorySegment statsSegment) {
        long[] buf = STATS_SCRATCH.get();
        MemorySegment.copy(statsSegment, ValueLayout.JAVA_LONG, 0L, buf, 0, 5);
        ACC_BATCHES.increment();
        ACC_CANDIDATES.add(buf[0]);
        ACC_FRUSTUM_PASSED.add(buf[1]);
        ACC_OCCLUSION_CULLED.add(buf[2]);
        ACC_DDA_RAYS.add(buf[3]);
        ACC_SIMD_VECTORS.add(buf[4]);
    }

    public static void resetAccumulatedStats() {
        ACC_BATCHES.reset();
        ACC_CANDIDATES.reset();
        ACC_FRUSTUM_PASSED.reset();
        ACC_OCCLUSION_CULLED.reset();
        ACC_DDA_RAYS.reset();
        ACC_SIMD_VECTORS.reset();
    }

    public static CullingStatsSnapshot snapshotAccumulatedStats() {
        return new CullingStatsSnapshot(
            ACC_BATCHES.sum(),
            ACC_CANDIDATES.sum(),
            ACC_FRUSTUM_PASSED.sum(),
            ACC_OCCLUSION_CULLED.sum(),
            ACC_DDA_RAYS.sum(),
            ACC_SIMD_VECTORS.sum()
        );
    }

    public static int faultMode() {
        return ACTIVE_FAULT_MODE.get();
    }

    public static void setFaultMode(int mode) {
        if (mode < CullingLayouts.ANVIL_CULL_FAULT_NONE || mode > CullingLayouts.ANVIL_CULL_FAULT_FORCE_OCCLUDED) {
            throw new IllegalArgumentException("Invalid culling fault mode: " + mode);
        }
        ACTIVE_FAULT_MODE.set(mode);
    }
}
