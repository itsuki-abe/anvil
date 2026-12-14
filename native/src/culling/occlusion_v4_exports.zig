const std = @import("std");
const abi = @import("abi");
pub const section_graph = @import("section_graph.zig");

pub const OcclusionFaultMode = enum(u32) {
    none = 0,
    cull_all_sections = 1,
    disable_smart_cull = 2,
};

pub const ANVIL_SEC_VIS_MASK_ALL: u64 = 0x0000000F_FFFFFFFF;
pub const ANVIL_SEC_FLAG_CHUNK_LOADED: u64 = @as(u64, 1) << 36;
pub const ANVIL_SEC_FLAG_EMPTY: u64 = @as(u64, 1) << 37;
pub const ANVIL_SEC_FLAG_UNCOMPILED: u64 = @as(u64, 1) << 38;
pub const ANVIL_SEC_FLAG_VALID: u64 = @as(u64, 1) << 39;

pub const SectionGraphConfig = extern struct {
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    frustum_cam_x: f64,
    frustum_cam_y: f64,
    frustum_cam_z: f64,
    cam_block_x: i32,
    cam_block_y: i32,
    cam_block_z: i32,
    center_sec_x: i32,
    center_sec_z: i32,
    min_sec_y: i32,
    max_sec_y: i32,
    view_distance: i32,
    min_block_y: i32,
    max_block_y: i32,
    smart_cull: u32,
    fault_mode: u32,
    view_vec_f32_bits: [4]u32,
    planes_f32_bits: [24]u32,
};

pub const SectionGraphStats = extern struct {
    traversals_executed: u64,
    bfs_nodes_popped: u64,
    octree_branches_tested: u64,
    visible_sections_emitted: u64,
    nearby_sections_emitted: u64,
};

comptime {
    std.debug.assert(@sizeOf(SectionGraphConfig) == 208);
    std.debug.assert(@alignOf(SectionGraphConfig) == 8);
    std.debug.assert(@offsetOf(SectionGraphConfig, "cam_x") == 0);
    std.debug.assert(@offsetOf(SectionGraphConfig, "cam_y") == 8);
    std.debug.assert(@offsetOf(SectionGraphConfig, "cam_z") == 16);
    std.debug.assert(@offsetOf(SectionGraphConfig, "frustum_cam_x") == 24);
    std.debug.assert(@offsetOf(SectionGraphConfig, "frustum_cam_y") == 32);
    std.debug.assert(@offsetOf(SectionGraphConfig, "frustum_cam_z") == 40);
    std.debug.assert(@offsetOf(SectionGraphConfig, "cam_block_x") == 48);
    std.debug.assert(@offsetOf(SectionGraphConfig, "cam_block_y") == 52);
    std.debug.assert(@offsetOf(SectionGraphConfig, "cam_block_z") == 56);
    std.debug.assert(@offsetOf(SectionGraphConfig, "center_sec_x") == 60);
    std.debug.assert(@offsetOf(SectionGraphConfig, "center_sec_z") == 64);
    std.debug.assert(@offsetOf(SectionGraphConfig, "min_sec_y") == 68);
    std.debug.assert(@offsetOf(SectionGraphConfig, "max_sec_y") == 72);
    std.debug.assert(@offsetOf(SectionGraphConfig, "view_distance") == 76);
    std.debug.assert(@offsetOf(SectionGraphConfig, "min_block_y") == 80);
    std.debug.assert(@offsetOf(SectionGraphConfig, "max_block_y") == 84);
    std.debug.assert(@offsetOf(SectionGraphConfig, "smart_cull") == 88);
    std.debug.assert(@offsetOf(SectionGraphConfig, "fault_mode") == 92);
    std.debug.assert(@offsetOf(SectionGraphConfig, "view_vec_f32_bits") == 96);
    std.debug.assert(@offsetOf(SectionGraphConfig, "planes_f32_bits") == 112);

    std.debug.assert(@sizeOf(SectionGraphStats) == 40);
    std.debug.assert(@alignOf(SectionGraphStats) == 8);
    std.debug.assert(@offsetOf(SectionGraphStats, "traversals_executed") == 0);
    std.debug.assert(@offsetOf(SectionGraphStats, "bfs_nodes_popped") == 8);
    std.debug.assert(@offsetOf(SectionGraphStats, "octree_branches_tested") == 16);
    std.debug.assert(@offsetOf(SectionGraphStats, "visible_sections_emitted") == 24);
    std.debug.assert(@offsetOf(SectionGraphStats, "nearby_sections_emitted") == 32);
}

pub export fn anvil_section_graph_scratch_bytes(total_sections: u32) callconv(.c) u32 {
    return total_sections *| 128 +| 8192;
}

pub export fn anvil_traverse_section_graph(
    cfg: ?*const SectionGraphConfig,
    section_states: ?[*]const u64,
    total_sections: u32,
    scratch_buf: ?[*]u8,
    scratch_cap_bytes: u32,
    out_visible_indices: ?[*]u32,
    out_nearby_indices: ?[*]u32,
    out_waiting_chunk_indices: ?[*]u32,
    out_empty_uncompiled_indices: ?[*]u32,
    out_cap: u32,
    out_counts_4: ?[*]u32,
    out_stats: ?*SectionGraphStats,
) callconv(.c) i32 {
    return section_graph.traverseSectionGraph(
        cfg,
        section_states,
        total_sections,
        scratch_buf,
        scratch_cap_bytes,
        out_visible_indices,
        out_nearby_indices,
        out_waiting_chunk_indices,
        out_empty_uncompiled_indices,
        out_cap,
        out_counts_4,
        out_stats,
    );
}

