package dev.itsuki.anvil.worldgen.pipeline;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class AquiferLayouts {
    public static final int ANVIL_AQUIFER_FAULT_NONE = 0;
    public static final int ANVIL_AQUIFER_FAULT_SWAP_NEAREST = 1;

    public static final long UNINITIALIZED_POS = Long.MAX_VALUE;

    public static final StructLayout AQUIFER_GRID_PARAMS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("min_grid_x"),
        ValueLayout.JAVA_INT.withName("min_grid_y"),
        ValueLayout.JAVA_INT.withName("min_grid_z"),
        ValueLayout.JAVA_INT.withName("grid_size_x"),
        ValueLayout.JAVA_INT.withName("grid_size_y"),
        ValueLayout.JAVA_INT.withName("grid_size_z"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_INT.withName("reserved")
    );

    public static final StructLayout AQUIFER_NEAREST4_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("idx1"),
        ValueLayout.JAVA_INT.withName("idx2"),
        ValueLayout.JAVA_INT.withName("idx3"),
        ValueLayout.JAVA_INT.withName("idx4"),
        ValueLayout.JAVA_INT.withName("dist1"),
        ValueLayout.JAVA_INT.withName("dist2"),
        ValueLayout.JAVA_INT.withName("dist3"),
        ValueLayout.JAVA_INT.withName("dist4"),
        ValueLayout.JAVA_DOUBLE.withName("sim12"),
        ValueLayout.JAVA_DOUBLE.withName("sim13"),
        ValueLayout.JAVA_DOUBLE.withName("sim23"),
        ValueLayout.JAVA_DOUBLE.withName("sim14")
    );

    public static final StructLayout AQUIFER_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("queries_evaluated"),
        ValueLayout.JAVA_LONG.withName("cells_scanned"),
        ValueLayout.JAVA_LONG.withName("cache_misses")
    );

    public static final FunctionDescriptor FN_AQUIFER_FIND_NEAREST3_V4 = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_AQUIFER_COMPUTE_BATCH_V4 = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    static {
        verifyLayouts();
    }

    public static void verifyLayouts() {
        requireEq(32L, AQUIFER_GRID_PARAMS_LAYOUT.byteSize(), "AquiferGridParams size");
        requireEq(4L, AQUIFER_GRID_PARAMS_LAYOUT.byteAlignment(), "AquiferGridParams align");
        requireEq(0L, offset(AQUIFER_GRID_PARAMS_LAYOUT, "min_grid_x"), "AquiferGridParams.min_grid_x");
        requireEq(4L, offset(AQUIFER_GRID_PARAMS_LAYOUT, "min_grid_y"), "AquiferGridParams.min_grid_y");
        requireEq(8L, offset(AQUIFER_GRID_PARAMS_LAYOUT, "min_grid_z"), "AquiferGridParams.min_grid_z");
        requireEq(12L, offset(AQUIFER_GRID_PARAMS_LAYOUT, "grid_size_x"), "AquiferGridParams.grid_size_x");
        requireEq(16L, offset(AQUIFER_GRID_PARAMS_LAYOUT, "grid_size_y"), "AquiferGridParams.grid_size_y");
        requireEq(20L, offset(AQUIFER_GRID_PARAMS_LAYOUT, "grid_size_z"), "AquiferGridParams.grid_size_z");
        requireEq(24L, offset(AQUIFER_GRID_PARAMS_LAYOUT, "fault_mode"), "AquiferGridParams.fault_mode");
        requireEq(28L, offset(AQUIFER_GRID_PARAMS_LAYOUT, "reserved"), "AquiferGridParams.reserved");

        requireEq(64L, AQUIFER_NEAREST4_LAYOUT.byteSize(), "AquiferNearest4 size");
        requireEq(8L, AQUIFER_NEAREST4_LAYOUT.byteAlignment(), "AquiferNearest4 align");
        requireEq(0L, offset(AQUIFER_NEAREST4_LAYOUT, "idx1"), "AquiferNearest4.idx1");
        requireEq(4L, offset(AQUIFER_NEAREST4_LAYOUT, "idx2"), "AquiferNearest4.idx2");
        requireEq(8L, offset(AQUIFER_NEAREST4_LAYOUT, "idx3"), "AquiferNearest4.idx3");
        requireEq(12L, offset(AQUIFER_NEAREST4_LAYOUT, "idx4"), "AquiferNearest4.idx4");
        requireEq(16L, offset(AQUIFER_NEAREST4_LAYOUT, "dist1"), "AquiferNearest4.dist1");
        requireEq(20L, offset(AQUIFER_NEAREST4_LAYOUT, "dist2"), "AquiferNearest4.dist2");
        requireEq(24L, offset(AQUIFER_NEAREST4_LAYOUT, "dist3"), "AquiferNearest4.dist3");
        requireEq(28L, offset(AQUIFER_NEAREST4_LAYOUT, "dist4"), "AquiferNearest4.dist4");
        requireEq(32L, offset(AQUIFER_NEAREST4_LAYOUT, "sim12"), "AquiferNearest4.sim12");
        requireEq(40L, offset(AQUIFER_NEAREST4_LAYOUT, "sim13"), "AquiferNearest4.sim13");
        requireEq(48L, offset(AQUIFER_NEAREST4_LAYOUT, "sim23"), "AquiferNearest4.sim23");
        requireEq(56L, offset(AQUIFER_NEAREST4_LAYOUT, "sim14"), "AquiferNearest4.sim14");

        requireEq(24L, AQUIFER_STATS_LAYOUT.byteSize(), "AquiferStats size");
        requireEq(8L, AQUIFER_STATS_LAYOUT.byteAlignment(), "AquiferStats align");
        requireEq(0L, offset(AQUIFER_STATS_LAYOUT, "queries_evaluated"), "AquiferStats.queries_evaluated");
        requireEq(8L, offset(AQUIFER_STATS_LAYOUT, "cells_scanned"), "AquiferStats.cells_scanned");
        requireEq(16L, offset(AQUIFER_STATS_LAYOUT, "cache_misses"), "AquiferStats.cache_misses");
    }

    private static long offset(StructLayout layout, String field) {
        return layout.byteOffset(PathElement.groupElement(field));
    }

    private static void requireEq(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError("Aquifer ABI layout mismatch on " + label + ": expected " + expected + ", got " + actual);
        }
    }

    private AquiferLayouts() {}
}
