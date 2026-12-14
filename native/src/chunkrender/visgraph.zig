const std = @import("std");
const abi = @import("abi");

pub const FULL_VISIBILITY_MASK: u64 = (@as(u64, 1) << 36) - 1;

pub const ChunkRenderFaultMode = enum(u32) {
    none = 0,
    clear_visgraph = 1,
    invert_sort_order = 2,

    pub fn fromRaw(raw: u32) ?ChunkRenderFaultMode {
        return switch (raw) {
            0 => .none,
            1 => .clear_visgraph,
            2 => .invert_sort_order,
            else => null,
        };
    }
};

pub const VisGraphConfig = extern struct {
    fault_mode: u32,
    flags: u32,
};

pub const ChunkRenderStats = extern struct {
    visgraphs_resolved: u64,
    bfs_voxels_visited: u64,
    sort_batches_executed: u64,
    quads_sorted: u64,
};

pub const BOUNDARY_MASKS: [64]u64 = blk: {
    @setEvalBranchQuota(20000);
    var masks: [64]u64 = [_]u64{0} ** 64;
    var count: usize = 0;
    for (0..64) |w| {
        var word: u64 = 0;
        for (0..64) |b| {
            const idx = (w << 6) | b;
            const x = idx & 15;
            const z = (idx >> 4) & 15;
            const y = (idx >> 8) & 15;
            if (x == 0 or x == 15 or y == 0 or y == 15 or z == 0 or z == 15) {
                word |= (@as(u64, 1) << @intCast(b));
                count += 1;
            }
        }
        masks[w] = word;
    }
    std.debug.assert(count == 1352);
    break :blk masks;
};

const EDGE_FACE_LUT: [4096]u8 = blk: {
    @setEvalBranchQuota(20000);
    var lut: [4096]u8 = [_]u8{0} ** 4096;
    for (0..4096) |idx| {
        const x = idx & 15;
        const z = (idx >> 4) & 15;
        const y = (idx >> 8) & 15;
        var m: u8 = 0;
        if (y == 0) m |= (1 << 0) else if (y == 15) m |= (1 << 1);
        if (z == 0) m |= (1 << 2) else if (z == 15) m |= (1 << 3);
        if (x == 0) m |= (1 << 4) else if (x == 15) m |= (1 << 5);
        lut[idx] = m;
    }
    break :blk lut;
};

const OUTER_PRODUCT_LUT: [64]u64 = blk: {
    var lut: [64]u64 = [_]u64{0} ** 64;
    for (0..64) |m| {
        var prod: u64 = 0;
        for (0..6) |d2| {
            if ((m & (@as(usize, 1) << @intCast(d2))) != 0) {
                prod |= (@as(u64, m) << @intCast(d2 * 6));
            }
        }
        lut[m] = prod;
    }
    break :blk lut;
};

