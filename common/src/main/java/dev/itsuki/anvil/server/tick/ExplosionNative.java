package dev.itsuki.anvil.server.tick;

import dev.itsuki.anvil.AnvilBootstrap;
import java.lang.foreign.Arena;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

public final class ExplosionNative {
    private static final AtomicInteger ACTIVE_FAULT_MODE = new AtomicInteger(ExplosionLayouts.ANVIL_EXPLOSION_FAULT_NONE);
    private static final LongAdder ACC_BATCHES = new LongAdder();
    private static final LongAdder ACC_RAYS = new LongAdder();
    private static final LongAdder ACC_STEPS = new LongAdder();
    private static final LongAdder ACC_BLOCKS_HIT = new LongAdder();

    private final MethodHandle raycastBatch;

    private static final class RuntimeHolder {
        static final SymbolLookup LOOKUP = AnvilBootstrap.symbolLookup();
        static final ExplosionNative INSTANCE = LOOKUP != null ? bind(LOOKUP) : null;
        static final MethodHandle MH_RAYCAST = INSTANCE != null ? INSTANCE.raycastBatch : null;
    }

    private static volatile SymbolLookup fallbackLookup;
    private static volatile ExplosionNative fallbackInstance;

    private ExplosionNative(SymbolLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        ExplosionLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.raycastBatch = linker.downcallHandle(
            lookup.find("anvil_explosion_raycast_batch_v4")
                .orElseThrow(() -> new IllegalStateException("Missing explosion native symbol: anvil_explosion_raycast_batch_v4")),
            ExplosionLayouts.FN_EXPLOSION_RAYCAST_BATCH_V4,
            Linker.Option.critical(false)
        );
    }

    public static ExplosionNative bind(SymbolLookup lookup) {
        return new ExplosionNative(lookup);
    }

    public static ExplosionNative current() {
        ExplosionNative inst = RuntimeHolder.INSTANCE;
        if (inst != null) {
            return inst;
        }
        SymbolLookup lookup = AnvilBootstrap.symbolLookup();
        if (lookup == null) {
            return null;
        }
        ExplosionNative cached = fallbackInstance;
        if (cached != null && fallbackLookup == lookup) {
            return cached;
        }
        synchronized (ExplosionNative.class) {
            if (fallbackInstance == null || fallbackLookup != lookup) {
                fallbackInstance = bind(lookup);
                fallbackLookup = lookup;
            }
            return fallbackInstance;
        }
    }

    public static void setFaultMode(int faultMode) {
        ACTIVE_FAULT_MODE.set(faultMode);
    }

    public static int activeFaultMode() {
        return ACTIVE_FAULT_MODE.get();
    }

    public static long batchesExecuted() {
        return ACC_BATCHES.sum();
    }

    public static long raysTraced() {
        return ACC_RAYS.sum();
    }

    public static long stepsTaken() {
        return ACC_STEPS.sum();
    }

    public static long blocksHit() {
        return ACC_BLOCKS_HIT.sum();
    }

    public int invokeRaycastBatch(
        MemorySegment cfg,
        MemorySegment rayStrengthsF32Bits,
        int rayCount,
        MemorySegment gridResistanceF32Bits,
        MemorySegment gridFlags,
        int gridLen,
        MemorySegment outHitIndices,
        int outCap,
        MemorySegment outHitCount,
        MemorySegment outSeenBitset,
        int seenBitsetLen,
        MemorySegment outStats
    ) {
        try {
            int rc = (int) raycastBatch.invokeExact(
                cfg,
                rayStrengthsF32Bits,
                rayCount,
                gridResistanceF32Bits,
                gridFlags,
                gridLen,
                outHitIndices,
                outCap,
                outHitCount,
                outSeenBitset,
                seenBitsetLen,
                outStats
            );
            if (rc == 0 && !outStats.equals(MemorySegment.NULL)) {
                ACC_BATCHES.add(outStats.get(ValueLayout.JAVA_LONG, 0L));
                ACC_RAYS.add(outStats.get(ValueLayout.JAVA_LONG, 8L));
                ACC_STEPS.add(outStats.get(ValueLayout.JAVA_LONG, 16L));
                ACC_BLOCKS_HIT.add(outStats.get(ValueLayout.JAVA_LONG, 24L));
            }
            return rc;
        } catch (Throwable t) {
            throw new IllegalStateException("Native anvil_explosion_raycast_batch_v4 failed", t);
        }
    }

    public static int[] runBatch(
        double centerX,
        double centerY,
        double centerZ,
        int originX,
        int originY,
        int originZ,
        int sizeX,
        int sizeY,
        int sizeZ,
        int[] rayStrengthsF32Bits,
        int[] gridResistanceF32Bits,
        byte[] gridFlags,
        int faultMode
    ) {
        ExplosionNative inst = current();
        if (inst == null) {
            return null;
        }
        int gridLen = sizeX * sizeY * sizeZ;
        int bitsetLen = (gridLen + 7) >>> 3;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cfg = arena.allocate(ExplosionLayouts.EXPLOSION_CONFIG);
            cfg.set(ValueLayout.JAVA_DOUBLE, 0L, centerX);
            cfg.set(ValueLayout.JAVA_DOUBLE, 8L, centerY);
            cfg.set(ValueLayout.JAVA_DOUBLE, 16L, centerZ);
            cfg.set(ValueLayout.JAVA_INT, 24L, originX);
            cfg.set(ValueLayout.JAVA_INT, 28L, originY);
            cfg.set(ValueLayout.JAVA_INT, 32L, originZ);
            cfg.set(ValueLayout.JAVA_INT, 36L, sizeX);
            cfg.set(ValueLayout.JAVA_INT, 40L, sizeY);
            cfg.set(ValueLayout.JAVA_INT, 44L, sizeZ);
            cfg.set(ValueLayout.JAVA_INT, 48L, faultMode);
            cfg.set(ValueLayout.JAVA_INT, 52L, 0);

            MemorySegment strengthsSeg = arena.allocateFrom(ValueLayout.JAVA_INT, rayStrengthsF32Bits);
            MemorySegment resSeg = arena.allocateFrom(ValueLayout.JAVA_INT, gridResistanceF32Bits);
            MemorySegment flagsSeg = arena.allocateFrom(ValueLayout.JAVA_BYTE, gridFlags);
            MemorySegment outHitsSeg = arena.allocate(ValueLayout.JAVA_INT, gridLen);
            MemorySegment outHitCountSeg = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment seenSeg = arena.allocate(ValueLayout.JAVA_BYTE, bitsetLen);
            MemorySegment statsSeg = arena.allocate(ExplosionLayouts.EXPLOSION_STATS);

            int rc = inst.invokeRaycastBatch(
                cfg,
                strengthsSeg,
                rayStrengthsF32Bits.length,
                resSeg,
                flagsSeg,
                gridLen,
                outHitsSeg,
                gridLen,
                outHitCountSeg,
                seenSeg,
                bitsetLen,
                statsSeg
            );
            if (rc != 0) {
                return null;
            }
            int count = outHitCountSeg.get(ValueLayout.JAVA_INT, 0L);
            int[] result = new int[count];
            MemorySegment.copy(outHitsSeg, ValueLayout.JAVA_INT, 0L, result, 0, count);
            return result;
        }
    }
}
