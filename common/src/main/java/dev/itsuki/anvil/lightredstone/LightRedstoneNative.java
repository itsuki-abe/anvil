package dev.itsuki.anvil.lightredstone;

import dev.itsuki.anvil.AnvilBootstrap;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Objects;

public final class LightRedstoneNative {
    private static volatile SymbolLookup cachedLookup;
    private static volatile LightRedstoneNative cachedInstance;

    private final MethodHandle createContext;
    private final MethodHandle destroyContext;
    private final MethodHandle propagateBlockBatch;
    private final MethodHandle propagateSkyBatch;
    private final MethodHandle solveWireNetwork;

    public static final class LightRedstoneNativeException extends RuntimeException {
        private final int errorCode;

        public LightRedstoneNativeException(String fn, int errorCode) {
            super(fn + " failed with AnvilErrorCode=" + errorCode);
            this.errorCode = errorCode;
        }

        public int errorCode() {
            return errorCode;
        }
    }

    private LightRedstoneNative(SymbolLookup lookup) {
        LightRedstoneLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.createContext = downcall(linker, lookup, "anvil_light_create_context", LightRedstoneLayouts.FN_LIGHT_CREATE_CONTEXT);
        this.destroyContext = downcall(linker, lookup, "anvil_light_destroy_context", LightRedstoneLayouts.FN_LIGHT_DESTROY_CONTEXT);
        this.propagateBlockBatch = downcall(linker, lookup, "anvil_light_propagate_block_batch", LightRedstoneLayouts.FN_LIGHT_PROPAGATE_BLOCK_BATCH);
        this.propagateSkyBatch = downcall(linker, lookup, "anvil_light_propagate_sky_batch", LightRedstoneLayouts.FN_LIGHT_PROPAGATE_SKY_BATCH);
        this.solveWireNetwork = downcall(linker, lookup, "anvil_redstone_solve_wire_network", LightRedstoneLayouts.FN_REDSTONE_SOLVE_WIRE_NETWORK);
    }

    public static LightRedstoneNative bind(SymbolLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        if (lookup == cachedLookup && cachedInstance != null) {
            return cachedInstance;
        }
        synchronized (LightRedstoneNative.class) {
            if (lookup == cachedLookup && cachedInstance != null) {
                return cachedInstance;
            }
            LightRedstoneNative bound = new LightRedstoneNative(lookup);
            cachedLookup = lookup;
            cachedInstance = bound;
            return bound;
        }
    }

    public static LightRedstoneNative tryResolveRuntime() {
        AnvilBootstrap.initializeRuntime();
        SymbolLookup lookup = AnvilBootstrap.symbolLookup();
        if (lookup == null) {
            return null;
        }
        return bind(lookup);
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

    public MemorySegment createContext(MemorySegment enginePtr, int initialQueueCap) {
        if (enginePtr == null || MemorySegment.NULL.equals(enginePtr)) {
            throw new LightRedstoneNativeException("anvil_light_create_context", LightRedstoneLayouts.ANVIL_ERR_INVALID_ARG);
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment outCtx = arena.allocate(ValueLayout.ADDRESS);
            int rc = (int) createContext.invokeExact(enginePtr, initialQueueCap, outCtx);
            if (rc != LightRedstoneLayouts.ANVIL_OK) {
                throw new LightRedstoneNativeException("anvil_light_create_context", rc);
            }
            return outCtx.get(ValueLayout.ADDRESS, 0L);
        } catch (LightRedstoneNativeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void destroyContext(MemorySegment ctxPtr) {
        if (ctxPtr == null || MemorySegment.NULL.equals(ctxPtr)) {
            return;
        }
        try {
            destroyContext.invokeExact(ctxPtr);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int propagateBlockBatchRaw(
        MemorySegment ctxPtr,
        MemorySegment cfgPtr,
        MemorySegment sectionsPtr,
        MemorySegment checkPositionsPtr,
        MemorySegment outWorkCountPtr,
        MemorySegment outStatsPtr
    ) {
        try {
            return (int) propagateBlockBatch.invokeExact(
                ctxPtr,
                cfgPtr,
                sectionsPtr,
                checkPositionsPtr,
                outWorkCountPtr,
                outStatsPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int propagateSkyBatchRaw(
        MemorySegment ctxPtr,
        MemorySegment cfgPtr,
        MemorySegment sectionsPtr,
        MemorySegment checkNodesPtr,
        MemorySegment outWorkCountPtr,
        MemorySegment outStatsPtr
    ) {
        try {
            return (int) propagateSkyBatch.invokeExact(
                ctxPtr,
                cfgPtr,
                sectionsPtr,
                checkNodesPtr,
                outWorkCountPtr,
                outStatsPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int solveWireNetworkRaw(
        MemorySegment cfgPtr,
        MemorySegment nodesPtr,
        MemorySegment outPowersPtr,
        MemorySegment outChangedIndicesPtr,
        MemorySegment outChangedCountPtr,
        MemorySegment outStatsPtr
    ) {
        try {
            return (int) solveWireNetwork.invokeExact(
                cfgPtr,
                nodesPtr,
                outPowersPtr,
                outChangedIndicesPtr,
                outChangedCountPtr,
                outStatsPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static LightRedstoneStatsSnapshot readStats(MemorySegment seg) {
        return new LightRedstoneStatsSnapshot(
            seg.get(ValueLayout.JAVA_LONG, 0L),
            seg.get(ValueLayout.JAVA_LONG, 8L),
            seg.get(ValueLayout.JAVA_LONG, 16L),
            seg.get(ValueLayout.JAVA_LONG, 24L),
            seg.get(ValueLayout.JAVA_LONG, 32L)
        );
    }

    public static RedstoneStatsSnapshot readRedstoneStats(MemorySegment seg) {
        return new RedstoneStatsSnapshot(
            seg.get(ValueLayout.JAVA_LONG, 0L),
            seg.get(ValueLayout.JAVA_LONG, 8L),
            seg.get(ValueLayout.JAVA_LONG, 16L),
            seg.get(ValueLayout.JAVA_LONG, 24L)
        );
    }
}
