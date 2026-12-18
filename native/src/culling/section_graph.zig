const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");
const avx2_kernels = @import("avx2_kernels");
const cpu_features = @import("../spatial/cpu_features.zig");
const exports = @import("occlusion_v4_exports.zig");

const COORD_WORLD_LIMIT: f64 = 6.0e7;
const MIN_ADV_CULL_SEC_DIST: i32 = 3;
const CEILED_SECTION_DIAGONAL: f64 = 28.0;
const ADV_CULL_DIST_LIMIT: f64 = 60.0;
const ADV_CULL_DIST_SQ_LIMIT: f64 = 3600.0;
const NEARBY_CLOSE_DISTANCE: i32 = 32;
const MAX_FRUSTUM_OFFSET_STEPS: usize = 4096;

const NODE_VISITED_BIT: u16 = 0x1000;
const NODE_POPPED_BIT: u16 = 0x2000;
const CHILD_EMPTY: u32 = 0;
const CHILD_LEAF_BIT: u32 = 0x8000_0000;

const DIR_DX = [6]i32{ 0, 0, 0, 0, -1, 1 };
const DIR_DY = [6]i32{ -1, 1, 0, 0, 0, 0 };
const DIR_DZ = [6]i32{ 0, 0, -1, 1, 0, 0 };
const DIR_AXIS = [6]u2{ 1, 1, 2, 2, 0, 0 };

const AxisShifts = struct {
    x_shift: u3,
    y_shift: u3,
    z_shift: u3,
};

inline fn resolveAxisShifts(abs_x: i32, abs_y: i32, abs_z: i32) AxisShifts {
    if (abs_x > abs_y and abs_x > abs_z) {
        return if (abs_y > abs_z)
            .{ .x_shift = 4, .y_shift = 2, .z_shift = 1 }
        else
            .{ .x_shift = 4, .y_shift = 1, .z_shift = 2 };
    } else if (abs_y > abs_x and abs_y > abs_z) {
        return if (abs_x > abs_z)
            .{ .x_shift = 2, .y_shift = 4, .z_shift = 1 }
        else
            .{ .x_shift = 1, .y_shift = 4, .z_shift = 2 };
    } else {
        return if (abs_x > abs_y)
            .{ .x_shift = 2, .y_shift = 1, .z_shift = 4 }
        else
            .{ .x_shift = 1, .y_shift = 2, .z_shift = 4 };
    }
}

const FlatBranch = struct {
    min_x: i32,
    min_y: i32,
    min_z: i32,
    span: i32,
    children: [8]u32,
};

const SeedEntry = struct {
    dist_sq: f64,
    order: u32,
    idx: u32,
    packed_g: u32,
    src_dirs: u6,
    dirs: u6,
};

fn seedLessThan(_: void, a: SeedEntry, b: SeedEntry) bool {
    if (a.dist_sq != b.dist_sq) {
        return a.dist_sq < b.dist_sq;
    }
    return a.order < b.order;
}

const GridDesc = struct {
    size_xz: i32,
    size_y: i32,
    u_size_xz: u32,
    u_size_y: u32,
    min_sec_y: i32,
    max_sec_y: i32,
    lowest_x: i32,
    highest_x: i32,
    lowest_z: i32,
    highest_z: i32,
    base_gx: u32,
    base_gz: u32,

    inline fn init(center_sec_x: i32, center_sec_z: i32, view_distance: i32, min_sec_y: i32, max_sec_y: i32) GridDesc {
        const sxz: i32 = view_distance * 2 + 1;
        const sy: i32 = max_sec_y - min_sec_y + 1;
        const lx: i32 = center_sec_x - view_distance;
        const lz: i32 = center_sec_z - view_distance;
        return .{
            .size_xz = sxz,
            .size_y = sy,
            .u_size_xz = @intCast(sxz),
            .u_size_y = @intCast(sy),
            .min_sec_y = min_sec_y,
            .max_sec_y = max_sec_y,
            .lowest_x = lx,
            .highest_x = center_sec_x + view_distance,
            .lowest_z = lz,
            .highest_z = center_sec_z + view_distance,
            .base_gx = @intCast(@mod(lx, sxz)),
            .base_gz = @intCast(@mod(lz, sxz)),
        };
    }

    inline fn packGridCoords(gx: u32, gy: u32, gz: u32) u32 {
        return gx | (gy << 9) | (gz << 20);
    }

    inline fn indexInBounds(self: GridDesc, sx: i32, sy: i32, sz: i32) ?u32 {
        if (sy < self.min_sec_y or sy > self.max_sec_y or
            sx < self.lowest_x or sx > self.highest_x or
            sz < self.lowest_z or sz > self.highest_z)
        {
            return null;
        }
        const ox: u32 = @intCast(sx - self.lowest_x);
        const oz: u32 = @intCast(sz - self.lowest_z);
        const sum_x: u32 = self.base_gx + ox;
        const sum_z: u32 = self.base_gz + oz;
        const gx: u32 = if (sum_x >= self.u_size_xz) (sum_x - self.u_size_xz) else sum_x;
        const gy: u32 = @intCast(sy - self.min_sec_y);
        const gz: u32 = if (sum_z >= self.u_size_xz) (sum_z - self.u_size_xz) else sum_z;
        return (gz * self.u_size_y + gy) * self.u_size_xz + gx;
    }

    inline fn lookupValid(self: GridDesc, states: [*]const u64, sx: i32, sy: i32, sz: i32) ?u32 {
        const idx = self.indexInBounds(sx, sy, sz) orelse return null;
        if ((states[idx] & exports.ANVIL_SEC_FLAG_VALID) == 0) {
            return null;
        }
        return idx;
    }

    inline fn lookupValidPacked(self: GridDesc, states: [*]const u64, sx: i32, sy: i32, sz: i32) ?struct { idx: u32, packed_g: u32 } {
        if (sy < self.min_sec_y or sy > self.max_sec_y or
            sx < self.lowest_x or sx > self.highest_x or
            sz < self.lowest_z or sz > self.highest_z)
        {
            return null;
        }
        const ox: u32 = @intCast(sx - self.lowest_x);
        const oz: u32 = @intCast(sz - self.lowest_z);
        const sum_x: u32 = self.base_gx + ox;
        const sum_z: u32 = self.base_gz + oz;
        const gx: u32 = if (sum_x >= self.u_size_xz) (sum_x - self.u_size_xz) else sum_x;
        const gy: u32 = @intCast(sy - self.min_sec_y);
        const gz: u32 = if (sum_z >= self.u_size_xz) (sum_z - self.u_size_xz) else sum_z;
        const idx: u32 = (gz * self.u_size_y + gy) * self.u_size_xz + gx;
        if ((states[idx] & exports.ANVIL_SEC_FLAG_VALID) == 0) {
            return null;
        }
        return .{ .idx = idx, .packed_g = packGridCoords(gx, gy, gz) };
    }

    inline fn coordsOf(self: GridDesc, idx: u32) struct { sx: i32, sy: i32, sz: i32 } {
        const gx: u32 = idx % self.u_size_xz;
        const tmp: u32 = idx / self.u_size_xz;
        const gy: u32 = tmp % self.u_size_y;
        const gz: u32 = tmp / self.u_size_y;
        const ox: u32 = if (gx >= self.base_gx) (gx - self.base_gx) else (gx + self.u_size_xz - self.base_gx);
        const oz: u32 = if (gz >= self.base_gz) (gz - self.base_gz) else (gz + self.u_size_xz - self.base_gz);
        return .{
            .sx = self.lowest_x + @as(i32, @intCast(ox)),
            .sy = self.min_sec_y + @as(i32, @intCast(gy)),
            .sz = self.lowest_z + @as(i32, @intCast(oz)),
        };
    }
};

