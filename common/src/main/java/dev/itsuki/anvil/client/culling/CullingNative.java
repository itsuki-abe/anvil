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
    private static final AtomicInteger ACTIVE_OCCLUSION_FAULT_MODE = new AtomicInteger(CullingLayouts.ANVIL_OCCLUSION_FAULT_NONE);

    private static final LongAdder ACC_BATCHES = new LongAdder();
    private static final LongAdder ACC_CANDIDATES = new LongAdder();
    private static final LongAdder ACC_FRUSTUM_PASSED = new LongAdder();
    private static final LongAdder ACC_OCCLUSION_CULLED = new LongAdder();
    private static final LongAdder ACC_DDA_RAYS = new LongAdder();
    private static final LongAdder ACC_SIMD_VECTORS = new LongAdder();

    private static final LongAdder ACC_GRAPH_TRAVERSALS = new LongAdder();
    private static final LongAdder ACC_GRAPH_BFS_NODES = new LongAdder();
    private static final LongAdder ACC_GRAPH_OCTREE_BRANCHES = new LongAdder();
    private static final LongAdder ACC_GRAPH_VISIBLE_SECTIONS = new LongAdder();
    private static final LongAdder ACC_GRAPH_NEARBY_SECTIONS = new LongAdder();

    private static final ThreadLocal<long[]> STATS_SCRATCH = ThreadLocal.withInitial(() -> new long[5]);

    private final MethodHandle abiVersion;
    private final MethodHandle cullAabbs;
    private final MethodHandle sectionGraphScratchBytes;
    private final MethodHandle traverseSectionGraph;

    private static final class RuntimeHolder {
        static final SymbolLookup LOOKUP = AnvilBootstrap.symbolLookup();
        static final CullingNative INSTANCE = LOOKUP != null ? bind(LOOKUP) : null;
        static final MethodHandle MH_CULL = INSTANCE != null ? INSTANCE.cullAabbs : null;
        static final MethodHandle MH_SECTION_SCRATCH_BYTES = INSTANCE != null ? INSTANCE.sectionGraphScratchBytes : null;
        static final MethodHandle MH_TRAVERSE_SECTION_GRAPH = INSTANCE != null ? INSTANCE.traverseSectionGraph : null;
    }

    private static volatile SymbolLookup fallbackLookup;
    private static volatile CullingNative fallbackInstance;

    private CullingNative(SymbolLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        CullingLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.abiVersion = linker.downcallHandle(
            lookup.find("anvil_abi_version").orElseThrow(() -> new IllegalStateException("Missing culling native symbol: anvil_abi_version")),
            AnvilLayouts.FN_ABI_VERSION
        );
        this.cullAabbs = downcallCritical(
            linker,
            lookup,
            "anvil_cull_aabbs_frustum_occlusion",
            CullingLayouts.FN_CULL_AABBS_FRUSTUM_OCCLUSION
        );
        this.sectionGraphScratchBytes = downcallCritical(
            linker,
            lookup,
            "anvil_section_graph_scratch_bytes",
            CullingLayouts.FN_SECTION_GRAPH_SCRATCH_BYTES
        );
        this.traverseSectionGraph = downcallCritical(
            linker,
            lookup,
            "anvil_traverse_section_graph",
            CullingLayouts.FN_TRAVERSE_SECTION_GRAPH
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

    private static CullingNative resolveFallback(SymbolLookup live) {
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
        return inst;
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
            rc = resolveFallback(live).cullAabbsRaw(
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

    static int invokeRuntimeSectionGraphScratchBytes(int totalSections) {
        SymbolLookup live = AnvilBootstrap.symbolLookup();
        if (live == null) {
            return Math.min(Integer.MAX_VALUE, Math.max(8192, totalSections * 128 + 8192));
        }
        if (live == RuntimeHolder.LOOKUP && RuntimeHolder.MH_SECTION_SCRATCH_BYTES != null) {
            try {
                return (int) RuntimeHolder.MH_SECTION_SCRATCH_BYTES.invokeExact(totalSections);
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        return resolveFallback(live).sectionGraphScratchBytesRaw(totalSections);
    }

    static int invokeRuntimeTraverseSectionGraph(
        MemorySegment cfg,
        MemorySegment sectionStates,
        int totalSections,
        MemorySegment scratchBuf,
        int scratchCapBytes,
        MemorySegment outVisibleIndices,
        MemorySegment outNearbyIndices,
        MemorySegment outWaitingChunkIndices,
        MemorySegment outEmptyUncompiledIndices,
        int outCap,
        MemorySegment outCounts4,
        MemorySegment outStats
    ) {
        SymbolLookup live = AnvilBootstrap.symbolLookup();
        if (live == null) {
            return AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED;
        }
        int rc;
        if (live == RuntimeHolder.LOOKUP && RuntimeHolder.MH_TRAVERSE_SECTION_GRAPH != null) {
            try {
                rc = (int) RuntimeHolder.MH_TRAVERSE_SECTION_GRAPH.invokeExact(
                    cfg,
                    sectionStates,
                    totalSections,
                    scratchBuf,
                    scratchCapBytes,
                    outVisibleIndices,
                    outNearbyIndices,
                    outWaitingChunkIndices,
                    outEmptyUncompiledIndices,
                    outCap,
                    outCounts4,
                    outStats
                );
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        } else {
            rc = resolveFallback(live).traverseSectionGraphRaw(
                cfg,
                sectionStates,
                totalSections,
                scratchBuf,
                scratchCapBytes,
                outVisibleIndices,
                outNearbyIndices,
                outWaitingChunkIndices,
                outEmptyUncompiledIndices,
                outCap,
                outCounts4,
                outStats
            );
        }
        if (rc == AnvilLayouts.ANVIL_OK && outStats != null && !MemorySegment.NULL.equals(outStats)) {
            recordSectionGraphStats(outStats);
        }
        return rc;
    }

    private static MethodHandle downcallCritical(
        Linker linker,
        SymbolLookup lookup,
        String symbol,
        FunctionDescriptor descriptor
    ) {
        MemorySegment addr = lookup.find(symbol)
            .orElseThrow(() -> new IllegalStateException("Missing culling native symbol: " + symbol));
        return linker.downcallHandle(addr, descriptor, Linker.Option.critical(false));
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

    int sectionGraphScratchBytesRaw(int totalSections) {
        try {
            return (int) sectionGraphScratchBytes.invokeExact(totalSections);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    int traverseSectionGraphRaw(
        MemorySegment cfg,
        MemorySegment sectionStates,
        int totalSections,
        MemorySegment scratchBuf,
        int scratchCapBytes,
        MemorySegment outVisibleIndices,
        MemorySegment outNearbyIndices,
        MemorySegment outWaitingChunkIndices,
        MemorySegment outEmptyUncompiledIndices,
        int outCap,
        MemorySegment outCounts4,
        MemorySegment outStats
    ) {
        try {
            return (int) traverseSectionGraph.invokeExact(
                cfg,
                sectionStates,
                totalSections,
                scratchBuf,
                scratchCapBytes,
                outVisibleIndices,
                outNearbyIndices,
                outWaitingChunkIndices,
                outEmptyUncompiledIndices,
                outCap,
                outCounts4,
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

    static SectionGraphStatsSnapshot readSectionGraphStats(MemorySegment statsSegment) {
        return new SectionGraphStatsSnapshot(
            statsSegment.get(ValueLayout.JAVA_LONG, 0L),
            statsSegment.get(ValueLayout.JAVA_LONG, 8L),
            statsSegment.get(ValueLayout.JAVA_LONG, 16L),
            statsSegment.get(ValueLayout.JAVA_LONG, 24L),
            statsSegment.get(ValueLayout.JAVA_LONG, 32L)
        );
    }

    private static void recordStats(MemorySegment statsSegment) {
        long[] buf = STATS_SCRATCH.get();
        MemorySegment.copy(statsSegment, ValueLayout.JAVA_LONG, 0L, buf, 0, 5);
        ACC_BATCHES.increment();
        ACC_CANDIDATES.add(buf[0]);
        ACC_FRUSTUM_PASSED.add(buf[1]);
        ACC_OCCLUSION_CULLED.add(buf[2]);
        ACC_DDA_RAYS.add(buf[3]);
        ACC_SIMD_VECTORS.add(buf[4]);
    }

    private static void recordSectionGraphStats(MemorySegment statsSegment) {
        long[] buf = STATS_SCRATCH.get();
        MemorySegment.copy(statsSegment, ValueLayout.JAVA_LONG, 0L, buf, 0, 5);
        ACC_GRAPH_TRAVERSALS.add(buf[0]);
        ACC_GRAPH_BFS_NODES.add(buf[1]);
        ACC_GRAPH_OCTREE_BRANCHES.add(buf[2]);
        ACC_GRAPH_VISIBLE_SECTIONS.add(buf[3]);
        ACC_GRAPH_NEARBY_SECTIONS.add(buf[4]);
    }

    public static void resetAccumulatedStats() {
        ACC_BATCHES.reset();
        ACC_CANDIDATES.reset();
        ACC_FRUSTUM_PASSED.reset();
        ACC_OCCLUSION_CULLED.reset();
        ACC_DDA_RAYS.reset();
        ACC_SIMD_VECTORS.reset();
    }

    public static void resetAccumulatedSectionGraphStats() {
        ACC_GRAPH_TRAVERSALS.reset();
        ACC_GRAPH_BFS_NODES.reset();
        ACC_GRAPH_OCTREE_BRANCHES.reset();
        ACC_GRAPH_VISIBLE_SECTIONS.reset();
        ACC_GRAPH_NEARBY_SECTIONS.reset();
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

    public static SectionGraphStatsSnapshot snapshotAccumulatedSectionGraphStats() {
        return new SectionGraphStatsSnapshot(
            ACC_GRAPH_TRAVERSALS.sum(),
            ACC_GRAPH_BFS_NODES.sum(),
            ACC_GRAPH_OCTREE_BRANCHES.sum(),
            ACC_GRAPH_VISIBLE_SECTIONS.sum(),
            ACC_GRAPH_NEARBY_SECTIONS.sum()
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

    static int occlusionFaultMode() {
        return ACTIVE_OCCLUSION_FAULT_MODE.get();
    }

    public static void setOcclusionFaultMode(int mode) {
        if (mode < CullingLayouts.ANVIL_OCCLUSION_FAULT_NONE || mode > CullingLayouts.ANVIL_OCCLUSION_FAULT_DISABLE_SMART_CULL) {
            throw new IllegalArgumentException("Invalid occlusion fault mode: " + mode);
        }
        ACTIVE_OCCLUSION_FAULT_MODE.set(mode);
    }
}
