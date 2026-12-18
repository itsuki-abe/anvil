package dev.itsuki.anvil.worldgen;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;

public final class AnvilPerlinVolumeBridge {
    public static final int MIN_MIXIN_VOLUME_CELLS = 64;

    private static volatile boolean recordStats;
    private static volatile int faultModeOverride = WorldgenLayouts.ANVIL_WORLDGEN_FAULT_NONE;

    private static final LongAdder VOLUMES_EVALUATED = new LongAdder();
    private static final LongAdder COLUMNS_EVALUATED = new LongAdder();
    private static final LongAdder SIMD_LANES_EVALUATED = new LongAdder();
    private static final LongAdder CELLS_ACCUMULATED = new LongAdder();

    private AnvilPerlinVolumeBridge() {}

    public static void setRecordStats(boolean enabled) {
        recordStats = enabled;
    }

    public static void resetRecordedStats() {
        VOLUMES_EVALUATED.reset();
        COLUMNS_EVALUATED.reset();
        SIMD_LANES_EVALUATED.reset();
        CELLS_ACCUMULATED.reset();
    }

    public static WorldgenStatsSnapshot snapshotRecordedStats() {
        return new WorldgenStatsSnapshot(
            VOLUMES_EVALUATED.sum(),
            COLUMNS_EVALUATED.sum(),
            SIMD_LANES_EVALUATED.sum(),
            CELLS_ACCUMULATED.sum()
        );
    }

    public static int currentFaultMode() {
        return faultModeOverride;
    }

    public static void setFaultModeOverride(int faultMode) {
        faultModeOverride = faultMode;
    }

    public static void writeParams(
        MemorySegment paramsSeg,
        double offsetX,
        double offsetY,
        double offsetZ,
        double xzScale,
        double yScale,
        DensityVolume volume,
        float amplitude,
        int faultMode
    ) {
        paramsSeg.set(ValueLayout.JAVA_DOUBLE, 0L, offsetX);
        paramsSeg.set(ValueLayout.JAVA_DOUBLE, 8L, offsetY);
        paramsSeg.set(ValueLayout.JAVA_DOUBLE, 16L, offsetZ);
        paramsSeg.set(ValueLayout.JAVA_DOUBLE, 24L, xzScale);
        paramsSeg.set(ValueLayout.JAVA_DOUBLE, 32L, yScale);
        paramsSeg.set(ValueLayout.JAVA_INT, 40L, volume.sizeX());
        paramsSeg.set(ValueLayout.JAVA_INT, 44L, volume.sizeY());
        paramsSeg.set(ValueLayout.JAVA_INT, 48L, volume.sizeZ());
        paramsSeg.set(ValueLayout.JAVA_INT, 52L, volume.minBlockX());
        paramsSeg.set(ValueLayout.JAVA_INT, 56L, volume.minBlockY());
        paramsSeg.set(ValueLayout.JAVA_INT, 60L, volume.minBlockZ());
        paramsSeg.set(ValueLayout.JAVA_INT, 64L, volume.stepBlockX());
        paramsSeg.set(ValueLayout.JAVA_INT, 68L, volume.stepBlockY());
        paramsSeg.set(ValueLayout.JAVA_INT, 72L, volume.stepBlockZ());
        paramsSeg.set(ValueLayout.JAVA_INT, 76L, Float.floatToRawIntBits(amplitude));
        paramsSeg.set(ValueLayout.JAVA_INT, 80L, faultMode);
        paramsSeg.set(ValueLayout.JAVA_INT, 84L, 0);
    }

    public static void writeSmearedParams(
        MemorySegment paramsSeg,
        double offsetX,
        double offsetY,
        double offsetZ,
        double xzScale,
        double yScale,
        double fudgeYScale,
        DensityVolume volume,
        float amplitude,
        int faultMode
    ) {
        paramsSeg.set(ValueLayout.JAVA_DOUBLE, 0L, offsetX);
        paramsSeg.set(ValueLayout.JAVA_DOUBLE, 8L, offsetY);
        paramsSeg.set(ValueLayout.JAVA_DOUBLE, 16L, offsetZ);
        paramsSeg.set(ValueLayout.JAVA_DOUBLE, 24L, xzScale);
        paramsSeg.set(ValueLayout.JAVA_DOUBLE, 32L, yScale);
        paramsSeg.set(ValueLayout.JAVA_DOUBLE, 40L, fudgeYScale);
        paramsSeg.set(ValueLayout.JAVA_INT, 48L, volume.sizeX());
        paramsSeg.set(ValueLayout.JAVA_INT, 52L, volume.sizeY());
        paramsSeg.set(ValueLayout.JAVA_INT, 56L, volume.sizeZ());
        paramsSeg.set(ValueLayout.JAVA_INT, 60L, volume.minBlockX());
        paramsSeg.set(ValueLayout.JAVA_INT, 64L, volume.minBlockY());
        paramsSeg.set(ValueLayout.JAVA_INT, 68L, volume.minBlockZ());
        paramsSeg.set(ValueLayout.JAVA_INT, 72L, volume.stepBlockX());
        paramsSeg.set(ValueLayout.JAVA_INT, 76L, volume.stepBlockY());
        paramsSeg.set(ValueLayout.JAVA_INT, 80L, volume.stepBlockZ());
        paramsSeg.set(ValueLayout.JAVA_INT, 84L, Float.floatToRawIntBits(amplitude));
        paramsSeg.set(ValueLayout.JAVA_INT, 88L, faultMode);
        paramsSeg.set(ValueLayout.JAVA_INT, 92L, 0);
    }