inline fn isInViewDistance(center_x: i32, center_z: i32, view_distance: i32, chunk_x: i32, chunk_z: i32) bool {
    const abs_dx: i64 = @intCast(@abs(@as(i64, chunk_x) - @as(i64, center_x)));
    const abs_dz: i64 = @intCast(@abs(@as(i64, chunk_z) - @as(i64, center_z)));
    const dx: i64 = @max(@as(i64, 0), abs_dx - 1);
    const dz: i64 = @max(@as(i64, 0), abs_dz - 1);
    const dist_sq: i64 = dx * dx + dz * dz;
    const rad_sq: i64 = @as(i64, view_distance) * @as(i64, view_distance);
    return dist_sq < rad_sq;
}

inline fn smallestEncompassingPowerOfTwo(v: u32) u32 {
    if (v <= 1) return 1;
    var x: u32 = v - 1;
    x |= x >> 1;
    x |= x >> 2;
    x |= x >> 4;
    x |= x >> 8;
    x |= x >> 16;
    return x + 1;
}

inline fn intersectAabScalar(
    planes: *const [24]f32,
    min_x: f32,
    min_y: f32,
    min_z: f32,
    max_x: f32,
    max_y: f32,
    max_z: f32,
) i32 {
    var inside: bool = true;
    inline for (0..6) |p| {
        const nx = planes[p * 4 + 0];
        const ny = planes[p * 4 + 1];
        const nz = planes[p * 4 + 2];
        const nw = planes[p * 4 + 3];
        const neg_w = -nw;

        const px = if (nx < 0.0) min_x else max_x;
        const py = if (ny < 0.0) min_y else max_y;
        const pz = if (nz < 0.0) min_z else max_z;
        const p_dot: f32 = ((nx * px) + (ny * py)) + (nz * pz);
        if (!(p_dot >= neg_w)) {
            return @intCast(p);
        }

        const qx = if (nx < 0.0) max_x else min_x;
        const qy = if (ny < 0.0) max_y else min_y;
        const qz = if (nz < 0.0) max_z else min_z;
        const n_dot: f32 = ((nx * qx) + (ny * qy)) + (nz * qz);
        inside = inside and (n_dot >= neg_w);
    }
    return if (inside) -2 else -1;
}

inline fn isCloseBranch(
    cam_cx: i32,
    cam_cy: i32,
    cam_cz: i32,
    min_x: i32,
    min_y: i32,
    min_z: i32,
    span: i32,
) bool {
    const max_x = min_x + span - 1;
    const max_y = min_y + span - 1;
    const max_z = min_z + span - 1;
    return cam_cx > min_x - NEARBY_CLOSE_DISTANCE and
        cam_cx < max_x + NEARBY_CLOSE_DISTANCE and
        cam_cy > min_y - NEARBY_CLOSE_DISTANCE and
        cam_cy < max_y + NEARBY_CLOSE_DISTANCE and
        cam_cz > min_z - NEARBY_CLOSE_DISTANCE and
        cam_cz < max_z + NEARBY_CLOSE_DISTANCE;
}

inline fn isCloseLeaf(
    cam_cx: i32,
    cam_cy: i32,
    cam_cz: i32,
    min_x: i32,
    min_y: i32,
    min_z: i32,
) bool {
    const max_x = min_x + 16;
    const max_y = min_y + 16;
    const max_z = min_z + 16;
    return cam_cx > min_x - NEARBY_CLOSE_DISTANCE and
        cam_cx < max_x + NEARBY_CLOSE_DISTANCE and
        cam_cy > min_y - NEARBY_CLOSE_DISTANCE and
        cam_cy < max_y + NEARBY_CLOSE_DISTANCE and
        cam_cz > min_z - NEARBY_CLOSE_DISTANCE and
        cam_cz < max_z + NEARBY_CLOSE_DISTANCE;
}

inline fn computeOctreeOrderKey(
    root_min_x: i32,
    root_min_y: i32,
    root_min_z: i32,
    root_span: i32,
    cam_cx: i32,
    cam_cy: i32,
    cam_cz: i32,
    sec_ox: i32,
    sec_oy: i32,
    sec_oz: i32,
) u32 {
    var b_min_x = root_min_x;
    var b_min_y = root_min_y;
    var b_min_z = root_min_z;
    var span = root_span;
    var key: u32 = 0;
    while (true) {
        const half = span >> 1;
        const bb_cx = b_min_x + half;
        const bb_cy = b_min_y + half;
        const bb_cz = b_min_z + half;

        const cam_dx = cam_cx - bb_cx;
        const cam_dy = cam_cy - bb_cy;
        const cam_dz = cam_cz - bb_cz;

        const shifts = resolveAxisShifts(@intCast(@abs(cam_dx)), @intCast(@abs(cam_dy)), @intCast(@abs(cam_dz)));
        const sec_x_neg = (sec_ox - bb_cx) < 0;
        const sec_y_neg = (sec_oy - bb_cy) < 0;
        const sec_z_neg = (sec_oz - bb_cz) < 0;

        var slot: u32 = 0;
        if (sec_x_neg != (cam_dx < 0)) slot += shifts.x_shift;
        if (sec_y_neg != (cam_dy < 0)) slot += shifts.y_shift;
        if (sec_z_neg != (cam_dz < 0)) slot += shifts.z_shift;

        key = (key << 3) | slot;
        if (span <= 32) {
            return key;
        }
        if (!sec_x_neg) b_min_x = bb_cx;
        if (!sec_y_neg) b_min_y = bb_cy;
        if (!sec_z_neg) b_min_z = bb_cz;
        span = half;
    }
}

fn octreeInsert(
    branches: []FlatBranch,
    branch_count: *usize,
    cam_cx: i32,
    cam_cy: i32,
    cam_cz: i32,
    sx: i32,
    sy: i32,
    sz: i32,
    sec_idx: u32,
) bool {
    const sec_ox = sx << 4;
    const sec_oy = sy << 4;
    const sec_oz = sz << 4;

    var cur_b: usize = 0;
    while (true) {
        const b = &branches[cur_b];
        const half = b.span >> 1;
        const bb_cx = b.min_x + half;
        const bb_cy = b.min_y + half;
        const bb_cz = b.min_z + half;

        const cam_dx = cam_cx - bb_cx;
        const cam_dy = cam_cy - bb_cy;
        const cam_dz = cam_cz - bb_cz;

        const shifts = resolveAxisShifts(@intCast(@abs(cam_dx)), @intCast(@abs(cam_dy)), @intCast(@abs(cam_dz)));
        const cam_x_neg = cam_dx < 0;
        const cam_y_neg = cam_dy < 0;
        const cam_z_neg = cam_dz < 0;

        const sec_x_neg = (sec_ox - bb_cx) < 0;
        const sec_y_neg = (sec_oy - bb_cy) < 0;
        const sec_z_neg = (sec_oz - bb_cz) < 0;

        var slot: usize = 0;
        if (sec_x_neg != cam_x_neg) slot += shifts.x_shift;
        if (sec_y_neg != cam_y_neg) slot += shifts.y_shift;
        if (sec_z_neg != cam_z_neg) slot += shifts.z_shift;

        if (b.span == 32) {
            b.children[slot] = CHILD_LEAF_BIT | sec_idx;
            return true;
        }

        const existing = b.children[slot];
        if (existing != CHILD_EMPTY) {
            cur_b = existing;
            continue;
        }

        if (branch_count.* >= branches.len) {
            return false;
        }
        const next_id: u32 = @intCast(branch_count.*);
        branch_count.* += 1;

        branches[next_id] = .{
            .min_x = if (sec_x_neg) b.min_x else bb_cx,
            .min_y = if (sec_y_neg) b.min_y else bb_cy,
            .min_z = if (sec_z_neg) b.min_z else bb_cz,
            .span = half,
            .children = .{CHILD_EMPTY} ** 8,
        };
        b.children[slot] = next_id;
        cur_b = next_id;
    }
}

const DfsFrame = struct {
    branch_idx: u32,
    next_slot: u4,
    vis_mask: u8,
    inside_mask: u8,
    is_close: bool,
};

