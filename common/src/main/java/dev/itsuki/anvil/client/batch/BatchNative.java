package dev.itsuki.anvil.client.batch;

import dev.itsuki.anvil.AnvilBootstrap;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Objects;

public final class BatchNative {
    private final MethodHandle packBakedQuads;
    private final MethodHandle packBakedQuadsAddr;
    private final MethodHandle computeTransparencyRgba;
    private final MethodHandle computeTransparencyRgbaAddr;
    private final MethodHandle abgrToArgbCopy;
    private final MethodHandle abgrToArgbCopyAddr;
    private final MethodHandle fillRectRgba;
    private final MethodHandle fillRectRgbaAddr;

    private BatchNative(SymbolLookup lookup) {
        BatchLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.packBakedQuads = downcall(
            linker,
            lookup,
            "anvil_batch_pack_baked_quads",
            BatchLayouts.FN_BATCH_PACK_BAKED_QUADS,
            false
        );
        this.packBakedQuadsAddr = downcall(
            linker,
            lookup,
            "anvil_batch_pack_baked_quads",
            BatchLayouts.FN_BATCH_PACK_BAKED_QUADS_ADDR,
            false
        );
        this.computeTransparencyRgba = downcall(
            linker,
            lookup,
            "anvil_image_compute_transparency_rgba",
            BatchLayouts.FN_IMAGE_COMPUTE_TRANSPARENCY_RGBA,
            false
        );
        this.computeTransparencyRgbaAddr = downcall(
            linker,
            lookup,
            "anvil_image_compute_transparency_rgba",
            BatchLayouts.FN_IMAGE_COMPUTE_TRANSPARENCY_RGBA_ADDR,
            false
        );
        this.abgrToArgbCopy = downcall(
            linker,
            lookup,
            "anvil_image_abgr_to_argb_copy",
            BatchLayouts.FN_IMAGE_ABGR_TO_ARGB_COPY,
            true
        );
        this.abgrToArgbCopyAddr = downcall(
            linker,
            lookup,
            "anvil_image_abgr_to_argb_copy",
            BatchLayouts.FN_IMAGE_ABGR_TO_ARGB_COPY_ADDR,
            true
        );
        this.fillRectRgba = downcall(
            linker,
            lookup,
            "anvil_image_fill_rect_rgba",
            BatchLayouts.FN_IMAGE_FILL_RECT_RGBA,
            false
        );
        this.fillRectRgbaAddr = downcall(
            linker,
            lookup,
            "anvil_image_fill_rect_rgba",
            BatchLayouts.FN_IMAGE_FILL_RECT_RGBA_ADDR,
            false
        );
    }

    private static final class RuntimeHolder {
        static final BatchNative INSTANCE = new BatchNative(Objects.requireNonNull(AnvilBootstrap.symbolLookup()));
        static final MethodHandle PACK_BAKED_QUADS_ADDR = INSTANCE.packBakedQuadsAddr;
        static final MethodHandle COMPUTE_TRANSPARENCY_RGBA_ADDR = INSTANCE.computeTransparencyRgbaAddr;
        static final MethodHandle ABGR_TO_ARGB_COPY_ADDR = INSTANCE.abgrToArgbCopyAddr;
        static final MethodHandle FILL_RECT_RGBA_ADDR = INSTANCE.fillRectRgbaAddr;
    }

    public static BatchNative bind(SymbolLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        return new BatchNative(lookup);
    }

    public static boolean isRuntimeAvailable() {
        return AnvilBootstrap.symbolLookup() != null;
    }

    public static BatchNative tryResolveRuntime() {
        if (AnvilBootstrap.symbolLookup() == null) {
            return null;
        }
        return RuntimeHolder.INSTANCE;
    }

