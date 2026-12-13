package dev.itsuki.anvil.spatial.v2;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class SpatialV2Layouts {
    public static final int ANVIL_SIMD_SCALAR_OR_SSE2 = 0;
    public static final int ANVIL_SIMD_AVX2 = 1;
    public static final int ANVIL_SIMD_NEON = 2;

    public static final int ANVIL_SIMD_OVERRIDE_AUTO = 0;
    public static final int ANVIL_SIMD_OVERRIDE_FORCE_BASELINE = 1;
    public static final int ANVIL_SIMD_OVERRIDE_FORCE_AVX2 = 2;

    public static final int ANVIL_SPATIAL_V2_FAULT_NONE = 0;
    public static final int ANVIL_SPATIAL_V2_FAULT_IGNORE_EPSILON = 1;
    public static final int ANVIL_SPATIAL_V2_FAULT_SWAP_XZ_ORDER = 2;

    public static final int ANVIL_AXIS_X = 0;
    public static final int ANVIL_AXIS_Y = 1;
    public static final int ANVIL_AXIS_Z = 2;

    public static final int ANVIL_SHAPE_CMD_EMPTY_RUN = 0;
    public static final int ANVIL_SHAPE_CMD_SINGLE_RUN = 1;
    public static final int ANVIL_SHAPE_CMD_MULTI_SOA = 2;

    public static final int ANVIL_SHAPE_FLAG_HAS_OFFSET = 1;
    public static final int ANVIL_SHAPE_FLAG_SEAM_X = 2;
    public static final int ANVIL_SHAPE_FLAG_SEAM_Y = 4;
    public static final int ANVIL_SHAPE_FLAG_SEAM_Z = 8;

    public static final long SIMD_BYTE_ALIGNMENT = 64L;

    public static final StructLayout VEC3_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_DOUBLE.withName("x"),
        ValueLayout.JAVA_DOUBLE.withName("y"),
        ValueLayout.JAVA_DOUBLE.withName("z")
    );

    public static final StructLayout VOXEL_SOA_VIEW_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.ADDRESS.withName("min_x"),
        ValueLayout.ADDRESS.withName("min_y"),
        ValueLayout.ADDRESS.withName("min_z"),
        ValueLayout.ADDRESS.withName("max_x"),
        ValueLayout.ADDRESS.withName("max_y"),
        ValueLayout.ADDRESS.withName("max_z"),
        ValueLayout.JAVA_INT.withName("box_count"),
        ValueLayout.JAVA_INT.withName("capacity")
    );

    public static final StructLayout SHAPE_CMD_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.ADDRESS.withName("multi_soa"),
        ValueLayout.JAVA_DOUBLE.withName("offset_x"),
        ValueLayout.JAVA_DOUBLE.withName("offset_y"),
        ValueLayout.JAVA_DOUBLE.withName("offset_z"),
        ValueLayout.JAVA_INT.withName("kind"),
        ValueLayout.JAVA_INT.withName("start_index"),
        ValueLayout.JAVA_INT.withName("count"),
        ValueLayout.JAVA_INT.withName("flags")
    );

    public static final StructLayout COLLIDE_BATCH_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.ADDRESS.withName("single_soa"),
        ValueLayout.ADDRESS.withName("cmds"),
        ValueLayout.JAVA_INT.withName("cmd_count"),
        ValueLayout.JAVA_INT.withName("fault_mode")
    );

    public static final StructLayout SPATIAL_V2_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("movements_evaluated"),
        ValueLayout.JAVA_LONG.withName("axis_sweeps_evaluated"),
        ValueLayout.JAVA_LONG.withName("shapes_visited"),
        ValueLayout.JAVA_LONG.withName("boxes_tested"),
        ValueLayout.JAVA_LONG.withName("simd_vectors_evaluated"),
        ValueLayout.JAVA_LONG.withName("active_simd_level")
    );

    public static final FunctionDescriptor FN_SIMD_LEVEL = FunctionDescriptor.of(ValueLayout.JAVA_INT);
    public static final FunctionDescriptor FN_HARDWARE_SIMD_LEVEL = FunctionDescriptor.of(ValueLayout.JAVA_INT);
    public static final FunctionDescriptor FN_SET_SIMD_OVERRIDE = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT
    );

    public static final FunctionDescriptor FN_COLLIDE_AXIS = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_DOUBLE,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_COLLIDE_MOVEMENT = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    static {
        verifyLayouts();
    }

    public static void verifyLayouts() {
        requireEq(24L, VEC3_LAYOUT.byteSize(), "AnvilVec3 size");
        requireEq(0L, offset(VEC3_LAYOUT, "x"), "AnvilVec3.x");
        requireEq(8L, offset(VEC3_LAYOUT, "y"), "AnvilVec3.y");
        requireEq(16L, offset(VEC3_LAYOUT, "z"), "AnvilVec3.z");

        requireEq(56L, VOXEL_SOA_VIEW_LAYOUT.byteSize(), "AnvilVoxelSoaView size");
        requireEq(0L, offset(VOXEL_SOA_VIEW_LAYOUT, "min_x"), "AnvilVoxelSoaView.min_x");
        requireEq(8L, offset(VOXEL_SOA_VIEW_LAYOUT, "min_y"), "AnvilVoxelSoaView.min_y");
        requireEq(16L, offset(VOXEL_SOA_VIEW_LAYOUT, "min_z"), "AnvilVoxelSoaView.min_z");
        requireEq(24L, offset(VOXEL_SOA_VIEW_LAYOUT, "max_x"), "AnvilVoxelSoaView.max_x");
        requireEq(32L, offset(VOXEL_SOA_VIEW_LAYOUT, "max_y"), "AnvilVoxelSoaView.max_y");
        requireEq(40L, offset(VOXEL_SOA_VIEW_LAYOUT, "max_z"), "AnvilVoxelSoaView.max_z");
        requireEq(48L, offset(VOXEL_SOA_VIEW_LAYOUT, "box_count"), "AnvilVoxelSoaView.box_count");
        requireEq(52L, offset(VOXEL_SOA_VIEW_LAYOUT, "capacity"), "AnvilVoxelSoaView.capacity");

        requireEq(48L, SHAPE_CMD_LAYOUT.byteSize(), "AnvilShapeCmd size");
        requireEq(0L, offset(SHAPE_CMD_LAYOUT, "multi_soa"), "AnvilShapeCmd.multi_soa");
        requireEq(8L, offset(SHAPE_CMD_LAYOUT, "offset_x"), "AnvilShapeCmd.offset_x");
        requireEq(16L, offset(SHAPE_CMD_LAYOUT, "offset_y"), "AnvilShapeCmd.offset_y");
        requireEq(24L, offset(SHAPE_CMD_LAYOUT, "offset_z"), "AnvilShapeCmd.offset_z");
        requireEq(32L, offset(SHAPE_CMD_LAYOUT, "kind"), "AnvilShapeCmd.kind");
        requireEq(36L, offset(SHAPE_CMD_LAYOUT, "start_index"), "AnvilShapeCmd.start_index");
        requireEq(40L, offset(SHAPE_CMD_LAYOUT, "count"), "AnvilShapeCmd.count");
        requireEq(44L, offset(SHAPE_CMD_LAYOUT, "flags"), "AnvilShapeCmd.flags");

        requireEq(24L, COLLIDE_BATCH_LAYOUT.byteSize(), "AnvilCollideBatch size");
        requireEq(0L, offset(COLLIDE_BATCH_LAYOUT, "single_soa"), "AnvilCollideBatch.single_soa");
        requireEq(8L, offset(COLLIDE_BATCH_LAYOUT, "cmds"), "AnvilCollideBatch.cmds");
        requireEq(16L, offset(COLLIDE_BATCH_LAYOUT, "cmd_count"), "AnvilCollideBatch.cmd_count");
        requireEq(20L, offset(COLLIDE_BATCH_LAYOUT, "fault_mode"), "AnvilCollideBatch.fault_mode");

        requireEq(48L, SPATIAL_V2_STATS_LAYOUT.byteSize(), "AnvilSpatialV2Stats size");
        requireEq(0L, offset(SPATIAL_V2_STATS_LAYOUT, "movements_evaluated"), "AnvilSpatialV2Stats.movements_evaluated");
        requireEq(8L, offset(SPATIAL_V2_STATS_LAYOUT, "axis_sweeps_evaluated"), "AnvilSpatialV2Stats.axis_sweeps_evaluated");
        requireEq(16L, offset(SPATIAL_V2_STATS_LAYOUT, "shapes_visited"), "AnvilSpatialV2Stats.shapes_visited");
        requireEq(24L, offset(SPATIAL_V2_STATS_LAYOUT, "boxes_tested"), "AnvilSpatialV2Stats.boxes_tested");
        requireEq(32L, offset(SPATIAL_V2_STATS_LAYOUT, "simd_vectors_evaluated"), "AnvilSpatialV2Stats.simd_vectors_evaluated");
        requireEq(40L, offset(SPATIAL_V2_STATS_LAYOUT, "active_simd_level"), "AnvilSpatialV2Stats.active_simd_level");
    }

    private static long offset(StructLayout layout, String field) {
        return layout.byteOffset(PathElement.groupElement(field));
    }

    private static void requireEq(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError("SpatialV2 ABI mismatch on " + label + ": expected " + expected + ", got " + actual);
        }
    }

    private SpatialV2Layouts() {}
}