pub fn resolveVisGraph(
    opaque_words: *const [64]u64,
    cfg: VisGraphConfig,
    out_visibility_mask: *u64,
    out_stats: ?*ChunkRenderStats,
) abi.ErrorCode {
    const fault = ChunkRenderFaultMode.fromRaw(cfg.fault_mode) orelse return .invalid_arg;

    if (fault == .clear_visgraph) {
        out_visibility_mask.* = 0;
        if (out_stats) |st| {
            st.* = .{
                .visgraphs_resolved = 1,
                .bfs_voxels_visited = 0,
                .sort_batches_executed = 0,
                .quads_sorted = 0,
            };
        }
        return .ok;
    }

    var opaque_count: u32 = 0;
    for (opaque_words) |w| {
        opaque_count += @popCount(w);
    }

    if (opaque_count < 256) {
        out_visibility_mask.* = FULL_VISIBILITY_MASK;
        if (out_stats) |st| {
            st.* = .{
                .visgraphs_resolved = 1,
                .bfs_voxels_visited = 0,
                .sort_batches_executed = 0,
                .quads_sorted = 0,
            };
        }
        return .ok;
    }

    if (opaque_count >= 4096) {
        out_visibility_mask.* = 0;
        if (out_stats) |st| {
            st.* = .{
                .visgraphs_resolved = 1,
                .bfs_voxels_visited = 0,
                .sort_batches_executed = 0,
                .quads_sorted = 0,
            };
        }
        return .ok;
    }

    var visited: [64]u64 = opaque_words.*;
    var queue: [4096]u16 = undefined;
    var vis_mask: u64 = 0;
    var total_visited: u64 = 0;

    for (0..64) |w_idx| {
        while (true) {
            const open_boundary = (~visited[w_idx]) & BOUNDARY_MASKS[w_idx];
            if (open_boundary == 0) break;

            const seed_bit: u6 = @intCast(@ctz(open_boundary));
            visited[w_idx] |= (@as(u64, 1) << seed_bit);
            const seed_idx: u16 = @intCast((w_idx << 6) | @as(usize, seed_bit));

            var head: usize = 0;
            var tail: usize = 1;
            queue[0] = seed_idx;
            var face_mask: u8 = 0;

            while (head < tail) {
                const cur: usize = queue[head];
                head += 1;
                face_mask |= EDGE_FACE_LUT[cur];

                if ((cur & 15) > 0) {
                    const nb = cur - 1;
                    const nw = nb >> 6;
                    const nbit = @as(u64, 1) << @as(u6, @truncate(nb));
                    if ((visited[nw] & nbit) == 0) {
                        visited[nw] |= nbit;
                        queue[tail] = @intCast(nb);
                        tail += 1;
                    }
                }
                if ((cur & 15) < 15) {
                    const nb = cur + 1;
                    const nw = nb >> 6;
                    const nbit = @as(u64, 1) << @as(u6, @truncate(nb));
                    if ((visited[nw] & nbit) == 0) {
                        visited[nw] |= nbit;
                        queue[tail] = @intCast(nb);
                        tail += 1;
                    }
                }
                if ((cur & 0xF0) > 0) {
                    const nb = cur - 16;
                    const nw = nb >> 6;
                    const nbit = @as(u64, 1) << @as(u6, @truncate(nb));
                    if ((visited[nw] & nbit) == 0) {
                        visited[nw] |= nbit;
                        queue[tail] = @intCast(nb);
                        tail += 1;
                    }
                }
                if ((cur & 0xF0) < 0xF0) {
                    const nb = cur + 16;
                    const nw = nb >> 6;
                    const nbit = @as(u64, 1) << @as(u6, @truncate(nb));
                    if ((visited[nw] & nbit) == 0) {
                        visited[nw] |= nbit;
                        queue[tail] = @intCast(nb);
                        tail += 1;
                    }
                }
                if (cur >= 256) {
                    const nb = cur - 256;
                    const nw = nb >> 6;
                    const nbit = @as(u64, 1) << @as(u6, @truncate(nb));
                    if ((visited[nw] & nbit) == 0) {
                        visited[nw] |= nbit;
                        queue[tail] = @intCast(nb);
                        tail += 1;
                    }
                }
                if (cur < 3840) {
                    const nb = cur + 256;
                    const nw = nb >> 6;
                    const nbit = @as(u64, 1) << @as(u6, @truncate(nb));
                    if ((visited[nw] & nbit) == 0) {
                        visited[nw] |= nbit;
                        queue[tail] = @intCast(nb);
                        tail += 1;
                    }
                }
            }

            total_visited += tail;
            vis_mask |= OUTER_PRODUCT_LUT[face_mask];
            if (vis_mask == FULL_VISIBILITY_MASK) {
                out_mask: {
                    out_visibility_mask.* = vis_mask;
                    if (out_stats) |st| {
                        st.* = .{
                            .visgraphs_resolved = 1,
                            .bfs_voxels_visited = total_visited,
                            .sort_batches_executed = 0,
                            .quads_sorted = 0,
                        };
                    }
                    break :out_mask;
                }
                return .ok;
            }
        }
    }

    out_visibility_mask.* = vis_mask;
    if (out_stats) |st| {
        st.* = .{
            .visgraphs_resolved = 1,
            .bfs_voxels_visited = total_visited,
            .sort_batches_executed = 0,
            .quads_sorted = 0,
        };
    }
    return .ok;
}

test "visgraph 255 vs 256 threshold boundary and isolated corner face self-pair" {
    var words: [64]u64 = [_]u64{0} ** 64;
    for (0..255) |i| {
        words[i >> 6] |= (@as(u64, 1) << @as(u6, @truncate(i)));
    }
    var mask: u64 = 0;
    try std.testing.expectEqual(
        abi.ErrorCode.ok,
        resolveVisGraph(&words, .{ .fault_mode = 0, .flags = 0 }, &mask, null),
    );
    try std.testing.expectEqual(FULL_VISIBILITY_MASK, mask);

    words = [_]u64{0xFFFF_FFFF_FFFF_FFFF} ** 64;
    const north_pocket: usize = 5 | (0 << 4) | (5 << 8);
    words[north_pocket >> 6] &= ~(@as(u64, 1) << @as(u6, @truncate(north_pocket)));
    try std.testing.expectEqual(
        abi.ErrorCode.ok,
        resolveVisGraph(&words, .{ .fault_mode = 0, .flags = 0 }, &mask, null),
    );
    try std.testing.expectEqual(@as(u64, 1) << (2 + 2 * 6), mask);
}
