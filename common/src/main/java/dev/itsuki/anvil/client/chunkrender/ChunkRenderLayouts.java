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