fn evaluateBranchChildrenMasks(
    branches: []const FlatBranch,
    grid: GridDesc,
    planes: *const [24]f32,
    off_cam_x: f64,
    off_cam_y: f64,
    off_cam_z: f64,
    use_avx2: bool,
    b_idx: u32,
    skip_frustum: bool,
    branches_tested: *u64,
    out_inside_mask: *u8,
) u8 {
    const b = &branches[b_idx];
    if (skip_frustum) {
        var present: u8 = 0;
        for (0..8) |slot| {
            if (b.children[slot] != CHILD_EMPTY) {
                present |= (@as(u8, 1) << @intCast(slot));
            }
        }
        out_inside_mask.* = present;
        return present;
    }

    if (use_avx2) {
        var l_min_x: [8]f32 align(32) = [_]f32{0.0} ** 8;
        var l_min_y: [8]f32 align(32) = [_]f32{0.0} ** 8;
        var l_min_z: [8]f32 align(32) = [_]f32{0.0} ** 8;
        var l_max_x: [8]f32 align(32) = [_]f32{0.0} ** 8;
        var l_max_y: [8]f32 align(32) = [_]f32{0.0} ** 8;
        var l_max_z: [8]f32 align(32) = [_]f32{0.0} ** 8;
        var present: u8 = 0;

        for (0..8) |slot| {
            const child = b.children[slot];
            if (child == CHILD_EMPTY) {
                continue;
            }
            present |= (@as(u8, 1) << @intCast(slot));
            var wx0: i32 = undefined;
            var wy0: i32 = undefined;
            var wz0: i32 = undefined;
            var wx1: i32 = undefined;
            var wy1: i32 = undefined;
            var wz1: i32 = undefined;
            if ((child & CHILD_LEAF_BIT) != 0) {
                const coords = grid.coordsOf(child & ~CHILD_LEAF_BIT);
                wx0 = coords.sx << 4;
                wy0 = coords.sy << 4;
                wz0 = coords.sz << 4;
                wx1 = wx0 + 16;
                wy1 = wy0 + 16;
                wz1 = wz0 + 16;
            } else {
                const cb = &branches[child];
                wx0 = cb.min_x;
                wy0 = cb.min_y;
                wz0 = cb.min_z;
                wx1 = wx0 + cb.span;
                wy1 = wy0 + cb.span;
                wz1 = wz0 + cb.span;
                branches_tested.* += 1;
            }
            l_min_x[slot] = @floatCast(@as(f64, @floatFromInt(wx0)) - off_cam_x);
            l_min_y[slot] = @floatCast(@as(f64, @floatFromInt(wy0)) - off_cam_y);
            l_min_z[slot] = @floatCast(@as(f64, @floatFromInt(wz0)) - off_cam_z);
            l_max_x[slot] = @floatCast(@as(f64, @floatFromInt(wx1)) - off_cam_x);
            l_max_y[slot] = @floatCast(@as(f64, @floatFromInt(wy1)) - off_cam_y);
            l_max_z[slot] = @floatCast(@as(f64, @floatFromInt(wz1)) - off_cam_z);
        }

        if (present == 0) {
            out_inside_mask.* = 0;
            return 0;
        }
        var raw_inside: u8 = 0;
        const raw_vis = avx2_kernels.occlusion_v4.evaluateOctreeChildren8Avx2(
            planes,
            &l_min_x,
            &l_min_y,
            &l_min_z,
            &l_max_x,
            &l_max_y,
            &l_max_z,
            &raw_inside,
        );
        out_inside_mask.* = raw_inside & present;
        return raw_vis & present;
    }

    var vis_mask: u8 = 0;
    var inside_mask: u8 = 0;
    for (0..8) |slot| {
        const child = b.children[slot];
        if (child == CHILD_EMPTY) {
            continue;
        }
        var wx0: i32 = undefined;
        var wy0: i32 = undefined;
        var wz0: i32 = undefined;
        var wx1: i32 = undefined;
        var wy1: i32 = undefined;
        var wz1: i32 = undefined;
        if ((child & CHILD_LEAF_BIT) != 0) {
            const coords = grid.coordsOf(child & ~CHILD_LEAF_BIT);
            wx0 = coords.sx << 4;
            wy0 = coords.sy << 4;
            wz0 = coords.sz << 4;
            wx1 = wx0 + 16;
            wy1 = wy0 + 16;
            wz1 = wz0 + 16;
        } else {
            const cb = &branches[child];
            wx0 = cb.min_x;
            wy0 = cb.min_y;
            wz0 = cb.min_z;
            wx1 = wx0 + cb.span;
            wy1 = wy0 + cb.span;
            wz1 = wz0 + cb.span;
            branches_tested.* += 1;
        }
        const res = intersectAabScalar(
            planes,
            @floatCast(@as(f64, @floatFromInt(wx0)) - off_cam_x),
            @floatCast(@as(f64, @floatFromInt(wy0)) - off_cam_y),
            @floatCast(@as(f64, @floatFromInt(wz0)) - off_cam_z),
            @floatCast(@as(f64, @floatFromInt(wx1)) - off_cam_x),
            @floatCast(@as(f64, @floatFromInt(wy1)) - off_cam_y),
            @floatCast(@as(f64, @floatFromInt(wz1)) - off_cam_z),
        );
        const bit = @as(u8, 1) << @intCast(slot);
        if (res == -2) {
            vis_mask |= bit;
            inside_mask |= bit;
        } else if (res == -1) {
            vis_mask |= bit;
        }
    }
    out_inside_mask.* = inside_mask;
    return vis_mask;
}

