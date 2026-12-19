package dev.itsuki.anvil.worldgen;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class WorldgenLayouts {
    public static final int ANVIL_WORLDGEN_FAULT_NONE = 0;
    public static final int ANVIL_WORLDGEN_FAULT_SKIP_SMOOTHSTEP = 1;
    public static final int ANVIL_WORLDGEN_FAULT_DROP_Y_TAIL = 2;

    public static final int PERMS_BYTE_LENGTH = 256;
    public static final long SIMD_BYTE_ALIGNMENT = 64L;

    public static final StructLayout PERLIN_VOLUME_PARAMS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_DOUBLE.withName("offset_x"),
        ValueLayout.JAVA_DOUBLE.withName("offset_y"),
        ValueLayout.JAVA_DOUBLE.withName("offset_z"),
        ValueLayout.JAVA_DOUBLE.withName("xz_scale"),
        ValueLayout.JAVA_DOUBLE.withName("y_scale"),
        ValueLayout.JAVA_INT.withName("size_x"),
        ValueLayout.JAVA_INT.withName("size_y"),
        ValueLayout.JAVA_INT.withName("size_z"),
        ValueLayout.JAVA_INT.withName("min_block_x"),
        ValueLayout.JAVA_INT.withName("min_block_y"),
        ValueLayout.JAVA_INT.withName("min_block_z"),
        ValueLayout.JAVA_INT.withName("step_block_x"),
        ValueLayout.JAVA_INT.withName("step_block_y"),
        ValueLayout.JAVA_INT.withName("step_block_z"),
        ValueLayout.JAVA_INT.withName("amplitude_f32_bits"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_INT.withName("reserved")
    );

    public static final StructLayout SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_DOUBLE.withName("offset_x"),
        ValueLayout.JAVA_DOUBLE.withName("offset_y"),
        ValueLayout.JAVA_DOUBLE.withName("offset_z"),
        ValueLayout.JAVA_DOUBLE.withName("xz_scale"),
        ValueLayout.JAVA_DOUBLE.withName("y_scale"),
        ValueLayout.JAVA_DOUBLE.withName("fudge_y_scale"),
        ValueLayout.JAVA_INT.withName("size_x"),
        ValueLayout.JAVA_INT.withName("size_y"),
        ValueLayout.JAVA_INT.withName("size_z"),
        ValueLayout.JAVA_INT.withName("min_block_x"),
        ValueLayout.JAVA_INT.withName("min_block_y"),
        ValueLayout.JAVA_INT.withName("min_block_z"),
        ValueLayout.JAVA_INT.withName("step_block_x"),
        ValueLayout.JAVA_INT.withName("step_block_y"),
        ValueLayout.JAVA_INT.withName("step_block_z"),
        ValueLayout.JAVA_INT.withName("amplitude_f32_bits"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_INT.withName("reserved")
    );

    public static final StructLayout WORLDGEN_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("volumes_evaluated"),
        ValueLayout.JAVA_LONG.withName("columns_evaluated"),
        ValueLayout.JAVA_LONG.withName("simd_lanes_evaluated"),
        ValueLayout.JAVA_LONG.withName("cells_accumulated")
    );

    public static final FunctionDescriptor FN_PERLIN_ADD_TO_VOLUME = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_SMEARED_PERLIN_ADD_TO_VOLUME = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    static {
        verifyLayouts();
    }

    public static void verifyLayouts() {
        requireEq(88L, PERLIN_VOLUME_PARAMS_LAYOUT.byteSize(), "PerlinVolumeParams size");
        requireEq(8L, PERLIN_VOLUME_PARAMS_LAYOUT.byteAlignment(), "PerlinVolumeParams align");
        requireEq(0L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "offset_x"), "PerlinVolumeParams.offset_x");
        requireEq(8L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "offset_y"), "PerlinVolumeParams.offset_y");
        requireEq(16L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "offset_z"), "PerlinVolumeParams.offset_z");
        requireEq(24L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "xz_scale"), "PerlinVolumeParams.xz_scale");
        requireEq(32L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "y_scale"), "PerlinVolumeParams.y_scale");
        requireEq(40L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "size_x"), "PerlinVolumeParams.size_x");
        requireEq(44L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "size_y"), "PerlinVolumeParams.size_y");
        requireEq(48L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "size_z"), "PerlinVolumeParams.size_z");
        requireEq(52L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "min_block_x"), "PerlinVolumeParams.min_block_x");
        requireEq(56L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "min_block_y"), "PerlinVolumeParams.min_block_y");
        requireEq(60L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "min_block_z"), "PerlinVolumeParams.min_block_z");
        requireEq(64L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "step_block_x"), "PerlinVolumeParams.step_block_x");
        requireEq(68L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "step_block_y"), "PerlinVolumeParams.step_block_y");
        requireEq(72L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "step_block_z"), "PerlinVolumeParams.step_block_z");
        requireEq(76L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "amplitude_f32_bits"), "PerlinVolumeParams.amplitude_f32_bits");
        requireEq(80L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "fault_mode"), "PerlinVolumeParams.fault_mode");
        requireEq(84L, offset(PERLIN_VOLUME_PARAMS_LAYOUT, "reserved"), "PerlinVolumeParams.reserved");

        requireEq(96L, SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT.byteSize(), "SmearedPerlinVolumeParams size");
        requireEq(8L, SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT.byteAlignment(), "SmearedPerlinVolumeParams align");
        requireEq(0L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "offset_x"), "SmearedPerlinVolumeParams.offset_x");
        requireEq(8L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "offset_y"), "SmearedPerlinVolumeParams.offset_y");
        requireEq(16L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "offset_z"), "SmearedPerlinVolumeParams.offset_z");
        requireEq(24L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "xz_scale"), "SmearedPerlinVolumeParams.xz_scale");
        requireEq(32L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "y_scale"), "SmearedPerlinVolumeParams.y_scale");
        requireEq(40L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "fudge_y_scale"), "SmearedPerlinVolumeParams.fudge_y_scale");
        requireEq(48L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "size_x"), "SmearedPerlinVolumeParams.size_x");
        requireEq(52L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "size_y"), "SmearedPerlinVolumeParams.size_y");
        requireEq(56L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "size_z"), "SmearedPerlinVolumeParams.size_z");
        requireEq(60L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "min_block_x"), "SmearedPerlinVolumeParams.min_block_x");
        requireEq(64L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "min_block_y"), "SmearedPerlinVolumeParams.min_block_y");
        requireEq(68L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "min_block_z"), "SmearedPerlinVolumeParams.min_block_z");
        requireEq(72L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "step_block_x"), "SmearedPerlinVolumeParams.step_block_x");
        requireEq(76L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "step_block_y"), "SmearedPerlinVolumeParams.step_block_y");
        requireEq(80L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "step_block_z"), "SmearedPerlinVolumeParams.step_block_z");
        requireEq(84L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "amplitude_f32_bits"), "SmearedPerlinVolumeParams.amplitude_f32_bits");
        requireEq(88L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "fault_mode"), "SmearedPerlinVolumeParams.fault_mode");
        requireEq(92L, offset(SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT, "reserved"), "SmearedPerlinVolumeParams.reserved");

        requireEq(32L, WORLDGEN_STATS_LAYOUT.byteSize(), "WorldgenStats size");
        requireEq(8L, WORLDGEN_STATS_LAYOUT.byteAlignment(), "WorldgenStats align");
        requireEq(0L, offset(WORLDGEN_STATS_LAYOUT, "volumes_evaluated"), "WorldgenStats.volumes_evaluated");
        requireEq(8L, offset(WORLDGEN_STATS_LAYOUT, "columns_evaluated"), "WorldgenStats.columns_evaluated");
        requireEq(16L, offset(WORLDGEN_STATS_LAYOUT, "simd_lanes_evaluated"), "WorldgenStats.simd_lanes_evaluated");
        requireEq(24L, offset(WORLDGEN_STATS_LAYOUT, "cells_accumulated"), "WorldgenStats.cells_accumulated");
    }

    private static long offset(StructLayout layout, String field) {
        return layout.byteOffset(PathElement.groupElement(field));
    }

    private static void requireEq(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError("Worldgen ABI layout mismatch on " + label + ": expected " + expected + ", got " + actual);
        }
    }

    private WorldgenLayouts() {}
}
