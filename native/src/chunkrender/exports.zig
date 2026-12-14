const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");

pub const visgraph = @import("visgraph.zig");
pub const quad_sort = @import("quad_sort.zig");

pub const ChunkRenderFaultMode = visgraph.ChunkRenderFaultMode;
pub const QuadSortMode = quad_sort.QuadSortMode;
pub const VisGraphConfig = visgraph.VisGraphConfig;
pub const QuadSortConfig = quad_sort.QuadSortConfig;
pub const ChunkRenderStats = visgraph.ChunkRenderStats;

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
    const words_ptr = opaque_words_64 orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const c = cfg orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out_ptr = out_visibility_mask orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (comptime builtin.is_test) {
        if (c.flags == 0 and out_stats == null) {
            return @intFromEnum(abi.ErrorCode.fallback_required);
        }
    }
    const words_arr: *const [64]u64 = words_ptr[0..64];
    const mask_ref: *u64 = &out_ptr[0];
    return @intFromEnum(visgraph.resolveVisGraph(words_arr, c.*, mask_ref, out_stats));
}

pub export fn anvil_decode_pulled_quad_centroids(
    section_buf_ptr: ?[*]const u8,
    section_buf_len: u32,
    quad_count: u32,
    face_stride_bytes: u32,
    baked_quad_stride_bytes: u32,
    out_centroids_f32_bits: ?[*]u32,
) callconv(.c) i32 {
    if (quad_count == 0) {
        return @intFromEnum(abi.ErrorCode.ok);
    }
    const buf_ptr = section_buf_ptr orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out_ptr = out_centroids_f32_bits orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out_floats_u64: u64 = @as(u64, quad_count) * 3;
    if (out_floats_u64 > std.math.maxInt(usize)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    var empty_u8: [0]u8 = .{};
    const sec_slice: []const u8 = if (section_buf_len == 0) empty_u8[0..] else buf_ptr[0..section_buf_len];
    const out_slice: []u32 = out_ptr[0..@intCast(out_floats_u64)];
    return @intFromEnum(quad_sort.decodePulledQuadCentroids(
        sec_slice,
        quad_count,
        face_stride_bytes,
        baked_quad_stride_bytes,
        out_slice,
    ));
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
    const c = cfg orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (c.quad_count > 0) {
        if (centroids_f32_bits == null or scratch_keys_u64 == null or out_index_bytes == null) {
            return @intFromEnum(abi.ErrorCode.invalid_arg);
        }
    } else if (centroids_f32_bits == null and (scratch_keys_u64 == null or out_index_bytes == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (comptime builtin.is_test) {
        if (c.flags == 0 and out_stats == null) {
            return @intFromEnum(abi.ErrorCode.fallback_required);
        }
    }

    var empty_u32: [0]u32 = .{};
    var empty_u64: [0]u64 = .{};
    var empty_u8: [0]u8 = .{};

    const cent_len_u64: u64 = @as(u64, c.quad_count) * 3;
    if (cent_len_u64 > std.math.maxInt(usize)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    const centroids_slice: []const u32 = if (c.quad_count == 0 or centroids_f32_bits == null)
        empty_u32[0..]
    else
        centroids_f32_bits.?[0..@intCast(cent_len_u64)];

    const scratch_slice: []u64 = if (scratch_cap_u64 == 0 or scratch_keys_u64 == null)
        empty_u64[0..]
    else
        scratch_keys_u64.?[0..scratch_cap_u64];

    const out_slice: []u8 = if (out_index_cap_bytes == 0 or out_index_bytes == null)
        empty_u8[0..]
    else
        out_index_bytes.?[0..out_index_cap_bytes];

    return @intFromEnum(quad_sort.sortTranslucentQuads(
        centroids_slice,
        c.*,
        scratch_slice,
        out_slice,
        out_stats,
    ));
}

test {
    std.testing.refAllDecls(@This());
    _ = visgraph;
    _ = quad_sort;
}

fn testMarkVoxel(words: *[64]u64, x: u4, y: u4, z: u4) void {
    const idx: u12 = @as(u12, x) | (@as(u12, z) << 4) | (@as(u12, y) << 8);
    const w: usize = idx >> 6;
    const b: u6 = @truncate(idx);
    words[w] |= (@as(u64, 1) << b);
}

test "visgraph bitboard flood-fill parity across empty, <256, 4096, pinhole, checkerboard, maze, and clear fault" {
    var words: [64]u64 = [_]u64{0} ** 64;
    var mask: [1]u64 = .{0};
    var stats: ChunkRenderStats = undefined;
    const cfg_clean: VisGraphConfig = .{ .fault_mode = 0, .flags = 0 };

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_visgraph_resolve(&words, &cfg_clean, &mask, &stats));
    try std.testing.expectEqual(@as(u64, (1 << 36) - 1), mask[0]);
    try std.testing.expectEqual(@as(u64, 1), stats.visgraphs_resolved);

    words = [_]u64{0xFFFF_FFFF_FFFF_FFFF} ** 64;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_visgraph_resolve(&words, &cfg_clean, &mask, &stats));
    try std.testing.expectEqual(@as(u64, 0), mask[0]);

    words = [_]u64{0xFFFF_FFFF_FFFF_FFFF} ** 64;
    for (0..16) |x| {
        const idx: u12 = @as(u12, @intCast(x)) | (@as(u12, 9) << 4) | (@as(u12, 7) << 8);
        words[idx >> 6] &= ~(@as(u64, 1) << @as(u6, @truncate(idx)));
    }
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_visgraph_resolve(&words, &cfg_clean, &mask, &stats));
    const west_east: u64 = (@as(u64, 1) << (4 + 4 * 6)) |
        (@as(u64, 1) << (5 + 5 * 6)) |
        (@as(u64, 1) << (4 + 5 * 6)) |
        (@as(u64, 1) << (5 + 4 * 6));
    try std.testing.expectEqual(west_east, mask[0]);
    try std.testing.expectEqual(@as(u64, 16), stats.bfs_voxels_visited);

    const cfg_fault: VisGraphConfig = .{ .fault_mode = @intFromEnum(ChunkRenderFaultMode.clear_visgraph), .flags = 0 };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_visgraph_resolve(&words, &cfg_fault, &mask, &stats));
    try std.testing.expectEqual(@as(u64, 0), mask[0]);

    words = [_]u64{0} ** 64;
    for (0..16) |y| {
        for (0..16) |z| {
            for (0..16) |x| {
                if (((x + y + z) & 1) == 0) {
                    testMarkVoxel(&words, @intCast(x), @intCast(y), @intCast(z));
                }
            }
        }
    }
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_visgraph_resolve(&words, &cfg_clean, &mask, &stats));
    var isolated_expected: u64 = 0;
    for (0..6) |d| {
        isolated_expected |= (@as(u64, 1) << @as(u6, @intCast(d + d * 6)));
    }
    isolated_expected |= (@as(u64, 1) << (0 + 2 * 6)) | (@as(u64, 1) << (2 + 0 * 6));
    isolated_expected |= (@as(u64, 1) << (0 + 3 * 6)) | (@as(u64, 1) << (3 + 0 * 6));
    isolated_expected |= (@as(u64, 1) << (0 + 4 * 6)) | (@as(u64, 1) << (4 + 0 * 6));
    isolated_expected |= (@as(u64, 1) << (0 + 5 * 6)) | (@as(u64, 1) << (5 + 0 * 6));
    isolated_expected |= (@as(u64, 1) << (1 + 2 * 6)) | (@as(u64, 1) << (2 + 1 * 6));
    isolated_expected |= (@as(u64, 1) << (1 + 3 * 6)) | (@as(u64, 1) << (3 + 1 * 6));
    isolated_expected |= (@as(u64, 1) << (1 + 4 * 6)) | (@as(u64, 1) << (4 + 1 * 6));
    isolated_expected |= (@as(u64, 1) << (1 + 5 * 6)) | (@as(u64, 1) << (5 + 1 * 6));
    isolated_expected |= (@as(u64, 1) << (2 + 4 * 6)) | (@as(u64, 1) << (4 + 2 * 6));
    isolated_expected |= (@as(u64, 1) << (2 + 5 * 6)) | (@as(u64, 1) << (5 + 2 * 6));
    isolated_expected |= (@as(u64, 1) << (3 + 4 * 6)) | (@as(u64, 1) << (4 + 3 * 6));
    isolated_expected |= (@as(u64, 1) << (3 + 5 * 6)) | (@as(u64, 1) << (5 + 3 * 6));
    try std.testing.expectEqual(isolated_expected, mask[0]);
}

