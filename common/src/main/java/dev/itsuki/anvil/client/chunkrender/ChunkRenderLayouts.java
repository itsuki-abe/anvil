package dev.itsuki.anvil.client.chunkrender;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class ChunkRenderLayouts {
    public static final int ANVIL_CHUNK_FAULT_NONE = 0;
    public static final int ANVIL_CHUNK_FAULT_CLEAR_VISGRAPH = 1;
    public static final int ANVIL_CHUNK_FAULT_INVERT_SORT_ORDER = 2;

    public static final int ANVIL_SORT_DISTANCE_SQ = 0;
    public static final int ANVIL_SORT_ORTHOGRAPHIC_Z = 1;

    public static final int ANVIL_SORT_FLAG_USE_FMA = 1;

    public static final int VISGRAPH_WORD_COUNT = 64;
    public static final long FULL_VISIBILITY_MASK = (1L << 36) - 1L;
    public static final long SIMD_BYTE_ALIGNMENT = 64L;

    public static final int ANVIL_MESH_GRID_DIM = 20;
    public static final int ANVIL_MESH_GRID_VOLUME = 8000;

    public static final short ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE = 1;
    public static final short ANVIL_VOXEL_FLAG_SOLID_RENDER = 2;
    public static final short ANVIL_VOXEL_FLAG_COLLISION_FULL_BLOCK = 4;
    public static final short ANVIL_VOXEL_FLAG_EMISSIVE = 8;
    public static final int ANVIL_VOXEL_OPAQUE_FACE_SHIFT = 4;
    public static final short ANVIL_VOXEL_FLAG_LEAVES = 1024;
    public static final short ANVIL_VOXEL_FLAG_GLASS_LIKE = 2048;

    public static final int ANVIL_MESH_LIGHTER_VANILLA = 0;
    public static final int ANVIL_MESH_LIGHTER_NEOFORGE_ENHANCED = 1;
    public static final int ANVIL_MESH_LIGHTER_FABRIC_INDIGO = 2;

    public static final int ANVIL_MESH_FAULT_NONE = 0;
    public static final int ANVIL_MESH_FAULT_FLAT_FULLBRIGHT_AO = 1;
    public static final int ANVIL_MESH_FAULT_CULL_ALL_FACES = 2;

    public static final int ANVIL_QUAD_FLAG_USE_AO = 1;
    public static final int ANVIL_QUAD_FLAG_HAS_CULL_DIR = 2;
    public static final int ANVIL_QUAD_FLAG_PRECHECKED_VISIBLE = 4;
    public static final int ANVIL_QUAD_FLAG_SKIP_FAST_CULL = 8;

    public static final int ANVIL_MESH_CFG_FLAG_RAW_LIGHT_MSB = 1;
    public static final int ANVIL_MESH_CFG_FLAG_BUCKET_FACES = 2;
    public static final int ANVIL_MESH_CFG_FLAG_LIGHTWEIGHT_CULL = 4;
    public static final int ANVIL_QUAD_EXT_FLAT_USE_CULL_POS = 0x100;
    public static final int ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE = 0x200;
    public static final int ANVIL_QUAD_EXT_NO_NOMINAL_DIR = 0x400;
    public static final int ANVIL_QUAD_EXT_UNBUCKETED = 0x800;
    public static final int ANVIL_QUAD_EXT2_PRELIT_FLUID = 0x8000_0000;
    public static final int ANVIL_MESH_BUCKET_COUNT = 7;
    public static final int ANVIL_MESH_EMITTED_BUCKETED_LEN = 17;

    public static final StructLayout VISGRAPH_CONFIG_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_INT.withName("flags")
    );

    public static final StructLayout QUAD_SORT_CONFIG_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("quad_count"),
        ValueLayout.JAVA_INT.withName("sort_mode"),
        ValueLayout.JAVA_INT.withName("origin_x_bits"),
        ValueLayout.JAVA_INT.withName("origin_y_bits"),
        ValueLayout.JAVA_INT.withName("origin_z_bits"),
        ValueLayout.JAVA_INT.withName("index_bytes"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_INT.withName("flags")
    );

    public static final StructLayout CHUNK_RENDER_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("visgraphs_resolved"),
        ValueLayout.JAVA_LONG.withName("bfs_voxels_visited"),
        ValueLayout.JAVA_LONG.withName("sort_batches_executed"),
        ValueLayout.JAVA_LONG.withName("quads_sorted")
    );

    public static final StructLayout MESH_QUAD_INPUT_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_BYTE.withName("local_x"),
        ValueLayout.JAVA_BYTE.withName("local_y"),
        ValueLayout.JAVA_BYTE.withName("local_z"),
        ValueLayout.JAVA_BYTE.withName("nominal_dir"),
        ValueLayout.JAVA_BYTE.withName("cull_dir"),
        ValueLayout.JAVA_BYTE.withName("shade_dir"),
        ValueLayout.JAVA_BYTE.withName("layer_id"),
        ValueLayout.JAVA_BYTE.withName("light_emission"),
        ValueLayout.JAVA_INT.withName("quad_flags"),
        ValueLayout.JAVA_INT.withName("tint_color_argb"),
        ValueLayout.JAVA_INT.withName("baked_quad_slot"),
        ValueLayout.JAVA_INT.withName("pos_x_f32_bits"),
        ValueLayout.JAVA_INT.withName("pos_y_f32_bits"),
        ValueLayout.JAVA_INT.withName("pos_z_f32_bits"),
        MemoryLayout.sequenceLayout(12, ValueLayout.JAVA_INT).withName("vert_xyz_f32_bits"),
        ValueLayout.JAVA_INT.withName("reserved0"),
        ValueLayout.JAVA_INT.withName("reserved1")
    );

    public static final StructLayout MESH_SECTION_CONFIG_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("lighter_mode"),
        MemoryLayout.sequenceLayout(6, ValueLayout.JAVA_INT).withName("cardinal_shade_f32_bits"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_INT.withName("flags"),
        ValueLayout.JAVA_INT.withName("quad_count"),
        MemoryLayout.sequenceLayout(3, ValueLayout.JAVA_INT).withName("max_faces_per_layer"),
        ValueLayout.JAVA_INT.withName("reserved")
    );

    public static final StructLayout MESH_SECTION_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("sections_compiled"),
        ValueLayout.JAVA_LONG.withName("quads_input"),
        ValueLayout.JAVA_LONG.withName("quads_culled"),
        ValueLayout.JAVA_LONG.withName("quads_emitted"),
        ValueLayout.JAVA_LONG.withName("ao_quads_lit"),
        ValueLayout.JAVA_LONG.withName("simd_batches_evaluated")
    );

    public static final FunctionDescriptor FN_VISGRAPH_RESOLVE = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_DECODE_PULLED_QUAD_CENTROIDS = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_SORT_TRANSLUCENT_QUADS = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_MESH_COMPILE_SECTION_QUADS = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    static {
        verifyLayouts();
    }

    public static void verifyLayouts() {
        requireEq(8L, VISGRAPH_CONFIG_LAYOUT.byteSize(), "AnvilVisGraphConfig size");
        requireEq(4L, VISGRAPH_CONFIG_LAYOUT.byteAlignment(), "AnvilVisGraphConfig align");
        requireEq(0L, offset(VISGRAPH_CONFIG_LAYOUT, "fault_mode"), "AnvilVisGraphConfig.fault_mode");
        requireEq(4L, offset(VISGRAPH_CONFIG_LAYOUT, "flags"), "AnvilVisGraphConfig.flags");

        requireEq(32L, QUAD_SORT_CONFIG_LAYOUT.byteSize(), "AnvilQuadSortConfig size");
        requireEq(4L, QUAD_SORT_CONFIG_LAYOUT.byteAlignment(), "AnvilQuadSortConfig align");
        requireEq(0L, offset(QUAD_SORT_CONFIG_LAYOUT, "quad_count"), "AnvilQuadSortConfig.quad_count");
        requireEq(4L, offset(QUAD_SORT_CONFIG_LAYOUT, "sort_mode"), "AnvilQuadSortConfig.sort_mode");
        requireEq(8L, offset(QUAD_SORT_CONFIG_LAYOUT, "origin_x_bits"), "AnvilQuadSortConfig.origin_x_bits");
        requireEq(12L, offset(QUAD_SORT_CONFIG_LAYOUT, "origin_y_bits"), "AnvilQuadSortConfig.origin_y_bits");
        requireEq(16L, offset(QUAD_SORT_CONFIG_LAYOUT, "origin_z_bits"), "AnvilQuadSortConfig.origin_z_bits");
        requireEq(20L, offset(QUAD_SORT_CONFIG_LAYOUT, "index_bytes"), "AnvilQuadSortConfig.index_bytes");
        requireEq(24L, offset(QUAD_SORT_CONFIG_LAYOUT, "fault_mode"), "AnvilQuadSortConfig.fault_mode");
        requireEq(28L, offset(QUAD_SORT_CONFIG_LAYOUT, "flags"), "AnvilQuadSortConfig.flags");

        requireEq(32L, CHUNK_RENDER_STATS_LAYOUT.byteSize(), "AnvilChunkRenderStats size");
        requireEq(8L, CHUNK_RENDER_STATS_LAYOUT.byteAlignment(), "AnvilChunkRenderStats align");
        requireEq(0L, offset(CHUNK_RENDER_STATS_LAYOUT, "visgraphs_resolved"), "AnvilChunkRenderStats.visgraphs_resolved");
        requireEq(8L, offset(CHUNK_RENDER_STATS_LAYOUT, "bfs_voxels_visited"), "AnvilChunkRenderStats.bfs_voxels_visited");
        requireEq(16L, offset(CHUNK_RENDER_STATS_LAYOUT, "sort_batches_executed"), "AnvilChunkRenderStats.sort_batches_executed");
        requireEq(24L, offset(CHUNK_RENDER_STATS_LAYOUT, "quads_sorted"), "AnvilChunkRenderStats.quads_sorted");

        requireEq((long) ANVIL_MESH_GRID_VOLUME, (long) ANVIL_MESH_GRID_DIM * ANVIL_MESH_GRID_DIM * ANVIL_MESH_GRID_DIM, "ANVIL_MESH_GRID_VOLUME");
        requireEq(88L, MESH_QUAD_INPUT_LAYOUT.byteSize(), "AnvilMeshQuadInput size");
        requireEq(4L, MESH_QUAD_INPUT_LAYOUT.byteAlignment(), "AnvilMeshQuadInput align");
        requireEq(0L, offset(MESH_QUAD_INPUT_LAYOUT, "local_x"), "AnvilMeshQuadInput.local_x");
        requireEq(1L, offset(MESH_QUAD_INPUT_LAYOUT, "local_y"), "AnvilMeshQuadInput.local_y");
        requireEq(2L, offset(MESH_QUAD_INPUT_LAYOUT, "local_z"), "AnvilMeshQuadInput.local_z");
        requireEq(3L, offset(MESH_QUAD_INPUT_LAYOUT, "nominal_dir"), "AnvilMeshQuadInput.nominal_dir");
        requireEq(4L, offset(MESH_QUAD_INPUT_LAYOUT, "cull_dir"), "AnvilMeshQuadInput.cull_dir");
        requireEq(5L, offset(MESH_QUAD_INPUT_LAYOUT, "shade_dir"), "AnvilMeshQuadInput.shade_dir");
        requireEq(6L, offset(MESH_QUAD_INPUT_LAYOUT, "layer_id"), "AnvilMeshQuadInput.layer_id");
        requireEq(7L, offset(MESH_QUAD_INPUT_LAYOUT, "light_emission"), "AnvilMeshQuadInput.light_emission");
        requireEq(8L, offset(MESH_QUAD_INPUT_LAYOUT, "quad_flags"), "AnvilMeshQuadInput.quad_flags");
        requireEq(12L, offset(MESH_QUAD_INPUT_LAYOUT, "tint_color_argb"), "AnvilMeshQuadInput.tint_color_argb");
        requireEq(16L, offset(MESH_QUAD_INPUT_LAYOUT, "baked_quad_slot"), "AnvilMeshQuadInput.baked_quad_slot");
        requireEq(20L, offset(MESH_QUAD_INPUT_LAYOUT, "pos_x_f32_bits"), "AnvilMeshQuadInput.pos_x_f32_bits");
        requireEq(24L, offset(MESH_QUAD_INPUT_LAYOUT, "pos_y_f32_bits"), "AnvilMeshQuadInput.pos_y_f32_bits");
        requireEq(28L, offset(MESH_QUAD_INPUT_LAYOUT, "pos_z_f32_bits"), "AnvilMeshQuadInput.pos_z_f32_bits");
        requireEq(32L, offset(MESH_QUAD_INPUT_LAYOUT, "vert_xyz_f32_bits"), "AnvilMeshQuadInput.vert_xyz_f32_bits");
        requireEq(80L, offset(MESH_QUAD_INPUT_LAYOUT, "reserved0"), "AnvilMeshQuadInput.reserved0");
        requireEq(84L, offset(MESH_QUAD_INPUT_LAYOUT, "reserved1"), "AnvilMeshQuadInput.reserved1");

        requireEq(56L, MESH_SECTION_CONFIG_LAYOUT.byteSize(), "AnvilMeshSectionConfig size");
        requireEq(4L, MESH_SECTION_CONFIG_LAYOUT.byteAlignment(), "AnvilMeshSectionConfig align");
        requireEq(0L, offset(MESH_SECTION_CONFIG_LAYOUT, "lighter_mode"), "AnvilMeshSectionConfig.lighter_mode");
        requireEq(4L, offset(MESH_SECTION_CONFIG_LAYOUT, "cardinal_shade_f32_bits"), "AnvilMeshSectionConfig.cardinal_shade_f32_bits");
        requireEq(28L, offset(MESH_SECTION_CONFIG_LAYOUT, "fault_mode"), "AnvilMeshSectionConfig.fault_mode");
        requireEq(32L, offset(MESH_SECTION_CONFIG_LAYOUT, "flags"), "AnvilMeshSectionConfig.flags");
        requireEq(36L, offset(MESH_SECTION_CONFIG_LAYOUT, "quad_count"), "AnvilMeshSectionConfig.quad_count");
        requireEq(40L, offset(MESH_SECTION_CONFIG_LAYOUT, "max_faces_per_layer"), "AnvilMeshSectionConfig.max_faces_per_layer");
        requireEq(52L, offset(MESH_SECTION_CONFIG_LAYOUT, "reserved"), "AnvilMeshSectionConfig.reserved");

        requireEq(48L, MESH_SECTION_STATS_LAYOUT.byteSize(), "AnvilMeshSectionStats size");
        requireEq(8L, MESH_SECTION_STATS_LAYOUT.byteAlignment(), "AnvilMeshSectionStats align");
        requireEq(0L, offset(MESH_SECTION_STATS_LAYOUT, "sections_compiled"), "AnvilMeshSectionStats.sections_compiled");
        requireEq(8L, offset(MESH_SECTION_STATS_LAYOUT, "quads_input"), "AnvilMeshSectionStats.quads_input");
        requireEq(16L, offset(MESH_SECTION_STATS_LAYOUT, "quads_culled"), "AnvilMeshSectionStats.quads_culled");
        requireEq(24L, offset(MESH_SECTION_STATS_LAYOUT, "quads_emitted"), "AnvilMeshSectionStats.quads_emitted");
        requireEq(32L, offset(MESH_SECTION_STATS_LAYOUT, "ao_quads_lit"), "AnvilMeshSectionStats.ao_quads_lit");
        requireEq(40L, offset(MESH_SECTION_STATS_LAYOUT, "simd_batches_evaluated"), "AnvilMeshSectionStats.simd_batches_evaluated");
    }

    private static long offset(StructLayout layout, String field) {
        return layout.byteOffset(PathElement.groupElement(field));
    }

    private static void requireEq(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError("ChunkRender ABI layout mismatch on " + label + ": expected " + expected + ", got " + actual);
        }
    }

    private ChunkRenderLayouts() {}
}