    public static int runtimePackBakedQuadsAddr(
        long poseHdrAddr,
        long quadsAddr,
        int quadCount,
        long dstVertexBytesAddr,
        int dstCapBytes,
        long outStatsAddr
    ) {
        try {
            return (int) RuntimeHolder.PACK_BAKED_QUADS_ADDR.invokeExact(
                poseHdrAddr,
                quadsAddr,
                quadCount,
                dstVertexBytesAddr,
                dstCapBytes,
                outStatsAddr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static int runtimeComputeTransparencyRgbaAddr(
        long pixelsAbgrAddr,
        long pixelsByteLen,
        long cfgAddr,
        long outTransparencyMaskAddr,
        long outStatsAddr
    ) {
        try {
            return (int) RuntimeHolder.COMPUTE_TRANSPARENCY_RGBA_ADDR.invokeExact(
                pixelsAbgrAddr,
                pixelsByteLen,
                cfgAddr,
                outTransparencyMaskAddr,
                outStatsAddr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static int runtimeAbgrToArgbCopyAddr(
        long srcPixelsAbgrAddr,
        MemorySegment dstArgbIntsSeg,
        int pixelCount,
        int faultMode,
        long outStatsAddr
    ) {
        try {
            return (int) RuntimeHolder.ABGR_TO_ARGB_COPY_ADDR.invokeExact(
                srcPixelsAbgrAddr,
                dstArgbIntsSeg,
                pixelCount,
                faultMode,
                outStatsAddr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static int runtimeFillRectRgbaAddr(
        long dstPixelsAbgrAddr,
        long pixelsByteLen,
        long cfgAddr,
        long outStatsAddr
    ) {
        try {
            return (int) RuntimeHolder.FILL_RECT_RGBA_ADDR.invokeExact(
                dstPixelsAbgrAddr,
                pixelsByteLen,
                cfgAddr,
                outStatsAddr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static MethodHandle downcall(
        Linker linker,
        SymbolLookup lookup,
        String symbol,
        FunctionDescriptor descriptor,
        boolean allowHeap
    ) {
        MemorySegment addr = lookup.find(symbol)
            .orElseThrow(() -> new IllegalStateException("Missing native symbol: " + symbol));
        return linker.downcallHandle(addr, descriptor, Linker.Option.critical(allowHeap));
    }

    public int packBakedQuadsRaw(
        MemorySegment poseHdrPtr,
        MemorySegment quadsPtr,
        int quadCount,
        MemorySegment dstVertexBytesPtr,
        int dstCapBytes,
        MemorySegment outStatsPtr
    ) {
        try {
            return (int) packBakedQuads.invokeExact(
                poseHdrPtr,
                quadsPtr,
                quadCount,
                dstVertexBytesPtr,
                dstCapBytes,
                outStatsPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int packBakedQuadsAddr(
        long poseHdrAddr,
        long quadsAddr,
        int quadCount,
        long dstVertexBytesAddr,
        int dstCapBytes,
        long outStatsAddr
    ) {
        try {
            return (int) packBakedQuadsAddr.invokeExact(
                poseHdrAddr,
                quadsAddr,
                quadCount,
                dstVertexBytesAddr,
                dstCapBytes,
                outStatsAddr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int computeTransparencyRgbaRaw(
        MemorySegment pixelsAbgrPtr,
        long pixelsByteLen,
        MemorySegment cfgPtr,
        MemorySegment outTransparencyMaskPtr,
        MemorySegment outStatsPtr
    ) {
        try {
            return (int) computeTransparencyRgba.invokeExact(
                pixelsAbgrPtr,
                pixelsByteLen,
                cfgPtr,
                outTransparencyMaskPtr,
                outStatsPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int computeTransparencyRgbaAddr(
        long pixelsAbgrAddr,
        long pixelsByteLen,
        long cfgAddr,
        long outTransparencyMaskAddr,
        long outStatsAddr
    ) {
        try {
            return (int) computeTransparencyRgbaAddr.invokeExact(
                pixelsAbgrAddr,
                pixelsByteLen,
                cfgAddr,
                outTransparencyMaskAddr,
                outStatsAddr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int abgrToArgbCopyRaw(
        MemorySegment srcPixelsAbgrPtr,
        MemorySegment dstArgbIntsPtr,
        int pixelCount,
        int faultMode,
        MemorySegment outStatsPtr
    ) {
        try {
            return (int) abgrToArgbCopy.invokeExact(
                srcPixelsAbgrPtr,
                dstArgbIntsPtr,
                pixelCount,
                faultMode,
                outStatsPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int abgrToArgbCopyAddr(
        long srcPixelsAbgrAddr,
        MemorySegment dstArgbIntsSeg,
        int pixelCount,
        int faultMode,
        long outStatsAddr
    ) {
        try {
            return (int) abgrToArgbCopyAddr.invokeExact(
                srcPixelsAbgrAddr,
                dstArgbIntsSeg,
                pixelCount,
                faultMode,
                outStatsAddr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int fillRectRgbaRaw(
        MemorySegment dstPixelsAbgrPtr,
        long pixelsByteLen,
        MemorySegment cfgPtr,
        MemorySegment outStatsPtr
    ) {
        try {
            return (int) fillRectRgba.invokeExact(
                dstPixelsAbgrPtr,
                pixelsByteLen,
                cfgPtr,
                outStatsPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int fillRectRgbaAddr(
        long dstPixelsAbgrAddr,
        long pixelsByteLen,
        long cfgAddr,
        long outStatsAddr
    ) {
        try {
            return (int) fillRectRgbaAddr.invokeExact(
                dstPixelsAbgrAddr,
                pixelsByteLen,
                cfgAddr,
                outStatsAddr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static BatchStatsSnapshot readStats(MemorySegment statsSegment) {
        return new BatchStatsSnapshot(
            statsSegment.get(ValueLayout.JAVA_LONG, 0L),
            statsSegment.get(ValueLayout.JAVA_LONG, 8L),
            statsSegment.get(ValueLayout.JAVA_LONG, 16L),
            statsSegment.get(ValueLayout.JAVA_LONG, 24L)
        );
    }
}