pub fn traverseSectionGraph(
    cfg_opt: ?*const exports.SectionGraphConfig,
    section_states_opt: ?[*]const u64,
    total_sections: u32,
    scratch_buf_opt: ?[*]u8,
    scratch_cap_bytes: u32,
    out_visible_opt: ?[*]u32,
    out_nearby_opt: ?[*]u32,
    out_waiting_opt: ?[*]u32,
    out_empty_uncompiled_opt: ?[*]u32,
    out_cap: u32,
    out_counts_opt: ?[*]u32,
    out_stats_opt: ?*exports.SectionGraphStats,
) i32 {
    const c = cfg_opt orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out_counts = out_counts_opt orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (total_sections > 0 and section_states_opt == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (scratch_cap_bytes > 0 and scratch_buf_opt == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (out_cap > 0 and (out_visible_opt == null or
        out_nearby_opt == null or
        out_waiting_opt == null or
        out_empty_uncompiled_opt == null))
    {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    out_counts[0] = 0;
    out_counts[1] = 0;
    out_counts[2] = 0;
    out_counts[3] = 0;
    if (out_stats_opt) |st| {
        st.* = std.mem.zeroes(exports.SectionGraphStats);
    }

    const fault: exports.OcclusionFaultMode = switch (c.fault_mode) {
        0 => .none,
        1 => .cull_all_sections,
        2 => .disable_smart_cull,
        else => return @intFromEnum(abi.ErrorCode.invalid_arg),
    };

    if (total_sections == 0 or total_sections >= CHILD_LEAF_BIT or
        c.view_distance < 1 or c.view_distance > 128 or
        c.max_sec_y < c.min_sec_y)
    {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }

    const size_xz_i64: i64 = @as(i64, c.view_distance) * 2 + 1;
    const size_y_i64: i64 = @as(i64, c.max_sec_y) - @as(i64, c.min_sec_y) + 1;
    if (size_y_i64 <= 0 or size_y_i64 > 2048) {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }
    if (size_xz_i64 * size_xz_i64 * size_y_i64 != @as(i64, total_sections)) {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }

    if (!std.math.isFinite(c.cam_x) or !std.math.isFinite(c.cam_y) or !std.math.isFinite(c.cam_z) or
        !std.math.isFinite(c.frustum_cam_x) or !std.math.isFinite(c.frustum_cam_y) or !std.math.isFinite(c.frustum_cam_z) or
        @abs(c.cam_x) >= COORD_WORLD_LIMIT or @abs(c.cam_y) >= COORD_WORLD_LIMIT or @abs(c.cam_z) >= COORD_WORLD_LIMIT or
        @abs(c.frustum_cam_x) >= COORD_WORLD_LIMIT or @abs(c.frustum_cam_y) >= COORD_WORLD_LIMIT or @abs(c.frustum_cam_z) >= COORD_WORLD_LIMIT)
    {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }

    const vx: f32 = @bitCast(c.view_vec_f32_bits[0]);
    const vy: f32 = @bitCast(c.view_vec_f32_bits[1]);
    const vz: f32 = @bitCast(c.view_vec_f32_bits[2]);
    if (!std.math.isFinite(vx) or !std.math.isFinite(vy) or !std.math.isFinite(vz)) {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }

    var planes: [24]f32 = undefined;
    var any_nonzero_normal = false;
    var all_inside_dummy = true;
    for (0..6) |pi| {
        const nx: f32 = @bitCast(c.planes_f32_bits[pi * 4 + 0]);
        const ny: f32 = @bitCast(c.planes_f32_bits[pi * 4 + 1]);
        const nz: f32 = @bitCast(c.planes_f32_bits[pi * 4 + 2]);
        const nw: f32 = @bitCast(c.planes_f32_bits[pi * 4 + 3]);
        if (!std.math.isFinite(nx) or !std.math.isFinite(ny) or !std.math.isFinite(nz) or !std.math.isFinite(nw)) {
            return @intFromEnum(abi.ErrorCode.fallback_required);
        }
        if (nx != 0.0 or ny != 0.0 or nz != 0.0) {
            any_nonzero_normal = true;
            all_inside_dummy = false;
        } else if (!(nw >= 1.0e6)) {
            all_inside_dummy = false;
        }
        planes[pi * 4 + 0] = nx;
        planes[pi * 4 + 1] = ny;
        planes[pi * 4 + 2] = nz;
        planes[pi * 4 + 3] = nw;
    }
    if (!any_nonzero_normal and !all_inside_dummy) {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }

    const raw_scratch = scratch_buf_opt orelse return @intFromEnum(abi.ErrorCode.buffer_too_small);
    const n: usize = total_sections;
    const raw_start: usize = @intFromPtr(raw_scratch);
    const raw_end: usize = raw_start + @as(usize, scratch_cap_bytes);

    const flags_addr = std.mem.alignForward(usize, raw_start, @alignOf(u16));
    const flags_bytes = n * @sizeOf(u16);
    if (flags_addr > raw_end or raw_end - flags_addr < flags_bytes) {
        return @intFromEnum(abi.ErrorCode.buffer_too_small);
    }
    const queue_addr = std.mem.alignForward(usize, flags_addr + flags_bytes, @alignOf(u32));
    const queue_bytes = n * @sizeOf(u32);
    if (queue_addr > raw_end or raw_end - queue_addr < queue_bytes) {
        return @intFromEnum(abi.ErrorCode.buffer_too_small);
    }
    const pool_addr = std.mem.alignForward(usize, queue_addr + queue_bytes, @alignOf(SeedEntry));
    if (pool_addr >= raw_end) {
        return @intFromEnum(abi.ErrorCode.buffer_too_small);
    }
    const pool_bytes = raw_end - pool_addr;

    const node_flags: []u16 = @as([*]u16, @ptrFromInt(flags_addr))[0..n];
    const bfs_queue: []u32 = @as([*]u32, @ptrFromInt(queue_addr))[0..n];
    @memset(node_flags, 0);

    const states = section_states_opt.?;
    const grid = GridDesc.init(c.center_sec_x, c.center_sec_z, c.view_distance, c.min_sec_y, c.max_sec_y);

    var q_head: usize = 0;
    var q_tail: usize = 0;

    const init_cam_sec_x: i32 = c.cam_block_x >> 4;
    const init_cam_sec_y: i32 = c.cam_block_y >> 4;
    const init_cam_sec_z: i32 = c.cam_block_z >> 4;

    if (grid.lookupValidPacked(states, init_cam_sec_x, init_cam_sec_y, init_cam_sec_z)) |root| {
        node_flags[root.idx] = NODE_VISITED_BIT;
        bfs_queue[0] = root.packed_g;
        q_tail = 1;
    } else {
        const max_seeds = pool_bytes / @sizeOf(SeedEntry);
        var seeds: []SeedEntry = @as([*]SeedEntry, @ptrFromInt(pool_addr))[0..max_seeds];
        var seed_count: usize = 0;

        const is_below = init_cam_sec_y < c.min_sec_y;
        const seed_sy: i32 = if (is_below) c.min_sec_y else c.max_sec_y;
        const src_dir: u3 = if (is_below) 1 else 0;
        const src_bit: u6 = @as(u6, 1) << src_dir;

        var dx: i32 = -c.view_distance;
        while (dx <= c.view_distance) : (dx += 1) {
            var dz: i32 = -c.view_distance;
            while (dz <= c.view_distance) : (dz += 1) {
                const sx = dx + init_cam_sec_x;
                const sz = dz + init_cam_sec_z;
                if (grid.lookupValidPacked(states, sx, seed_sy, sz)) |s_hit| {
                    if (isInViewDistance(init_cam_sec_x, init_cam_sec_z, c.view_distance, sx, sz)) {
                        if (seed_count >= seeds.len) {
                            return @intFromEnum(abi.ErrorCode.buffer_too_small);
                        }
                        var dirs: u6 = src_bit;
                        if (dx > 0) {
                            dirs |= (@as(u6, 1) << 5);
                        } else if (dx < 0) {
                            dirs |= (@as(u6, 1) << 4);
                        }
                        if (dz > 0) {
                            dirs |= (@as(u6, 1) << 3);
                        } else if (dz < 0) {
                            dirs |= (@as(u6, 1) << 2);
                        }
                        const cx_blk: i64 = (@as(i64, sx) << 4) + 8;
                        const cy_blk: i64 = (@as(i64, seed_sy) << 4) + 8;
                        const cz_blk: i64 = (@as(i64, sz) << 4) + 8;
                        const ddx: f64 = @floatFromInt(@as(i64, c.cam_block_x) - cx_blk);
                        const ddy: f64 = @floatFromInt(@as(i64, c.cam_block_y) - cy_blk);
                        const ddz: f64 = @floatFromInt(@as(i64, c.cam_block_z) - cz_blk);
                        seeds[seed_count] = .{
                            .dist_sq = (ddx * ddx) + (ddy * ddy) + (ddz * ddz),
                            .order = @intCast(seed_count),
                            .idx = s_hit.idx,
                            .packed_g = s_hit.packed_g,
                            .src_dirs = src_bit,
                            .dirs = dirs,
                        };
                        seed_count += 1;
                    }
                }
            }
        }

        if (seed_count > 1) {
            std.mem.sortUnstable(SeedEntry, seeds[0..seed_count], {}, seedLessThan);
        }
        for (seeds[0..seed_count]) |entry| {
            node_flags[entry.idx] = NODE_VISITED_BIT |
                @as(u16, entry.src_dirs) |
                (@as(u16, entry.dirs) << 6);
            bfs_queue[q_tail] = entry.packed_g;
            q_tail += 1;
        }
    }

    const oct_cam_sec_x = c.center_sec_x;
    const oct_cam_sec_y = @as(i32, @intFromFloat(@floor(c.cam_y))) >> 4;
    const oct_cam_sec_z = c.center_sec_z;
    const oct_cam_cx = (oct_cam_sec_x << 4) + 8;
    const oct_cam_cy = (oct_cam_sec_y << 4) + 8;
    const oct_cam_cz = (oct_cam_sec_z << 4) + 8;

    const box_secs: i32 = @intCast(smallestEncompassingPowerOfTwo(@intCast(grid.size_xz)));
    const dist_blocks: i32 = c.view_distance * 16;
    const root_span: i32 = box_secs * 16;
    const root_min_x: i32 = (oct_cam_sec_x << 4) - dist_blocks;
    const root_min_y: i32 = if (box_secs >= grid.size_y) c.min_block_y else ((oct_cam_sec_y << 4) - dist_blocks);
    const root_min_z: i32 = (oct_cam_sec_z << 4) - dist_blocks;

    var branches: []FlatBranch = &[_]FlatBranch{};
    var branch_count: usize = 0;
    var fast_leaves_a: []u64 = &[_]u64{};
    var fast_leaves_b: []u64 = &[_]u64{};
    var fast_leaf_count: usize = 0;

    if (all_inside_dummy) {
        const fast_addr = std.mem.alignForward(usize, pool_addr, @alignOf(u64));
        const fast_pair_bytes = n * @sizeOf(u64) * 2;
        if (fast_addr > raw_end or raw_end - fast_addr < fast_pair_bytes) {
            return @intFromEnum(abi.ErrorCode.buffer_too_small);
        }
        const raw_u64 = @as([*]u64, @ptrFromInt(fast_addr));
        fast_leaves_a = raw_u64[0..n];
        fast_leaves_b = raw_u64[n .. n * 2];
    } else {
        const branch_addr = std.mem.alignForward(usize, pool_addr, @alignOf(FlatBranch));
        if (branch_addr >= raw_end) {
            return @intFromEnum(abi.ErrorCode.buffer_too_small);
        }
        const max_branches = (raw_end - branch_addr) / @sizeOf(FlatBranch);
        if (max_branches < 2) {
            return @intFromEnum(abi.ErrorCode.buffer_too_small);
        }
        branches = @as([*]FlatBranch, @ptrFromInt(branch_addr))[0..max_branches];
        branches[0] = .{
            .min_x = root_min_x,
            .min_y = root_min_y,
            .min_z = root_min_z,
            .span = root_span,
            .children = .{CHILD_EMPTY} ** 8,
        };
        branch_count = 1;
    }
    var has_any_octree_leaf = false;

    const run_cam_sec_x = @as(i32, @intFromFloat(@floor(c.cam_x))) >> 4;
    const run_cam_sec_y = @as(i32, @intFromFloat(@floor(c.cam_y))) >> 4;
    const run_cam_sec_z = @as(i32, @intFromFloat(@floor(c.cam_z))) >> 4;
    const run_cam_cx = (run_cam_sec_x << 4) + 8;
    const run_cam_cy = (run_cam_sec_y << 4) + 8;
    const run_cam_cz = (run_cam_sec_z << 4) + 8;

    const effective_smart_cull = (c.smart_cull != 0) and (fault != .disable_smart_cull);
    const min_block_y_f: f64 = @floatFromInt(c.min_block_y);
    const max_block_y_f: f64 = @floatFromInt(c.max_block_y);

    var wait_count: u32 = 0;
    var emp_count: u32 = 0;
    var bfs_popped: u64 = 0;

    const u_view_dist: u32 = @intCast(c.view_distance);
    const max_xz_m1: u32 = grid.u_size_xz - 1;
    const plane_stride: u32 = grid.u_size_y * grid.u_size_xz;

    while (q_head < q_tail) {
        const packed_cur = bfs_queue[q_head];
        q_head += 1;
        bfs_popped += 1;

        const gx: u32 = packed_cur & 0x1FF;
        const gy: u32 = (packed_cur >> 9) & 0x7FF;
        const gz: u32 = packed_cur >> 20;
        const cur_idx: u32 = gz * plane_stride + gy * grid.u_size_xz + gx;

        const cur_nf = node_flags[cur_idx] | NODE_POPPED_BIT;
        node_flags[cur_idx] = cur_nf;

        const st = states[cur_idx];
        if ((st & exports.ANVIL_SEC_FLAG_CHUNK_LOADED) == 0) {
            if (wait_count >= out_cap) {
                return @intFromEnum(abi.ErrorCode.buffer_too_small);
            }
            out_waiting_opt.?[wait_count] = cur_idx;
            wait_count += 1;
            continue;
        }

        const ox: u32 = if (gx >= grid.base_gx) (gx - grid.base_gx) else (gx + grid.u_size_xz - grid.base_gx);
        const oz: u32 = if (gz >= grid.base_gz) (gz - grid.base_gz) else (gz + grid.u_size_xz - grid.base_gz);
        const cur_sx: i32 = grid.lowest_x + @as(i32, @intCast(ox));
        const cur_sy: i32 = grid.min_sec_y + @as(i32, @intCast(gy));
        const cur_sz: i32 = grid.lowest_z + @as(i32, @intCast(oz));

        if ((st & exports.ANVIL_SEC_FLAG_EMPTY) == 0) {
            if (fault != .cull_all_sections) {
                if (all_inside_dummy) {
                    const sec_ox = cur_sx << 4;
                    const sec_oy = cur_sy << 4;
                    const sec_oz = cur_sz << 4;
                    const order_key = computeOctreeOrderKey(
                        root_min_x,
                        root_min_y,
                        root_min_z,
                        root_span,
                        oct_cam_cx,
                        oct_cam_cy,
                        oct_cam_cz,
                        sec_ox,
                        sec_oy,
                        sec_oz,
                    );
                    const close_flag: u32 = if (isCloseLeaf(oct_cam_cx, oct_cam_cy, oct_cam_cz, sec_ox, sec_oy, sec_oz)) CHILD_LEAF_BIT else 0;
                    fast_leaves_a[fast_leaf_count] = (@as(u64, order_key) << 32) | @as(u64, cur_idx | close_flag);
                    fast_leaf_count += 1;
                } else {
                    if (!octreeInsert(
                        branches,
                        &branch_count,
                        oct_cam_cx,
                        oct_cam_cy,
                        oct_cam_cz,
                        cur_sx,
                        cur_sy,
                        cur_sz,
                        cur_idx,
                    )) {
                        return @intFromEnum(abi.ErrorCode.buffer_too_small);
                    }
                }
                has_any_octree_leaf = true;
            }
        } else if ((st & exports.ANVIL_SEC_FLAG_UNCOMPILED) != 0) {
            if (emp_count >= out_cap) {
                return @intFromEnum(abi.ErrorCode.buffer_too_small);
            }
            out_empty_uncompiled_opt.?[emp_count] = cur_idx;
            emp_count += 1;
        }

        const cur_src: u6 = @truncate(cur_nf);
        const cur_dirs: u6 = @truncate(cur_nf >> 6);
        const opp_sources: u64 = @as(u64, ((cur_src & 0b010101) << 1) | ((cur_src & 0b101010) >> 1));

        const distant = (@abs(cur_sx - run_cam_sec_x) > MIN_ADV_CULL_SEC_DIST) or
            (@abs(cur_sy - run_cam_sec_y) > MIN_ADV_CULL_SEC_DIST) or
            (@abs(cur_sz - run_cam_sec_z) > MIN_ADV_CULL_SEC_DIST);

        for (0..6) |dir| {
            const opp_dir: u3 = @intCast(dir ^ 1);
            if (effective_smart_cull and (cur_dirs & (@as(u6, 1) << opp_dir)) != 0) {
                continue;
            }
            if (effective_smart_cull and cur_src != 0) {
                if (((st >> @intCast(dir * 6)) & opp_sources) == 0) {
                    continue;
                }
            }

            const nx = cur_sx + DIR_DX[dir];
            const ny = cur_sy + DIR_DY[dir];
            const nz = cur_sz + DIR_DZ[dir];

            if (ny < grid.min_sec_y or ny > grid.max_sec_y or
                nx < grid.lowest_x or nx > grid.highest_x or
                nz < grid.lowest_z or nz > grid.highest_z)
            {
                continue;
            }
            if (@abs(run_cam_sec_y - ny) > u_view_dist) {
                continue;
            }
            if (!isInViewDistance(run_cam_sec_x, run_cam_sec_z, c.view_distance, nx, nz)) {
                continue;
            }

            const ngx: u32 = switch (dir) {
                4 => if (gx == 0) max_xz_m1 else gx - 1,
                5 => if (gx == max_xz_m1) 0 else gx + 1,
                else => gx,
            };
            const ngy: u32 = switch (dir) {
                0 => gy - 1,
                1 => gy + 1,
                else => gy,
            };
            const ngz: u32 = switch (dir) {
                2 => if (gz == 0) max_xz_m1 else gz - 1,
                3 => if (gz == max_xz_m1) 0 else gz + 1,
                else => gz,
            };
            const nb_idx: u32 = ngz * plane_stride + ngy * grid.u_size_xz + ngx;

            if ((states[nb_idx] & exports.ANVIL_SEC_FLAG_VALID) == 0) {
                continue;
            }
            const dir_bit: u6 = @as(u6, 1) << @intCast(dir);
            const nb_nf = node_flags[nb_idx];
            if ((nb_nf & (NODE_POPPED_BIT | @as(u16, dir_bit))) != 0) {
                continue;
            }

            if (effective_smart_cull and distant) {
                const orig_x = cur_sx << 4;
                const orig_y = cur_sy << 4;
                const orig_z = cur_sz << 4;
                const axis = DIR_AXIS[dir];
                const max_x = if (axis == 0) (run_cam_cx > orig_x) else (run_cam_cx < orig_x);
                const max_y = if (axis == 1) (run_cam_cy > orig_y) else (run_cam_cy < orig_y);
                const max_z = if (axis == 2) (run_cam_cz > orig_z) else (run_cam_cz < orig_z);

                var check_x: f64 = @floatFromInt(orig_x + @as(i32, if (max_x) 16 else 0));
                var check_y: f64 = @floatFromInt(orig_y + @as(i32, if (max_y) 16 else 0));
                var check_z: f64 = @floatFromInt(orig_z + @as(i32, if (max_z) 16 else 0));

                const v_dx = c.cam_x - check_x;
                const v_dy = c.cam_y - check_y;
                const v_dz = c.cam_z - check_z;
                const len_sq = (v_dx * v_dx) + (v_dy * v_dy) + (v_dz * v_dz);
                if (len_sq > ADV_CULL_DIST_SQ_LIMIT) {
                    const len = @sqrt(len_sq);
                    const inv_len = CEILED_SECTION_DIAGONAL / len;
                    const step_x = v_dx * inv_len;
                    const step_y = v_dy * inv_len;
                    const step_z = v_dz * inv_len;
                    var rem_dist = len;

                    var ray_visible = true;
                    while (true) {
                        check_x += step_x;
                        check_y += step_y;
                        check_z += step_z;
                        if (check_y > max_block_y_f or check_y < min_block_y_f) {
                            break;
                        }
                        const bx: i32 = @intFromFloat(@floor(check_x));
                        const by: i32 = @intFromFloat(@floor(check_y));
                        const bz: i32 = @intFromFloat(@floor(check_z));
                        const c_idx = grid.indexInBounds(bx >> 4, by >> 4, bz >> 4) orelse {
                            ray_visible = false;
                            break;
                        };
                        if ((node_flags[c_idx] & NODE_VISITED_BIT) == 0) {
                            ray_visible = false;
                            break;
                        }
                        rem_dist -= CEILED_SECTION_DIAGONAL;
                        if (rem_dist <= ADV_CULL_DIST_LIMIT) {
                            break;
                        }
                    }
                    if (!ray_visible) {
                        continue;
                    }
                }
            }

            if ((nb_nf & NODE_VISITED_BIT) != 0) {
                node_flags[nb_idx] = nb_nf | @as(u16, dir_bit);
            } else {
                const next_dirs: u6 = cur_dirs | dir_bit;
                node_flags[nb_idx] = NODE_VISITED_BIT |
                    @as(u16, dir_bit) |
                    (@as(u16, next_dirs) << 6);
                bfs_queue[q_tail] = GridDesc.packGridCoords(ngx, ngy, ngz);
                q_tail += 1;
            }
        }
    }

    out_counts[2] = wait_count;
    out_counts[3] = emp_count;

    if (fault == .cull_all_sections or !has_any_octree_leaf) {
        if (out_stats_opt) |st| {
            st.* = .{
                .traversals_executed = 1,
                .bfs_nodes_popped = bfs_popped,
                .octree_branches_tested = if (fault == .cull_all_sections or all_inside_dummy) 0 else 1,
                .visible_sections_emitted = 0,
                .nearby_sections_emitted = 0,
            };
        }
        return @intFromEnum(abi.ErrorCode.ok);
    }

    if (all_inside_dummy) {
        if (fast_leaf_count > out_cap) {
            return @intFromEnum(abi.ErrorCode.buffer_too_small);
        }
        var src_entries = fast_leaves_a[0..fast_leaf_count];
        var dst_entries = fast_leaves_b[0..fast_leaf_count];
        if (fast_leaf_count > 1) {
            const levels: u32 = @ctz(@as(u32, @intCast(root_span))) - 4;
            const total_key_bits: u32 = levels * 3;
            const pass_count: u32 = (total_key_bits + 7) / 8;
            var pass: u32 = 0;
            while (pass < pass_count) : (pass += 1) {
                const shift: u6 = @intCast(32 + pass * 8);
                var hist: [256]u32 = [_]u32{0} ** 256;
                for (src_entries) |item| {
                    const bucket: u8 = @truncate(item >> shift);
                    hist[bucket] += 1;
                }
                var prefix: u32 = 0;
                for (0..256) |bi| {
                    const c_val = hist[bi];
                    hist[bi] = prefix;
                    prefix += c_val;
                }
                for (src_entries) |item| {
                    const bucket: u8 = @truncate(item >> shift);
                    const dst_pos = hist[bucket];
                    hist[bucket] = dst_pos + 1;
                    dst_entries[dst_pos] = item;
                }
                const tmp_slice = src_entries;
                src_entries = dst_entries;
                dst_entries = tmp_slice;
            }
        }
        var near_fast_count: u32 = 0;
        const out_vis = out_visible_opt.?;
        const out_near = out_nearby_opt.?;
        for (src_entries, 0..) |item, out_i| {
            const low: u32 = @truncate(item);
            const sec_idx = low & ~CHILD_LEAF_BIT;
            out_vis[out_i] = sec_idx;
            if ((low & CHILD_LEAF_BIT) != 0) {
                out_near[near_fast_count] = sec_idx;
                near_fast_count += 1;
            }
        }
        const vis_fast_count: u32 = @intCast(fast_leaf_count);
        out_counts[0] = vis_fast_count;
        out_counts[1] = near_fast_count;
        if (out_stats_opt) |st| {
            st.* = .{
                .traversals_executed = 1,
                .bfs_nodes_popped = bfs_popped,
                .octree_branches_tested = 0,
                .visible_sections_emitted = vis_fast_count,
                .nearby_sections_emitted = near_fast_count,
            };
        }
        return @intFromEnum(abi.ErrorCode.ok);
    }

    var off_cam_x = c.frustum_cam_x;
    var off_cam_y = c.frustum_cam_y;
    var off_cam_z = c.frustum_cam_z;
    const cube_x1 = @floor(off_cam_x / 8.0) * 8.0;
    const cube_y1 = @floor(off_cam_y / 8.0) * 8.0;
    const cube_z1 = @floor(off_cam_z / 8.0) * 8.0;
    const cube_x2 = @ceil(off_cam_x / 8.0) * 8.0;
    const cube_y2 = @ceil(off_cam_y / 8.0) * 8.0;
    const cube_z2 = @ceil(off_cam_z / 8.0) * 8.0;

    var off_steps: usize = 0;
    while (intersectAabScalar(
        &planes,
        @floatCast(cube_x1 - off_cam_x),
        @floatCast(cube_y1 - off_cam_y),
        @floatCast(cube_z1 - off_cam_z),
        @floatCast(cube_x2 - off_cam_x),
        @floatCast(cube_y2 - off_cam_y),
        @floatCast(cube_z2 - off_cam_z),
    ) != -2) {
        if (off_steps >= MAX_FRUSTUM_OFFSET_STEPS) {
            return @intFromEnum(abi.ErrorCode.fallback_required);
        }
        off_steps += 1;
        off_cam_x -= @as(f64, vx * @as(f32, 4.0));
        off_cam_y -= @as(f64, vy * @as(f32, 4.0));
        off_cam_z -= @as(f64, vz * @as(f32, 4.0));
        if (!std.math.isFinite(off_cam_x) or !std.math.isFinite(off_cam_y) or !std.math.isFinite(off_cam_z)) {
            return @intFromEnum(abi.ErrorCode.fallback_required);
        }
    }

    var branches_tested: u64 = 1;
    const root_b = &branches[0];
    const root_check = intersectAabScalar(
        &planes,
        @floatCast(@as(f64, @floatFromInt(root_b.min_x)) - off_cam_x),
        @floatCast(@as(f64, @floatFromInt(root_b.min_y)) - off_cam_y),
        @floatCast(@as(f64, @floatFromInt(root_b.min_z)) - off_cam_z),
        @floatCast(@as(f64, @floatFromInt(root_b.min_x + root_b.span)) - off_cam_x),
        @floatCast(@as(f64, @floatFromInt(root_b.min_y + root_b.span)) - off_cam_y),
        @floatCast(@as(f64, @floatFromInt(root_b.min_z + root_b.span)) - off_cam_z),
    );

    if (root_check >= 0) {
        if (out_stats_opt) |st| {
            st.* = .{
                .traversals_executed = 1,
                .bfs_nodes_popped = bfs_popped,
                .octree_branches_tested = branches_tested,
                .visible_sections_emitted = 0,
                .nearby_sections_emitted = 0,
            };
        }
        return @intFromEnum(abi.ErrorCode.ok);
    }

    const use_avx2 = (builtin.cpu.arch == .x86_64) and
        avx2_kernels.compiledWithAvx2Target() and
        (cpu_features.activeSimdLevel() == .avx2);

    const root_skip = root_check == -2;
    const root_close = isCloseBranch(
        oct_cam_cx,
        oct_cam_cy,
        oct_cam_cz,
        root_b.min_x,
        root_b.min_y,
        root_b.min_z,
        root_b.span,
    );

    var stack: [24]DfsFrame = undefined;
    var root_inside_mask: u8 = 0;
    const root_vis_mask = evaluateBranchChildrenMasks(
        branches[0..branch_count],
        grid,
        &planes,
        off_cam_x,
        off_cam_y,
        off_cam_z,
        use_avx2,
        0,
        root_skip,
        &branches_tested,
        &root_inside_mask,
    );
    stack[0] = .{
        .branch_idx = 0,
        .next_slot = 0,
        .vis_mask = root_vis_mask,
        .inside_mask = root_inside_mask,
        .is_close = root_close,
    };
    var sp: usize = 1;

    var vis_count: u32 = 0;
    var near_count: u32 = 0;

    while (sp > 0) {
        const frame = &stack[sp - 1];
        if (frame.next_slot >= 8) {
            sp -= 1;
            continue;
        }
        const slot: u3 = @intCast(frame.next_slot);
        frame.next_slot += 1;

        const bit = @as(u8, 1) << slot;
        if ((frame.vis_mask & bit) == 0) {
            continue;
        }
        const child = branches[frame.branch_idx].children[slot];
        if (child == CHILD_EMPTY) {
            continue;
        }
        if ((child & CHILD_LEAF_BIT) != 0) {
            const sec_idx = child & ~CHILD_LEAF_BIT;
            if (vis_count >= out_cap) {
                return @intFromEnum(abi.ErrorCode.buffer_too_small);
            }
            out_visible_opt.?[vis_count] = sec_idx;
            vis_count += 1;

            if (frame.is_close) {
                const coords = grid.coordsOf(sec_idx);
                if (isCloseLeaf(oct_cam_cx, oct_cam_cy, oct_cam_cz, coords.sx << 4, coords.sy << 4, coords.sz << 4)) {
                    if (near_count >= out_cap) {
                        return @intFromEnum(abi.ErrorCode.buffer_too_small);
                    }
                    out_nearby_opt.?[near_count] = sec_idx;
                    near_count += 1;
                }
            }
        } else {
            const cb = &branches[child];
            const child_skip = (frame.inside_mask & bit) != 0;
            const child_close = frame.is_close and isCloseBranch(
                oct_cam_cx,
                oct_cam_cy,
                oct_cam_cz,
                cb.min_x,
                cb.min_y,
                cb.min_z,
                cb.span,
            );
            var c_inside_mask: u8 = 0;
            const c_vis_mask = evaluateBranchChildrenMasks(
                branches[0..branch_count],
                grid,
                &planes,
                off_cam_x,
                off_cam_y,
                off_cam_z,
                use_avx2,
                child,
                child_skip,
                &branches_tested,
                &c_inside_mask,
            );
            stack[sp] = .{
                .branch_idx = child,
                .next_slot = 0,
                .vis_mask = c_vis_mask,
                .inside_mask = c_inside_mask,
                .is_close = child_close,
            };
            sp += 1;
        }
    }

    out_counts[0] = vis_count;
    out_counts[1] = near_count;
    if (out_stats_opt) |st| {
        st.* = .{
            .traversals_executed = 1,
            .bfs_nodes_popped = bfs_popped,
            .octree_branches_tested = branches_tested,
            .visible_sections_emitted = vis_count,
            .nearby_sections_emitted = near_count,
        };
    }
    return @intFromEnum(abi.ErrorCode.ok);
}

fn testF32Bits(v: f32) u32 {
    return @bitCast(v);
}

fn testPlusZFrustumPlanes() [24]u32 {
    return .{
        testF32Bits(1.0),  testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(128.0),
        testF32Bits(-1.0), testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(128.0),
        testF32Bits(0.0),  testF32Bits(1.0),  testF32Bits(0.0),  testF32Bits(128.0),
        testF32Bits(0.0),  testF32Bits(-1.0), testF32Bits(0.0),  testF32Bits(128.0),
        testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(1.0),  testF32Bits(0.0),
        testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(-1.0), testF32Bits(256.0),
    };
}

test "section_graph out-of-height seeding, waiting chunks, empty uncompiled, and avx2 vs scalar parity" {
    defer _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));

    const r: i32 = 3;
    const min_sy: i32 = -2;
    const max_sy: i32 = 2;
    const grid = GridDesc.init(0, 0, r, min_sy, max_sy);
    const total: usize = @intCast(grid.u_size_xz * grid.u_size_xz * grid.u_size_y);

    var states: [245]u64 = [_]u64{exports.ANVIL_SEC_VIS_MASK_ALL | exports.ANVIL_SEC_FLAG_CHUNK_LOADED | exports.ANVIL_SEC_FLAG_VALID} ** 245;

    const unl_idx = grid.lookupValid(&states, 2, 0, 1).?;
    states[unl_idx] = exports.ANVIL_SEC_FLAG_VALID;

    const emp_idx = grid.lookupValid(&states, 0, 1, 1).?;
    states[emp_idx] = exports.ANVIL_SEC_VIS_MASK_ALL | exports.ANVIL_SEC_FLAG_CHUNK_LOADED | exports.ANVIL_SEC_FLAG_EMPTY | exports.ANVIL_SEC_FLAG_UNCOMPILED | exports.ANVIL_SEC_FLAG_VALID;

    const wall_idx = grid.lookupValid(&states, 0, 0, 1).?;
    states[wall_idx] = exports.ANVIL_SEC_FLAG_CHUNK_LOADED | exports.ANVIL_SEC_FLAG_VALID;

    var cfg: exports.SectionGraphConfig = .{
        .cam_x = 8.5,
        .cam_y = 8.5,
        .cam_z = 8.5,
        .frustum_cam_x = 8.5,
        .frustum_cam_y = 8.5,
        .frustum_cam_z = 8.5,
        .cam_block_x = 8,
        .cam_block_y = 8,
        .cam_block_z = 8,
        .center_sec_x = 0,
        .center_sec_z = 0,
        .min_sec_y = min_sy,
        .max_sec_y = max_sy,
        .view_distance = r,
        .min_block_y = -32,
        .max_block_y = 48,
        .smart_cull = 1,
        .fault_mode = @intFromEnum(exports.OcclusionFaultMode.none),
        .view_vec_f32_bits = .{ testF32Bits(0.0), testF32Bits(0.0), testF32Bits(1.0), testF32Bits(0.0) },
        .planes_f32_bits = testPlusZFrustumPlanes(),
    };

    var scratch: [65536]u8 align(64) = [_]u8{0} ** 65536;
    var vis_avx: [245]u32 = undefined;
    var near_avx: [245]u32 = undefined;
    var wait_avx: [245]u32 = undefined;
    var emp_avx: [245]u32 = undefined;
    var counts_avx: [4]u32 = undefined;
    var stats_avx: exports.SectionGraphStats = undefined;

    try std.testing.expect(cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto)));
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        traverseSectionGraph(&cfg, &states, @intCast(total), &scratch, scratch.len, &vis_avx, &near_avx, &wait_avx, &emp_avx, 245, &counts_avx, &stats_avx),
    );
    try std.testing.expect(counts_avx[0] > 0);
    try std.testing.expectEqual(@as(u32, 1), counts_avx[2]);
    try std.testing.expectEqual(unl_idx, wait_avx[0]);
    try std.testing.expectEqual(@as(u32, 1), counts_avx[3]);
    try std.testing.expectEqual(emp_idx, emp_avx[0]);

    var vis_base: [245]u32 = undefined;
    var near_base: [245]u32 = undefined;
    var wait_base: [245]u32 = undefined;
    var emp_base: [245]u32 = undefined;
    var counts_base: [4]u32 = undefined;
    var stats_base: exports.SectionGraphStats = undefined;

    try std.testing.expect(cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_baseline)));
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        traverseSectionGraph(&cfg, &states, @intCast(total), &scratch, scratch.len, &vis_base, &near_base, &wait_base, &emp_base, 245, &counts_base, &stats_base),
    );
    try std.testing.expectEqualSlices(u32, vis_avx[0..counts_avx[0]], vis_base[0..counts_base[0]]);
    try std.testing.expectEqualSlices(u32, near_avx[0..counts_avx[1]], near_base[0..counts_base[1]]);

    cfg.cam_y = 96.5;
    cfg.frustum_cam_y = 96.5;
    cfg.cam_block_y = 96;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        traverseSectionGraph(&cfg, &states, @intCast(total), &scratch, scratch.len, &vis_base, &near_base, &wait_base, &emp_base, 245, &counts_base, &stats_base),
    );
    try std.testing.expect(counts_base[0] > 0);

    cfg.fault_mode = @intFromEnum(exports.OcclusionFaultMode.cull_all_sections);
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        traverseSectionGraph(&cfg, &states, @intCast(total), &scratch, scratch.len, &vis_base, &near_base, &wait_base, &emp_base, 245, &counts_base, &stats_base),
    );
    try std.testing.expectEqual(@as(u32, 0), counts_base[0]);
    try std.testing.expectEqual(@as(u32, 0), counts_base[1]);
}

