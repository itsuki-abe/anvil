package dev.itsuki.anvil.client.batch;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class BatchLayouts {
    public static final long SIMD_BYTE_ALIGNMENT = 64L;

    public static final int ANVIL_BATCH_FAULT_NONE = 0;
    public static final int ANVIL_BATCH_FAULT_FLIP_Y_AND_SWAP_RB = 1;
    public static final int ANVIL_BATCH_FAULT_INVERT_TRANSPARENCY = 2;

    public static final int ANVIL_BATCH_FMT_ENTITY_36B = 0;
    public static final int ANVIL_BATCH_FMT_BLOCK_28B = 1;

    public static final int ENTITY_VERTEX_BYTES = 36;
    public static final int BLOCK_VERTEX_BYTES = 28;
    public static final int ENTITY_QUAD_BYTES = 144;
    public static final int BLOCK_QUAD_BYTES = 112;

    public static final int ANVIL_BATCH_FLAG_TRUSTED_NORMALS = 1;
    public static final int ANVIL_BATCH_FLAG_USE_FMA = 2;

    public static final int ANVIL_IMAGE_ALPHA_HAS_ZERO = 1;
    public static final int ANVIL_IMAGE_ALPHA_HAS_TRANSLUCENT = 2;

    public static final StructLayout BATCH_POSE_HEADER_LAYOUT = MemoryLayout.structLayout(
        MemoryLayout.sequenceLayout(16L, ValueLayout.JAVA_INT).withName("pose_m_f32_bits"),
        MemoryLayout.sequenceLayout(9L, ValueLayout.JAVA_INT).withName("normal_m_f32_bits"),
        ValueLayout.JAVA_INT.withName("matrix_props"),
        ValueLayout.JAVA_INT.withName("format_kind"),
        ValueLayout.JAVA_INT.withName("flags"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_INT.withName("reserved")
    );

    public static final StructLayout BAKED_QUAD_INPUT_LAYOUT = MemoryLayout.structLayout(
        MemoryLayout.sequenceLayout(12L, ValueLayout.JAVA_INT).withName("pos_xyz_f32_bits"),
        MemoryLayout.sequenceLayout(4L, ValueLayout.JAVA_LONG).withName("packed_uv"),
        MemoryLayout.sequenceLayout(4L, ValueLayout.JAVA_INT).withName("light_coords"),
        MemoryLayout.sequenceLayout(4L, ValueLayout.JAVA_INT).withName("brightness"),
        ValueLayout.JAVA_INT.withName("color_argb"),
        ValueLayout.JAVA_INT.withName("overlay_coords"),
        ValueLayout.JAVA_INT.withName("light_emission"),
        ValueLayout.JAVA_INT.withName("direction_ordinal")
    );

    public static final StructLayout IMAGE_OP_CONFIG_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("img_width"),
        ValueLayout.JAVA_INT.withName("img_height"),
        ValueLayout.JAVA_INT.withName("rect_x0"),
        ValueLayout.JAVA_INT.withName("rect_y0"),
        ValueLayout.JAVA_INT.withName("rect_x1"),
        ValueLayout.JAVA_INT.withName("rect_y1"),
        ValueLayout.JAVA_INT.withName("color_argb"),
        ValueLayout.JAVA_INT.withName("fault_mode")
    );

    public static final StructLayout BATCH_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("quads_packed"),
        ValueLayout.JAVA_LONG.withName("vertices_emitted"),
        ValueLayout.JAVA_LONG.withName("pixels_processed"),
        ValueLayout.JAVA_LONG.withName("simd_vectors_evaluated")
    );

    public static final FunctionDescriptor FN_BATCH_PACK_BAKED_QUADS = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_BATCH_PACK_BAKED_QUADS_ADDR = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_LONG
    );

    public static final FunctionDescriptor FN_IMAGE_COMPUTE_TRANSPARENCY_RGBA = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_IMAGE_COMPUTE_TRANSPARENCY_RGBA_ADDR = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_LONG
    );

    public static final FunctionDescriptor FN_IMAGE_ABGR_TO_ARGB_COPY = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_IMAGE_ABGR_TO_ARGB_COPY_ADDR = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_LONG,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_LONG
    );

    public static final FunctionDescriptor FN_IMAGE_FILL_RECT_RGBA = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_IMAGE_FILL_RECT_RGBA_ADDR = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_LONG
    );

    static {
        verifyLayouts();
    }

    public static void verifyLayouts() {
        requireEq(120L, BATCH_POSE_HEADER_LAYOUT.byteSize(), "BatchPoseHeader size");
        requireEq(0L, offset(BATCH_POSE_HEADER_LAYOUT, "pose_m_f32_bits"), "BatchPoseHeader.pose_m_f32_bits");
        requireEq(64L, offset(BATCH_POSE_HEADER_LAYOUT, "normal_m_f32_bits"), "BatchPoseHeader.normal_m_f32_bits");
        requireEq(100L, offset(BATCH_POSE_HEADER_LAYOUT, "matrix_props"), "BatchPoseHeader.matrix_props");
        requireEq(104L, offset(BATCH_POSE_HEADER_LAYOUT, "format_kind"), "BatchPoseHeader.format_kind");
        requireEq(108L, offset(BATCH_POSE_HEADER_LAYOUT, "flags"), "BatchPoseHeader.flags");
        requireEq(112L, offset(BATCH_POSE_HEADER_LAYOUT, "fault_mode"), "BatchPoseHeader.fault_mode");
        requireEq(116L, offset(BATCH_POSE_HEADER_LAYOUT, "reserved"), "BatchPoseHeader.reserved");

        requireEq(128L, BAKED_QUAD_INPUT_LAYOUT.byteSize(), "BakedQuadInput size");
        requireEq(0L, offset(BAKED_QUAD_INPUT_LAYOUT, "pos_xyz_f32_bits"), "BakedQuadInput.pos_xyz_f32_bits");
        requireEq(48L, offset(BAKED_QUAD_INPUT_LAYOUT, "packed_uv"), "BakedQuadInput.packed_uv");
        requireEq(80L, offset(BAKED_QUAD_INPUT_LAYOUT, "light_coords"), "BakedQuadInput.light_coords");
        requireEq(96L, offset(BAKED_QUAD_INPUT_LAYOUT, "brightness"), "BakedQuadInput.brightness");
        requireEq(112L, offset(BAKED_QUAD_INPUT_LAYOUT, "color_argb"), "BakedQuadInput.color_argb");
        requireEq(116L, offset(BAKED_QUAD_INPUT_LAYOUT, "overlay_coords"), "BakedQuadInput.overlay_coords");
        requireEq(120L, offset(BAKED_QUAD_INPUT_LAYOUT, "light_emission"), "BakedQuadInput.light_emission");
        requireEq(124L, offset(BAKED_QUAD_INPUT_LAYOUT, "direction_ordinal"), "BakedQuadInput.direction_ordinal");

        requireEq(32L, IMAGE_OP_CONFIG_LAYOUT.byteSize(), "ImageOpConfig size");
        requireEq(0L, offset(IMAGE_OP_CONFIG_LAYOUT, "img_width"), "ImageOpConfig.img_width");
        requireEq(4L, offset(IMAGE_OP_CONFIG_LAYOUT, "img_height"), "ImageOpConfig.img_height");
        requireEq(8L, offset(IMAGE_OP_CONFIG_LAYOUT, "rect_x0"), "ImageOpConfig.rect_x0");
        requireEq(12L, offset(IMAGE_OP_CONFIG_LAYOUT, "rect_y0"), "ImageOpConfig.rect_y0");
        requireEq(16L, offset(IMAGE_OP_CONFIG_LAYOUT, "rect_x1"), "ImageOpConfig.rect_x1");
        requireEq(20L, offset(IMAGE_OP_CONFIG_LAYOUT, "rect_y1"), "ImageOpConfig.rect_y1");
        requireEq(24L, offset(IMAGE_OP_CONFIG_LAYOUT, "color_argb"), "ImageOpConfig.color_argb");
        requireEq(28L, offset(IMAGE_OP_CONFIG_LAYOUT, "fault_mode"), "ImageOpConfig.fault_mode");

        requireEq(32L, BATCH_STATS_LAYOUT.byteSize(), "BatchStats size");
        requireEq(0L, offset(BATCH_STATS_LAYOUT, "quads_packed"), "BatchStats.quads_packed");
        requireEq(8L, offset(BATCH_STATS_LAYOUT, "vertices_emitted"), "BatchStats.vertices_emitted");
        requireEq(16L, offset(BATCH_STATS_LAYOUT, "pixels_processed"), "BatchStats.pixels_processed");
        requireEq(24L, offset(BATCH_STATS_LAYOUT, "simd_vectors_evaluated"), "BatchStats.simd_vectors_evaluated");
    }

    private static long offset(StructLayout layout, String field) {
        return layout.byteOffset(PathElement.groupElement(field));
    }

    private static void requireEq(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError("ABI layout mismatch on " + label + ": expected " + expected + ", got " + actual);
        }
    }

    private BatchLayouts() {}
}
