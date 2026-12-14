const std = @import("std");
const abi = @import("abi");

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
    if (cfg == null or out_counts_4 == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (total_sections > 0 and section_states == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (scratch_cap_bytes > 0 and scratch_buf == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (out_cap > 0 and (out_visible_indices == null or
        out_nearby_indices == null or
        out_waiting_chunk_indices == null or
        out_empty_uncompiled_indices == null))
    {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    out_counts_4.?[0] = 0;
    out_counts_4.?[1] = 0;
    out_counts_4.?[2] = 0;
    out_counts_4.?[3] = 0;
    if (out_stats) |st| {
        st.* = std.mem.zeroes(SectionGraphStats);
    }
    return @intFromEnum(abi.ErrorCode.fallback_required);
}

test {
    std.testing.refAllDecls(@This());
}

test "occlusion_v4 stub computes saturating scratch bytes and validates pointers" {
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