fn testAllInsideDummyPlanes() [24]u32 {
    return .{
        testF32Bits(0.0), testF32Bits(0.0), testF32Bits(0.0), testF32Bits(1.0e7),
        testF32Bits(0.0), testF32Bits(0.0), testF32Bits(0.0), testF32Bits(1.0e7),
        testF32Bits(0.0), testF32Bits(0.0), testF32Bits(0.0), testF32Bits(1.0e7),
        testF32Bits(0.0), testF32Bits(0.0), testF32Bits(0.0), testF32Bits(1.0e7),
        testF32Bits(0.0), testF32Bits(0.0), testF32Bits(0.0), testF32Bits(1.0e7),
        testF32Bits(0.0), testF32Bits(0.0), testF32Bits(0.0), testF32Bits(1.0e7),
    };
}

fn testWideCardinalAllInsidePlanes() [24]u32 {
    return .{
        testF32Bits(1.0),  testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(1.0e7),
        testF32Bits(-1.0), testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(1.0e7),
        testF32Bits(0.0),  testF32Bits(1.0),  testF32Bits(0.0),  testF32Bits(1.0e7),
        testF32Bits(0.0),  testF32Bits(-1.0), testF32Bits(0.0),  testF32Bits(1.0e7),
        testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(1.0),  testF32Bits(1.0e7),
        testF32Bits(0.0),  testF32Bits(0.0),  testF32Bits(-1.0), testF32Bits(1.0e7),
    };
}