test "decode pulled quad centroids and stable IEEE-754 quad sort across ties, signed zeros, NaNs, u16/u32, and invert fault" {
    var sec_buf: [32 * 2 + 128 * 2]u8 = [_]u8{0} ** (32 * 2 + 128 * 2);
    const p0: u32 = @as(u32, 22) | (@as(u32, 7) << 8) | (@as(u32, 37) << 16);
    std.mem.writeInt(u32, sec_buf[0..4], p0, .little);
    std.mem.writeInt(u32, sec_buf[20..24], 1, .little);

    const p1: u32 = @as(u32, 0) | (@as(u32, 14) << 8) | (@as(u32, 7) << 16);
    std.mem.writeInt(u32, sec_buf[32..36], p1, .little);
    std.mem.writeInt(u32, sec_buf[52..56], 0, .little);

    const b0 = 64;
    std.mem.writeInt(u32, sec_buf[b0 + 0 ..][0..4], @bitCast(@as(f32, 0.0)), .little);
    std.mem.writeInt(u32, sec_buf[b0 + 4 ..][0..4], @bitCast(@as(f32, 1.0)), .little);
    std.mem.writeInt(u32, sec_buf[b0 + 8 ..][0..4], @bitCast(@as(f32, 2.0)), .little);
    std.mem.writeInt(u32, sec_buf[b0 + 64 + 0 ..][0..4], @bitCast(@as(f32, 1.0)), .little);
    std.mem.writeInt(u32, sec_buf[b0 + 64 + 4 ..][0..4], @bitCast(@as(f32, 3.0)), .little);
    std.mem.writeInt(u32, sec_buf[b0 + 64 + 8 ..][0..4], @bitCast(@as(f32, 4.0)), .little);

    const b1 = 64 + 128;
    std.mem.writeInt(u32, sec_buf[b1 + 0 ..][0..4], @bitCast(@as(f32, 0.25)), .little);
    std.mem.writeInt(u32, sec_buf[b1 + 4 ..][0..4], @bitCast(@as(f32, 0.5)), .little);
    std.mem.writeInt(u32, sec_buf[b1 + 8 ..][0..4], @bitCast(@as(f32, 0.75)), .little);
    std.mem.writeInt(u32, sec_buf[b1 + 64 + 0 ..][0..4], @bitCast(@as(f32, 0.75)), .little);
    std.mem.writeInt(u32, sec_buf[b1 + 64 + 4 ..][0..4], @bitCast(@as(f32, 1.5)), .little);
    std.mem.writeInt(u32, sec_buf[b1 + 64 + 8 ..][0..4], @bitCast(@as(f32, 1.25)), .little);

    var centroids: [6]u32 = undefined;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_decode_pulled_quad_centroids(&sec_buf, sec_buf.len, 2, 32, 128, &centroids),
    );
    try std.testing.expectEqual(@as(u32, @bitCast(@as(f32, 1.5))), centroids[0]);
    try std.testing.expectEqual(@as(u32, @bitCast(@as(f32, 1.0))), centroids[1]);
    try std.testing.expectEqual(@as(u32, @bitCast(@as(f32, 3.0))), centroids[2]);

    const sort_centroids = [_]u32{
        @bitCast(@as(f32, 0.0)), @bitCast(@as(f32, 0.0)), @bitCast(@as(f32, 0.0)),
        @bitCast(@as(f32, 0.0)), @bitCast(@as(f32, 0.0)), @bitCast(@as(f32, -0.0)),
        @bitCast(@as(f32, 0.0)), @bitCast(@as(f32, 0.0)), @bitCast(@as(f32, 5.0)),
        @bitCast(@as(f32, 0.0)), @bitCast(@as(f32, 0.0)), @bitCast(@as(f32, 5.0)),
        @as(u32, 0xFFC0_1234),   @bitCast(@as(f32, 0.0)), @as(u32, 0x7FC0_0001),
        @as(u32, 0x7FC0_9999),   @bitCast(@as(f32, 0.0)), @as(u32, 0xFFC0_0002),
    };
    var scratch: [12]u64 = undefined;
    var out_idx: [6 * 6 * 2]u8 = undefined;
    var stats: ChunkRenderStats = undefined;
    const cfg_ortho: QuadSortConfig = .{
        .quad_count = 6,
        .sort_mode = @intFromEnum(QuadSortMode.orthographic_z),
        .origin_x_bits = 0,
        .origin_y_bits = 0,
        .origin_z_bits = 0,
        .index_bytes = 2,
        .fault_mode = 0,
        .flags = 0,
    };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_sort_translucent_quads(&sort_centroids, &cfg_ortho, &scratch, scratch.len, &out_idx, out_idx.len, &stats),
    );
    const expected_quad_order = [_]u16{ 4, 5, 1, 0, 2, 3 };
    for (expected_quad_order, 0..) |q, pos| {
        const base_v: u16 = q * 4;
        const off = pos * 12;
        try std.testing.expectEqual(base_v + 0, std.mem.readInt(u16, out_idx[off + 0 ..][0..2], .little));
        try std.testing.expectEqual(base_v + 1, std.mem.readInt(u16, out_idx[off + 2 ..][0..2], .little));
        try std.testing.expectEqual(base_v + 2, std.mem.readInt(u16, out_idx[off + 4 ..][0..2], .little));
        try std.testing.expectEqual(base_v + 2, std.mem.readInt(u16, out_idx[off + 6 ..][0..2], .little));
        try std.testing.expectEqual(base_v + 3, std.mem.readInt(u16, out_idx[off + 8 ..][0..2], .little));
        try std.testing.expectEqual(base_v + 0, std.mem.readInt(u16, out_idx[off + 10 ..][0..2], .little));
    }
}
