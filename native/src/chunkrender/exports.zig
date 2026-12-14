const std = @import("std");
const abi = @import("abi");

pub const ChunkRenderFaultMode = enum(u32) {
    none = 0,
    clear_visgraph = 1,
    invert_sort_order = 2,
};

pub const QuadSortMode = enum(u32) {
    distance_sq = 0,
    orthographic_z = 1,
};

pub const VisGraphConfig = extern struct {
    fault_mode: u32,
    flags: u32,
};

pub const QuadSortConfig = extern struct {
    quad_count: u32,
    sort_mode: u32,
    origin_x_bits: u32,
    origin_y_bits: u32,
    origin_z_bits: u32,
    index_bytes: u32,
    fault_mode: u32,
    flags: u32,
};

pub const ChunkRenderStats = extern struct {
    visgraphs_resolved: u64,
    bfs_voxels_visited: u64,
    sort_batches_executed: u64,
    quads_sorted: u64,
};

comptime {
    std.debug.assert(@sizeOf(VisGraphConfig) == 8);
    std.debug.assert(@offsetOf(VisGraphConfig, "fault_mode") == 0);
    std.debug.assert(@offsetOf(VisGraphConfig, "flags") == 4);

    std.debug.assert(@sizeOf(QuadSortConfig) == 32);
    std.debug.assert(@offsetOf(QuadSortConfig, "quad_count") == 0);
    std.debug.assert(@offsetOf(QuadSortConfig, "sort_mode") == 4);
    std.debug.assert(@offsetOf(QuadSortConfig, "origin_x_bits") == 8);
    std.debug.assert(@offsetOf(QuadSortConfig, "origin_y_bits") == 12);
    std.debug.assert(@offsetOf(QuadSortConfig, "origin_z_bits") == 16);
    std.debug.assert(@offsetOf(QuadSortConfig, "index_bytes") == 20);
    std.debug.assert(@offsetOf(QuadSortConfig, "fault_mode") == 24);
    std.debug.assert(@offsetOf(QuadSortConfig, "flags") == 28);

    std.debug.assert(@sizeOf(ChunkRenderStats) == 32);
    std.debug.assert(@offsetOf(ChunkRenderStats, "visgraphs_resolved") == 0);
    std.debug.assert(@offsetOf(ChunkRenderStats, "bfs_voxels_visited") == 8);
    std.debug.assert(@offsetOf(ChunkRenderStats, "sort_batches_executed") == 16);
    std.debug.assert(@offsetOf(ChunkRenderStats, "quads_sorted") == 24);
}

pub export fn anvil_visgraph_resolve(
    opaque_words_64: ?[*]const u64,
    cfg: ?*const VisGraphConfig,
    out_visibility_mask: ?[*]u64,
    out_stats: ?*ChunkRenderStats,
) callconv(.c) i32 {
    _ = out_stats;
    if (opaque_words_64 == null or cfg == null or out_visibility_mask == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    return @intFromEnum(abi.ErrorCode.fallback_required);
}

pub export fn anvil_decode_pulled_quad_centroids(
    section_buf_ptr: ?[*]const u8,
    section_buf_len: u32,
    quad_count: u32,
    face_stride_bytes: u32,
    baked_quad_stride_bytes: u32,
    out_centroids_f32_bits: ?[*]u32,
) callconv(.c) i32 {
    _ = section_buf_len;
    _ = quad_count;
    _ = face_stride_bytes;
    _ = baked_quad_stride_bytes;
    if (section_buf_ptr == null or out_centroids_f32_bits == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    return @intFromEnum(abi.ErrorCode.fallback_required);
}

pub export fn anvil_sort_translucent_quads(
    centroids_f32_bits: ?[*]const u32,
    cfg: ?*const QuadSortConfig,
    scratch_keys_u64: ?[*]u64,
    scratch_cap_u64: u32,
    out_index_bytes: ?[*]u8,
    out_index_cap_bytes: u32,
    out_stats: ?*ChunkRenderStats,
) callconv(.c) i32 {
    _ = scratch_cap_u64;
    _ = out_index_cap_bytes;
    _ = out_stats;
    if (centroids_f32_bits == null or cfg == null or scratch_keys_u64 == null or out_index_bytes == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    return @intFromEnum(abi.ErrorCode.fallback_required);
}