test "section_graph allInside dummy frustum skips octree and matches exact front-to-back order" {
    const r: i32 = 4;
    const min_sy: i32 = -2;
    const max_sy: i32 = 4;
    const grid = GridDesc.init(1, -2, r, min_sy, max_sy);
    const total: usize = @intCast(grid.u_size_xz * grid.u_size_xz * grid.u_size_y);

    var states: [567]u64 = [_]u64{exports.ANVIL_SEC_VIS_MASK_ALL | exports.ANVIL_SEC_FLAG_CHUNK_LOADED | exports.ANVIL_SEC_FLAG_VALID} ** 567;
    const wall_idx = grid.lookupValid(&states, 1, 1, -1).?;
    states[wall_idx] = exports.ANVIL_SEC_FLAG_CHUNK_LOADED | exports.ANVIL_SEC_FLAG_VALID;
    const emp_idx = grid.lookupValid(&states, 2, 1, -2).?;
    states[emp_idx] = exports.ANVIL_SEC_VIS_MASK_ALL | exports.ANVIL_SEC_FLAG_CHUNK_LOADED | exports.ANVIL_SEC_FLAG_EMPTY | exports.ANVIL_SEC_FLAG_UNCOMPILED | exports.ANVIL_SEC_FLAG_VALID;

    var cfg_oct: exports.SectionGraphConfig = .{
        .cam_x = 22.3,
        .cam_y = 25.7,
        .cam_z = -21.4,
        .frustum_cam_x = 22.3,
        .frustum_cam_y = 25.7,
        .frustum_cam_z = -21.4,
        .cam_block_x = 22,
        .cam_block_y = 25,
        .cam_block_z = -22,
        .center_sec_x = 1,
        .center_sec_z = -2,
        .min_sec_y = min_sy,
        .max_sec_y = max_sy,
        .view_distance = r,
        .min_block_y = -32,
        .max_block_y = 80,
        .smart_cull = 1,
        .fault_mode = @intFromEnum(exports.OcclusionFaultMode.none),
        .view_vec_f32_bits = .{ testF32Bits(0.0), testF32Bits(0.0), testF32Bits(1.0), testF32Bits(0.0) },
        .planes_f32_bits = testWideCardinalAllInsidePlanes(),
    };

    var scratch: [131072]u8 align(64) = [_]u8{0} ** 131072;
    var vis_oct: [567]u32 = undefined;
    var near_oct: [567]u32 = undefined;
    var wait_oct: [567]u32 = undefined;
    var emp_oct: [567]u32 = undefined;
    var counts_oct: [4]u32 = undefined;
    var stats_oct: exports.SectionGraphStats = undefined;

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        traverseSectionGraph(&cfg_oct, &states, @intCast(total), &scratch, scratch.len, &vis_oct, &near_oct, &wait_oct, &emp_oct, 567, &counts_oct, &stats_oct),
    );
    try std.testing.expect(stats_oct.octree_branches_tested > 0);

    var cfg_fast = cfg_oct;
    cfg_fast.planes_f32_bits = testAllInsideDummyPlanes();

    var vis_fast: [567]u32 = undefined;
    var near_fast: [567]u32 = undefined;
    var wait_fast: [567]u32 = undefined;
    var emp_fast: [567]u32 = undefined;
    var counts_fast: [4]u32 = undefined;
    var stats_fast: exports.SectionGraphStats = undefined;

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        traverseSectionGraph(&cfg_fast, &states, @intCast(total), &scratch, scratch.len, &vis_fast, &near_fast, &wait_fast, &emp_fast, 567, &counts_fast, &stats_fast),
    );
    try std.testing.expectEqual(@as(u64, 0), stats_fast.octree_branches_tested);
    try std.testing.expectEqual(counts_oct[0], counts_fast[0]);
    try std.testing.expectEqual(counts_oct[1], counts_fast[1]);
    try std.testing.expectEqual(counts_oct[2], counts_fast[2]);
    try std.testing.expectEqual(counts_oct[3], counts_fast[3]);
    try std.testing.expectEqualSlices(u32, vis_oct[0..counts_oct[0]], vis_fast[0..counts_fast[0]]);
    try std.testing.expectEqualSlices(u32, near_oct[0..counts_oct[1]], near_fast[0..counts_fast[1]]);
}