    public static boolean tryAddToVolumeRuntime(
        MemorySegment permsSeg,
        double offsetX,
        double offsetY,
        double offsetZ,
        DensityBuffer buffer,
        DensityVolume volume,
        double xzScale,
        double yScale,
        float amplitude,
        int faultMode
    ) {
        if (permsSeg == null || buffer == null || volume == null) {
            return false;
        }
        int totalCells = volume.size();
        float[] raw = buffer.asArrayUnsafe();
        if (totalCells <= 0 || raw == null || raw.length < totalCells) {
            return false;
        }

        WorldgenScratchPool.ThreadScratch scratch = WorldgenScratchPool.current();
        MemorySegment valuesSeg = scratch.ensureValuesCapacity(totalCells);
        MemorySegment paramsSeg = scratch.paramsSegment();
        writeParams(paramsSeg, offsetX, offsetY, offsetZ, xzScale, yScale, volume, amplitude, faultMode);
        MemorySegment.copy(raw, 0, valuesSeg, ValueLayout.JAVA_FLOAT, 0L, totalCells);

        boolean collect = recordStats;
        MemorySegment statsSeg = collect ? scratch.statsSegment() : MemorySegment.NULL;
        int rc = WorldgenNative.invokeRuntimePerlinAddToVolume(permsSeg, paramsSeg, valuesSeg, totalCells, statsSeg);
        if (rc != AnvilLayouts.ANVIL_OK) {
            return false;
        }

        MemorySegment.copy(valuesSeg, ValueLayout.JAVA_FLOAT, 0L, raw, 0, totalCells);
        if (collect) {
            recordStatsFromSegment(statsSeg);
        }
        return true;
    }

    public static boolean trySmearedAddToVolumeRuntime(
        MemorySegment permsSeg,
        double offsetX,
        double offsetY,
        double offsetZ,
        DensityBuffer buffer,
        DensityVolume volume,
        double xzScale,
        double yScale,
        double fudgeYScale,
        float amplitude,
        int faultMode
    ) {
        if (permsSeg == null || buffer == null || volume == null) {
            return false;
        }
        int totalCells = volume.size();
        float[] raw = buffer.asArrayUnsafe();
        if (totalCells <= 0 || raw == null || raw.length < totalCells) {
            return false;
        }

        WorldgenScratchPool.ThreadScratch scratch = WorldgenScratchPool.current();
        MemorySegment valuesSeg = scratch.ensureValuesCapacity(totalCells);
        MemorySegment paramsSeg = scratch.smearedParamsSegment();
        writeSmearedParams(paramsSeg, offsetX, offsetY, offsetZ, xzScale, yScale, fudgeYScale, volume, amplitude, faultMode);
        MemorySegment.copy(raw, 0, valuesSeg, ValueLayout.JAVA_FLOAT, 0L, totalCells);

        boolean collect = recordStats;
        MemorySegment statsSeg = collect ? scratch.statsSegment() : MemorySegment.NULL;
        int rc = WorldgenNative.invokeRuntimeSmearedPerlinAddToVolume(permsSeg, paramsSeg, valuesSeg, totalCells, statsSeg);
        if (rc != AnvilLayouts.ANVIL_OK) {
            return false;
        }

        MemorySegment.copy(valuesSeg, ValueLayout.JAVA_FLOAT, 0L, raw, 0, totalCells);
        if (collect) {
            recordStatsFromSegment(statsSeg);
        }
        return true;
    }

