package dev.itsuki.anvil.client.culling;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class CullingLayouts {
    public static final int ANVIL_CULL_FAULT_NONE = 0;
    public static final int ANVIL_CULL_FAULT_INVERT_FRUSTUM = 1;
    public static final int ANVIL_CULL_FAULT_FORCE_OCCLUDED = 2;

    public static final int ANVIL_CULL_FLAG_ENABLE_OCCLUSION = 1;
    public static final int ANVIL_CULL_FLAG_EXCLUDE_TARGET_VOXEL = 2;

    public static final long SIMD_BYTE_ALIGNMENT = 64L;
    public static final long OPAQUE_WORDS_BYTE_SIZE = 64L * Long.BYTES;

    public static final StructLayout OPAQUE_SECTION_ENTRY_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("section_key"),
        ValueLayout.ADDRESS.withName("opaque_words_64")
    );

    public static final StructLayout CULL_PARAMS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_DOUBLE.withName("cam_x"),
        ValueLayout.JAVA_DOUBLE.withName("cam_y"),
        ValueLayout.JAVA_DOUBLE.withName("cam_z"),
        ValueLayout.JAVA_DOUBLE.withName("inflate_margin"),
        ValueLayout.JAVA_DOUBLE.withName("min_occlusion_dist_sq"),
        MemoryLayout.sequenceLayout(24, ValueLayout.JAVA_INT).withName("planes_f32_bits"),
        ValueLayout.JAVA_INT.withName("max_dda_steps"),
        ValueLayout.JAVA_INT.withName("flags"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_INT.withName("reserved")
    );

    public static final StructLayout CULL_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("candidates_tested"),
        ValueLayout.JAVA_LONG.withName("frustum_passed"),
        ValueLayout.JAVA_LONG.withName("occlusion_culled"),
        ValueLayout.JAVA_LONG.withName("dda_rays_cast"),
        ValueLayout.JAVA_LONG.withName("simd_vectors_evaluated")
    );

    public static final FunctionDescriptor FN_CULL_AABBS_FRUSTUM_OCCLUSION = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    static {
        verifyLayouts();
    }

    public static void verifyLayouts() {
        requireEq(16L, OPAQUE_SECTION_ENTRY_LAYOUT.byteSize(), "OpaqueSectionEntry size");
        requireEq(8L, OPAQUE_SECTION_ENTRY_LAYOUT.byteAlignment(), "OpaqueSectionEntry align");
        requireEq(0L, offset(OPAQUE_SECTION_ENTRY_LAYOUT, "section_key"), "OpaqueSectionEntry.section_key");
        requireEq(8L, offset(OPAQUE_SECTION_ENTRY_LAYOUT, "opaque_words_64"), "OpaqueSectionEntry.opaque_words_64");

        requireEq(152L, CULL_PARAMS_LAYOUT.byteSize(), "CullParams size");
        requireEq(8L, CULL_PARAMS_LAYOUT.byteAlignment(), "CullParams align");
        requireEq(0L, offset(CULL_PARAMS_LAYOUT, "cam_x"), "CullParams.cam_x");
        requireEq(8L, offset(CULL_PARAMS_LAYOUT, "cam_y"), "CullParams.cam_y");
        requireEq(16L, offset(CULL_PARAMS_LAYOUT, "cam_z"), "CullParams.cam_z");
        requireEq(24L, offset(CULL_PARAMS_LAYOUT, "inflate_margin"), "CullParams.inflate_margin");
        requireEq(32L, offset(CULL_PARAMS_LAYOUT, "min_occlusion_dist_sq"), "CullParams.min_occlusion_dist_sq");
        requireEq(40L, offset(CULL_PARAMS_LAYOUT, "planes_f32_bits"), "CullParams.planes_f32_bits");
        requireEq(136L, offset(CULL_PARAMS_LAYOUT, "max_dda_steps"), "CullParams.max_dda_steps");
        requireEq(140L, offset(CULL_PARAMS_LAYOUT, "flags"), "CullParams.flags");
        requireEq(144L, offset(CULL_PARAMS_LAYOUT, "fault_mode"), "CullParams.fault_mode");
        requireEq(148L, offset(CULL_PARAMS_LAYOUT, "reserved"), "CullParams.reserved");

        requireEq(40L, CULL_STATS_LAYOUT.byteSize(), "CullStats size");
        requireEq(8L, CULL_STATS_LAYOUT.byteAlignment(), "CullStats align");
        requireEq(0L, offset(CULL_STATS_LAYOUT, "candidates_tested"), "CullStats.candidates_tested");
        requireEq(8L, offset(CULL_STATS_LAYOUT, "frustum_passed"), "CullStats.frustum_passed");
        requireEq(16L, offset(CULL_STATS_LAYOUT, "occlusion_culled"), "CullStats.occlusion_culled");
        requireEq(24L, offset(CULL_STATS_LAYOUT, "dda_rays_cast"), "CullStats.dda_rays_cast");
        requireEq(32L, offset(CULL_STATS_LAYOUT, "simd_vectors_evaluated"), "CullStats.simd_vectors_evaluated");
    }

    private static long offset(StructLayout layout, String field) {
        return layout.byteOffset(PathElement.groupElement(field));
    }

    private static void requireEq(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError("Culling ABI layout mismatch on " + label + ": expected " + expected + ", got " + actual);
        }
    }

    private CullingLayouts() {}
}
