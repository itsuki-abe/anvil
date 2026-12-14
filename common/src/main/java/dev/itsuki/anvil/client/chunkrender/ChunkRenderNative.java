package dev.itsuki.anvil.client.chunkrender;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.util.Objects;

public final class ChunkRenderNative {
    private final MethodHandle abiVersion;
    private final MethodHandle visgraphResolve;
    private final MethodHandle decodePulledQuadCentroids;
    private final MethodHandle sortTranslucentQuads;
    private final MethodHandle meshCompileSectionQuads;

    private static final class RuntimeHolder {
        static final SymbolLookup LOOKUP = AnvilBootstrap.symbolLookup();
        static final ChunkRenderNative INSTANCE = LOOKUP != null ? bind(LOOKUP) : null;
        static final MethodHandle MH_VISGRAPH = INSTANCE != null ? INSTANCE.visgraphResolve : null;
        static final MethodHandle MH_DECODE = INSTANCE != null ? INSTANCE.decodePulledQuadCentroids : null;
        static final MethodHandle MH_SORT = INSTANCE != null ? INSTANCE.sortTranslucentQuads : null;
        static final MethodHandle MH_MESH_COMPILE = INSTANCE != null ? INSTANCE.meshCompileSectionQuads : null;
    }

    private static volatile SymbolLookup fallbackLookup;
    private static volatile ChunkRenderNative fallbackInstance;

    private ChunkRenderNative(SymbolLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        ChunkRenderLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.abiVersion = linker.downcallHandle(lookup.find("anvil_abi_version").orElseThrow(), AnvilLayouts.FN_ABI_VERSION);
        this.visgraphResolve = downcall(
            linker,
            lookup,
            "anvil_visgraph_resolve",
            ChunkRenderLayouts.FN_VISGRAPH_RESOLVE
        );
        this.decodePulledQuadCentroids = downcall(
            linker,
            lookup,
            "anvil_decode_pulled_quad_centroids",
            ChunkRenderLayouts.FN_DECODE_PULLED_QUAD_CENTROIDS
        );
        this.sortTranslucentQuads = downcall(
            linker,
            lookup,
            "anvil_sort_translucent_quads",
            ChunkRenderLayouts.FN_SORT_TRANSLUCENT_QUADS
        );
        this.meshCompileSectionQuads = downcall(
            linker,
            lookup,
            "anvil_mesh_compile_section_quads",
            ChunkRenderLayouts.FN_MESH_COMPILE_SECTION_QUADS
        );
    }

    public static ChunkRenderNative bind(SymbolLookup lookup) {
        ChunkRenderNative bound = new ChunkRenderNative(lookup);
        int version = bound.abiVersion();
        if (version != AnvilLayouts.ANVIL_ABI_VERSION) {
            throw new IllegalStateException(
                "Anvil chunkrender ABI mismatch: expected " + AnvilLayouts.ANVIL_ABI_VERSION + " but got " + version
            );
        }
        return bound;
    }