fn testF32Bits(v: f32) u32 {
    return @bitCast(v);
}

fn testWidePlusZPlanes() [24]u32 {
    return .{
        testF32Bits(1.0),  testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(256.0),
        testF32Bits(-1.0), testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(256.0),
        testF32Bits(0.0),  testF32Bits(1.0),  testF32Bits(0.0),  testF32Bits(256.0),
        testF32Bits(0.0),  testF32Bits(-1.0), testF32Bits(0.0),  testF32Bits(256.0),
        testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(1.0),  testF32Bits(0.0),
        testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(-1.0), testF32Bits(256.0),
    };
}

test {
    std.testing.refAllDecls(@This());
}

test "occlusion_v4 scratch bytes, pointer validation, and degenerate fallback" {
    try std.testing.expectEqual(@as(u32, 8192), anvil_section_graph_scratch_bytes(0));
    try std.testing.expectEqual(@as(u32, 64 * 128 + 8192), anvil_section_graph_scratch_bytes(64));
    try std.testing.expectEqual(std.math.maxInt(u32), anvil_section_graph_scratch_bytes(std.math.maxInt(u32)));

    const cfg: SectionGraphConfig = std.mem.zeroes(SectionGraphConfig);
    var states: [1]u64 = .{0};
    var scratch: [8320]u8 = [_]u8{0} ** 8320;
    var vis: [1]u32 = .{0};
    var near: [1]u32 = .{0};
    var wait: [1]u32 = .{0};
    var emp: [1]u32 = .{0};
    var counts: [4]u32 = .{ 1, 2, 3, 4 };

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil_traverse_section_graph(null, &states, 1, &scratch, 8320, &vis, &near, &wait, &emp, 1, &counts, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        anvil_traverse_section_graph(&cfg, &states, 1, &scratch, 8320, &vis, &near, &wait, &emp, 1, &counts, null),
    );
    try std.testing.expectEqual(@as(u32, 0), counts[0]);
}

test "section_graph bfs and octree frustum traversal occludes behind opaque wall and handles faults" {
    const r: i32 = 2;
    const min_sy: i32 = 0;
    const max_sy: i32 = 2;
    const size_xz: usize = 5;
    const size_y: usize = 3;
    const total: usize = size_xz * size_xz * size_y;

    var states: [total]u64 = [_]u64{ANVIL_SEC_VIS_MASK_ALL | ANVIL_SEC_FLAG_CHUNK_LOADED | ANVIL_SEC_FLAG_VALID} ** total;
    for (0..size_xz) |gx| {
        for (0..size_y) |gy| {
            const wall_idx = (@as(usize, 1) * size_y + gy) * size_xz + gx;
            states[wall_idx] = ANVIL_SEC_FLAG_CHUNK_LOADED | ANVIL_SEC_FLAG_VALID;
        }
    }

    var cfg: SectionGraphConfig = .{
        .cam_x = 8.5,
        .cam_y = 24.5,
        .cam_z = 8.5,
        .frustum_cam_x = 8.5,
        .frustum_cam_y = 24.5,
        .frustum_cam_z = 8.5,
        .cam_block_x = 8,
        .cam_block_y = 24,
        .cam_block_z = 8,
        .center_sec_x = 0,
        .center_sec_z = 0,
        .min_sec_y = min_sy,
        .max_sec_y = max_sy,
        .view_distance = r,
        .min_block_y = 0,
        .max_block_y = 48,
        .smart_cull = 1,
        .fault_mode = @intFromEnum(OcclusionFaultMode.none),
        .view_vec_f32_bits = .{ testF32Bits(0.0), testF32Bits(0.0), testF32Bits(1.0), testF32Bits(0.0) },
        .planes_f32_bits = testWidePlusZPlanes(),
    };

    var scratch: [32768]u8 align(64) = [_]u8{0} ** 32768;
    var vis: [total]u32 = undefined;
    var near: [total]u32 = undefined;
    var wait: [total]u32 = undefined;
    var emp: [total]u32 = undefined;
    var counts: [4]u32 = .{ 0, 0, 0, 0 };
    var stats: SectionGraphStats = undefined;

    const rc = anvil_traverse_section_graph(
        &cfg,
        &states,
        @intCast(total),
        &scratch,
        scratch.len,
        &vis,
        &near,
        &wait,
        &emp,
        @intCast(total),
        &counts,
        &stats,
    );
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), rc);
    try std.testing.expect(counts[0] > 0);
    const hidden_behind_wall = (@as(u32, 2) * @as(u32, size_y) + 1) * @as(u32, size_xz) + 0;
    for (vis[0..counts[0]]) |idx| {
        try std.testing.expect(idx != hidden_behind_wall);
    }

    cfg.fault_mode = @intFromEnum(OcclusionFaultMode.disable_smart_cull);
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_traverse_section_graph(&cfg, &states, @intCast(total), &scratch, scratch.len, &vis, &near, &wait, &emp, @intCast(total), &counts, &stats),
    );
    var found_behind_wall = false;
    for (vis[0..counts[0]]) |idx| {
        if (idx == hidden_behind_wall) {
            found_behind_wall = true;
        }
    }
    try std.testing.expect(found_behind_wall);
}