    public static WorldgenStatsSnapshot executeBoundOrThrow(
        WorldgenNative bindings,
        MemorySegment permsSeg,
        double offsetX,
        double offsetY,
        double offsetZ,
        DensityBuffer buffer,
        DensityVolume volume,
        double xzScale,
        double yScale,
        float amplitude,
        int faultMode
    ) {
        int totalCells = volume.size();
        float[] raw = buffer.asArrayUnsafe();
        if (totalCells <= 0 || raw == null || raw.length < totalCells) {
            throw new IllegalArgumentException("DensityBuffer capacity smaller than DensityVolume size");
        }

        WorldgenScratchPool.ThreadScratch scratch = WorldgenScratchPool.current();
        MemorySegment valuesSeg = scratch.ensureValuesCapacity(totalCells);
        MemorySegment paramsSeg = scratch.paramsSegment();
        MemorySegment statsSeg = scratch.statsSegment();
        writeParams(paramsSeg, offsetX, offsetY, offsetZ, xzScale, yScale, volume, amplitude, faultMode);
        MemorySegment.copy(raw, 0, valuesSeg, ValueLayout.JAVA_FLOAT, 0L, totalCells);

        int rc = bindings.perlinAddToVolumeRaw(permsSeg, paramsSeg, valuesSeg, totalCells, statsSeg);
        if (rc != AnvilLayouts.ANVIL_OK) {
            throw new IllegalStateException("anvil_worldgen_perlin_add_to_volume failed with rc=" + rc);
        }
        MemorySegment.copy(valuesSeg, ValueLayout.JAVA_FLOAT, 0L, raw, 0, totalCells);
        WorldgenStatsSnapshot snap = WorldgenNative.readStats(statsSeg);
        if (recordStats) {
            VOLUMES_EVALUATED.add(snap.volumesEvaluated());
            COLUMNS_EVALUATED.add(snap.columnsEvaluated());
            SIMD_LANES_EVALUATED.add(snap.simdLanesEvaluated());
            CELLS_ACCUMULATED.add(snap.cellsAccumulated());
        }
        return snap;
    }

    public static WorldgenStatsSnapshot executeSmearedBoundOrThrow(
        WorldgenNative bindings,
        MemorySegment permsSeg,
        double offsetX,
        double offsetY,
        double offsetZ,
        DensityBuffer buffer,
        DensityVolume volume,
        double xzScale,
        double yScale,
        double fudgeYScale,
        float amplitude,
        int faultMode
    ) {
        int totalCells = volume.size();
        float[] raw = buffer.asArrayUnsafe();
        if (totalCells <= 0 || raw == null || raw.length < totalCells) {
            throw new IllegalArgumentException("DensityBuffer capacity smaller than DensityVolume size");
        }

        WorldgenScratchPool.ThreadScratch scratch = WorldgenScratchPool.current();
        MemorySegment valuesSeg = scratch.ensureValuesCapacity(totalCells);
        MemorySegment paramsSeg = scratch.smearedParamsSegment();
        MemorySegment statsSeg = scratch.statsSegment();
        writeSmearedParams(paramsSeg, offsetX, offsetY, offsetZ, xzScale, yScale, fudgeYScale, volume, amplitude, faultMode);
        MemorySegment.copy(raw, 0, valuesSeg, ValueLayout.JAVA_FLOAT, 0L, totalCells);

        int rc = bindings.smearedPerlinAddToVolumeRaw(permsSeg, paramsSeg, valuesSeg, totalCells, statsSeg);
        if (rc != AnvilLayouts.ANVIL_OK) {
            throw new IllegalStateException("anvil_worldgen_smeared_perlin_add_to_volume failed with rc=" + rc);
        }
        MemorySegment.copy(valuesSeg, ValueLayout.JAVA_FLOAT, 0L, raw, 0, totalCells);
        WorldgenStatsSnapshot snap = WorldgenNative.readStats(statsSeg);
        if (recordStats) {
            VOLUMES_EVALUATED.add(snap.volumesEvaluated());
            COLUMNS_EVALUATED.add(snap.columnsEvaluated());
            SIMD_LANES_EVALUATED.add(snap.simdLanesEvaluated());
            CELLS_ACCUMULATED.add(snap.cellsAccumulated());
        }
        return snap;
    }

    private static void recordStatsFromSegment(MemorySegment statsSeg) {
        VOLUMES_EVALUATED.add(statsSeg.get(ValueLayout.JAVA_LONG, 0L));
        COLUMNS_EVALUATED.add(statsSeg.get(ValueLayout.JAVA_LONG, 8L));
        SIMD_LANES_EVALUATED.add(statsSeg.get(ValueLayout.JAVA_LONG, 16L));
        CELLS_ACCUMULATED.add(statsSeg.get(ValueLayout.JAVA_LONG, 24L));
    }
}
