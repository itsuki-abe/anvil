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

    public static final int ANVIL_OCCLUSION_FAULT_NONE = 0;
    public static final int ANVIL_OCCLUSION_FAULT_CULL_ALL_SECTIONS = 1;
    public static final int ANVIL_OCCLUSION_FAULT_DISABLE_SMART_CULL = 2;

    public static final long ANVIL_SEC_VIS_MASK_ALL = 0x0000000FFFFFFFFFL;
    static final long ANVIL_SEC_FLAG_CHUNK_LOADED = 1L << 36;
    static final long ANVIL_SEC_FLAG_EMPTY = 1L << 37;
    static final long ANVIL_SEC_FLAG_UNCOMPILED = 1L << 38;
    static final long ANVIL_SEC_FLAG_VALID = 1L << 39;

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

    static final StructLayout SECTION_GRAPH_CONFIG_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_DOUBLE.withName("cam_x"),
        ValueLayout.JAVA_DOUBLE.withName("cam_y"),
        ValueLayout.JAVA_DOUBLE.withName("cam_z"),
        ValueLayout.JAVA_DOUBLE.withName("frustum_cam_x"),
        ValueLayout.JAVA_DOUBLE.withName("frustum_cam_y"),
        ValueLayout.JAVA_DOUBLE.withName("frustum_cam_z"),
        ValueLayout.JAVA_INT.withName("cam_block_x"),
        ValueLayout.JAVA_INT.withName("cam_block_y"),
        ValueLayout.JAVA_INT.withName("cam_block_z"),
        ValueLayout.JAVA_INT.withName("center_sec_x"),
        ValueLayout.JAVA_INT.withName("center_sec_z"),
        ValueLayout.JAVA_INT.withName("min_sec_y"),
        ValueLayout.JAVA_INT.withName("max_sec_y"),
        ValueLayout.JAVA_INT.withName("view_distance"),
        ValueLayout.JAVA_INT.withName("min_block_y"),
        ValueLayout.JAVA_INT.withName("max_block_y"),
        ValueLayout.JAVA_INT.withName("smart_cull"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        MemoryLayout.sequenceLayout(4, ValueLayout.JAVA_INT).withName("view_vec_f32_bits"),
        MemoryLayout.sequenceLayout(24, ValueLayout.JAVA_INT).withName("planes_f32_bits")
    );

    static final StructLayout SECTION_GRAPH_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("traversals_executed"),
        ValueLayout.JAVA_LONG.withName("bfs_nodes_popped"),
        ValueLayout.JAVA_LONG.withName("octree_branches_tested"),
        ValueLayout.JAVA_LONG.withName("visible_sections_emitted"),
        ValueLayout.JAVA_LONG.withName("nearby_sections_emitted")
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

    static final FunctionDescriptor FN_SECTION_GRAPH_SCRATCH_BYTES = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT
    );

    static final FunctionDescriptor FN_TRAVERSE_SECTION_GRAPH = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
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

        requireEq(208L, SECTION_GRAPH_CONFIG_LAYOUT.byteSize(), "SectionGraphConfig size");
        requireEq(8L, SECTION_GRAPH_CONFIG_LAYOUT.byteAlignment(), "SectionGraphConfig align");
        requireEq(0L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "cam_x"), "SectionGraphConfig.cam_x");
        requireEq(8L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "cam_y"), "SectionGraphConfig.cam_y");
        requireEq(16L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "cam_z"), "SectionGraphConfig.cam_z");
        requireEq(24L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "frustum_cam_x"), "SectionGraphConfig.frustum_cam_x");
        requireEq(32L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "frustum_cam_y"), "SectionGraphConfig.frustum_cam_y");
        requireEq(40L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "frustum_cam_z"), "SectionGraphConfig.frustum_cam_z");
        requireEq(48L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "cam_block_x"), "SectionGraphConfig.cam_block_x");
        requireEq(52L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "cam_block_y"), "SectionGraphConfig.cam_block_y");
        requireEq(56L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "cam_block_z"), "SectionGraphConfig.cam_block_z");
        requireEq(60L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "center_sec_x"), "SectionGraphConfig.center_sec_x");
        requireEq(64L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "center_sec_z"), "SectionGraphConfig.center_sec_z");
        requireEq(68L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "min_sec_y"), "SectionGraphConfig.min_sec_y");
        requireEq(72L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "max_sec_y"), "SectionGraphConfig.max_sec_y");
        requireEq(76L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "view_distance"), "SectionGraphConfig.view_distance");
        requireEq(80L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "min_block_y"), "SectionGraphConfig.min_block_y");
        requireEq(84L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "max_block_y"), "SectionGraphConfig.max_block_y");
        requireEq(88L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "smart_cull"), "SectionGraphConfig.smart_cull");
        requireEq(92L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "fault_mode"), "SectionGraphConfig.fault_mode");
        requireEq(96L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "view_vec_f32_bits"), "SectionGraphConfig.view_vec_f32_bits");
        requireEq(112L, offset(SECTION_GRAPH_CONFIG_LAYOUT, "planes_f32_bits"), "SectionGraphConfig.planes_f32_bits");

        requireEq(40L, SECTION_GRAPH_STATS_LAYOUT.byteSize(), "SectionGraphStats size");
        requireEq(8L, SECTION_GRAPH_STATS_LAYOUT.byteAlignment(), "SectionGraphStats align");
        requireEq(0L, offset(SECTION_GRAPH_STATS_LAYOUT, "traversals_executed"), "SectionGraphStats.traversals_executed");
        requireEq(8L, offset(SECTION_GRAPH_STATS_LAYOUT, "bfs_nodes_popped"), "SectionGraphStats.bfs_nodes_popped");
        requireEq(16L, offset(SECTION_GRAPH_STATS_LAYOUT, "octree_branches_tested"), "SectionGraphStats.octree_branches_tested");
        requireEq(24L, offset(SECTION_GRAPH_STATS_LAYOUT, "visible_sections_emitted"), "SectionGraphStats.visible_sections_emitted");
        requireEq(32L, offset(SECTION_GRAPH_STATS_LAYOUT, "nearby_sections_emitted"), "SectionGraphStats.nearby_sections_emitted");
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