    private static ChunkRenderNative resolveFallback(SymbolLookup live) {
        ChunkRenderNative inst = fallbackInstance;
        if (inst == null || fallbackLookup != live) {
            synchronized (ChunkRenderNative.class) {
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

    public static int invokeRuntimeVisgraphResolve(
        MemorySegment opaqueWords64,
        MemorySegment cfg,
        MemorySegment outVisibilityMask,
        MemorySegment outStats
    ) {
        SymbolLookup live = AnvilBootstrap.symbolLookup();
        if (live == null) {
            return AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED;
        }
        if (live == RuntimeHolder.LOOKUP && RuntimeHolder.MH_VISGRAPH != null) {
            try {
                return (int) RuntimeHolder.MH_VISGRAPH.invokeExact(
                    opaqueWords64,
                    cfg,
                    outVisibilityMask,
                    outStats
                );
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        return resolveFallback(live).visgraphResolveRaw(opaqueWords64, cfg, outVisibilityMask, outStats);
    }

    public static int invokeRuntimeDecodePulledQuadCentroids(
        MemorySegment sectionBufPtr,
        int sectionBufLen,
        int quadCount,
        int faceStrideBytes,
        int bakedQuadStrideBytes,
        MemorySegment outCentroidsF32Bits
    ) {
        SymbolLookup live = AnvilBootstrap.symbolLookup();
        if (live == null) {
            return AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED;
        }
        if (live == RuntimeHolder.LOOKUP && RuntimeHolder.MH_DECODE != null) {
            try {
                return (int) RuntimeHolder.MH_DECODE.invokeExact(
                    sectionBufPtr,
                    sectionBufLen,
                    quadCount,
                    faceStrideBytes,
                    bakedQuadStrideBytes,
                    outCentroidsF32Bits
                );
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        return resolveFallback(live).decodePulledQuadCentroidsRaw(
            sectionBufPtr,
            sectionBufLen,
            quadCount,
            faceStrideBytes,
            bakedQuadStrideBytes,
            outCentroidsF32Bits
        );
    }

    public static int invokeRuntimeSortTranslucentQuads(
        MemorySegment centroidsF32Bits,
        MemorySegment cfg,
        MemorySegment scratchKeysU64,
        int scratchCapU64,
        MemorySegment outIndexBytes,
        int outIndexCapBytes,
        MemorySegment outStats
    ) {
        SymbolLookup live = AnvilBootstrap.symbolLookup();
        if (live == null) {
            return AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED;
        }
        if (live == RuntimeHolder.LOOKUP && RuntimeHolder.MH_SORT != null) {
            try {
                return (int) RuntimeHolder.MH_SORT.invokeExact(
                    centroidsF32Bits,
                    cfg,
                    scratchKeysU64,
                    scratchCapU64,
                    outIndexBytes,
                    outIndexCapBytes,
                    outStats
                );
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        return resolveFallback(live).sortTranslucentQuadsRaw(
            centroidsF32Bits,
            cfg,
            scratchKeysU64,
            scratchCapU64,
            outIndexBytes,
            outIndexCapBytes,
            outStats
        );
    }

    public static int invokeRuntimeMeshCompileSectionQuads(
        MemorySegment voxelFlags8000,
        MemorySegment voxelShadeF32Bits8000,
        MemorySegment voxelLightU328000,
        MemorySegment quadsIn,
        MemorySegment cfg,
        MemorySegment outFaceBufSolid,
        MemorySegment outFaceBufCutout,
        MemorySegment outFaceBufTranslucent,
        MemorySegment outUniqueQuadSlotsSolid,
        MemorySegment outUniqueQuadSlotsCutout,
        MemorySegment outUniqueQuadSlotsTranslucent,
        MemorySegment scratchDedupTable3x,
        int dedupStride,
        MemorySegment outEmittedFaces3,
        MemorySegment outUniqueCounts3,
        MemorySegment outStats
    ) {
        SymbolLookup live = AnvilBootstrap.symbolLookup();
        if (live == null) {
            return AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED;
        }
        if (live == RuntimeHolder.LOOKUP && RuntimeHolder.MH_MESH_COMPILE != null) {
            try {
                return (int) RuntimeHolder.MH_MESH_COMPILE.invokeExact(
                    voxelFlags8000,
                    voxelShadeF32Bits8000,
                    voxelLightU328000,
                    quadsIn,
                    cfg,
                    outFaceBufSolid,
                    outFaceBufCutout,
                    outFaceBufTranslucent,
                    outUniqueQuadSlotsSolid,
                    outUniqueQuadSlotsCutout,
                    outUniqueQuadSlotsTranslucent,
                    scratchDedupTable3x,
                    dedupStride,
                    outEmittedFaces3,
                    outUniqueCounts3,
                    outStats
                );
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        return resolveFallback(live).meshCompileSectionQuadsRaw(
            voxelFlags8000,
            voxelShadeF32Bits8000,
            voxelLightU328000,
            quadsIn,
            cfg,
            outFaceBufSolid,
            outFaceBufCutout,
            outFaceBufTranslucent,
            outUniqueQuadSlotsSolid,
            outUniqueQuadSlotsCutout,
            outUniqueQuadSlotsTranslucent,
            scratchDedupTable3x,
            dedupStride,
            outEmittedFaces3,
            outUniqueCounts3,
            outStats
        );
    }

    private static MethodHandle downcall(
        Linker linker,
        SymbolLookup lookup,
        String symbol,
        FunctionDescriptor descriptor
    ) {
        MemorySegment addr = lookup.find(symbol)
            .orElseThrow(() -> new IllegalStateException("Missing chunkrender native symbol: " + symbol));
        return linker.downcallHandle(addr, descriptor, Linker.Option.critical(false));
    }

    public int abiVersion() {
        try {
            return (int) abiVersion.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int visgraphResolveRaw(
        MemorySegment opaqueWords64,
        MemorySegment cfg,
        MemorySegment outVisibilityMask,
        MemorySegment outStats
    ) {
        try {
            return (int) visgraphResolve.invokeExact(
                opaqueWords64,
                cfg,
                outVisibilityMask,
                outStats
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int decodePulledQuadCentroidsRaw(
        MemorySegment sectionBufPtr,
        int sectionBufLen,
        int quadCount,
        int faceStrideBytes,
        int bakedQuadStrideBytes,
        MemorySegment outCentroidsF32Bits
    ) {
        try {
            return (int) decodePulledQuadCentroids.invokeExact(
                sectionBufPtr,
                sectionBufLen,
                quadCount,
                faceStrideBytes,
                bakedQuadStrideBytes,
                outCentroidsF32Bits
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int sortTranslucentQuadsRaw(
        MemorySegment centroidsF32Bits,
        MemorySegment cfg,
        MemorySegment scratchKeysU64,
        int scratchCapU64,
        MemorySegment outIndexBytes,
        int outIndexCapBytes,
        MemorySegment outStats
    ) {
        try {
            return (int) sortTranslucentQuads.invokeExact(
                centroidsF32Bits,
                cfg,
                scratchKeysU64,
                scratchCapU64,
                outIndexBytes,
                outIndexCapBytes,
                outStats
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int meshCompileSectionQuadsRaw(
        MemorySegment voxelFlags8000,
        MemorySegment voxelShadeF32Bits8000,
        MemorySegment voxelLightU328000,
        MemorySegment quadsIn,
        MemorySegment cfg,
        MemorySegment outFaceBufSolid,
        MemorySegment outFaceBufCutout,
        MemorySegment outFaceBufTranslucent,
        MemorySegment outUniqueQuadSlotsSolid,
        MemorySegment outUniqueQuadSlotsCutout,
        MemorySegment outUniqueQuadSlotsTranslucent,
        MemorySegment scratchDedupTable3x,
        int dedupStride,
        MemorySegment outEmittedFaces3,
        MemorySegment outUniqueCounts3,
        MemorySegment outStats
    ) {
        try {
            return (int) meshCompileSectionQuads.invokeExact(
                voxelFlags8000,
                voxelShadeF32Bits8000,
                voxelLightU328000,
                quadsIn,
                cfg,
                outFaceBufSolid,
                outFaceBufCutout,
                outFaceBufTranslucent,
                outUniqueQuadSlotsSolid,
                outUniqueQuadSlotsCutout,
                outUniqueQuadSlotsTranslucent,
                scratchDedupTable3x,
                dedupStride,
                outEmittedFaces3,
                outUniqueCounts3,
                outStats
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }
}
