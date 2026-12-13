const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");
const avx2_kernels = @import("avx2_kernels");
const cpu_features = @import("cpu_features.zig");

pub const CollideError = error{
    InvalidArg,
    FallbackRequired,
};

pub const Axis = enum(u32) {
    x = 0,
    y = 1,
    z = 2,

    pub fn fromRaw(raw: u32) ?Axis {
        return switch (raw) {
            0 => .x,
            1 => .y,
            2 => .z,
            else => null,
        };
    }
};

pub const SpatialV2FaultMode = enum(u32) {
    none = 0,
    ignore_epsilon = 1,
    swap_xz_order = 2,

    pub fn fromRaw(raw: u32) ?SpatialV2FaultMode {
        return switch (raw) {
            0 => .none,
            1 => .ignore_epsilon,
            2 => .swap_xz_order,
            else => null,
        };
    }
};

pub const ShapeCmdKind = enum(u32) {
    empty_run = 0,
    single_run = 1,
    multi_soa = 2,

    pub fn fromRaw(raw: u32) ?ShapeCmdKind {
        return switch (raw) {
            0 => .empty_run,
            1 => .single_run,
            2 => .multi_soa,
            else => null,
        };
    }
};

pub const SHAPE_FLAG_HAS_OFFSET: u32 = 1;
pub const SHAPE_FLAG_SEAM_X: u32 = 2;
pub const SHAPE_FLAG_SEAM_Y: u32 = 4;
pub const SHAPE_FLAG_SEAM_Z: u32 = 8;

pub const Vec3 = extern struct {
    x: f64,
    y: f64,
    z: f64,
};

pub const VoxelSoaView = extern struct {
    min_x: ?[*]const f64,
    min_y: ?[*]const f64,
    min_z: ?[*]const f64,
    max_x: ?[*]const f64,
    max_y: ?[*]const f64,
    max_z: ?[*]const f64,
    box_count: u32,
    capacity: u32,
};

pub const ShapeCmd = extern struct {
    multi_soa: ?*const VoxelSoaView,
    offset_x: f64,
    offset_y: f64,
    offset_z: f64,
    kind: u32,
    start_index: u32,
    count: u32,
    flags: u32,
};

pub const CollideBatch = extern struct {
    single_soa: ?*const VoxelSoaView,
    cmds: ?[*]const ShapeCmd,
    cmd_count: u32,
    fault_mode: u32,
};

pub const SpatialV2Stats = extern struct {
    movements_evaluated: u64,
    axis_sweeps_evaluated: u64,
    shapes_visited: u64,
    boxes_tested: u64,
    simd_vectors_evaluated: u64,
    active_simd_level: u64,
};

comptime {
    std.debug.assert(@sizeOf(Vec3) == 24);
    std.debug.assert(@alignOf(Vec3) == 8);
    std.debug.assert(@offsetOf(Vec3, "x") == 0);
    std.debug.assert(@offsetOf(Vec3, "y") == 8);
    std.debug.assert(@offsetOf(Vec3, "z") == 16);

    if (@sizeOf(usize) == 8) {
        std.debug.assert(@sizeOf(VoxelSoaView) == 56);
        std.debug.assert(@alignOf(VoxelSoaView) == 8);
        std.debug.assert(@offsetOf(VoxelSoaView, "min_x") == 0);
        std.debug.assert(@offsetOf(VoxelSoaView, "min_y") == 8);
        std.debug.assert(@offsetOf(VoxelSoaView, "min_z") == 16);
        std.debug.assert(@offsetOf(VoxelSoaView, "max_x") == 24);
        std.debug.assert(@offsetOf(VoxelSoaView, "max_y") == 32);
        std.debug.assert(@offsetOf(VoxelSoaView, "max_z") == 40);
        std.debug.assert(@offsetOf(VoxelSoaView, "box_count") == 48);
        std.debug.assert(@offsetOf(VoxelSoaView, "capacity") == 52);

        std.debug.assert(@sizeOf(ShapeCmd) == 48);
        std.debug.assert(@alignOf(ShapeCmd) == 8);
        std.debug.assert(@offsetOf(ShapeCmd, "multi_soa") == 0);
        std.debug.assert(@offsetOf(ShapeCmd, "offset_x") == 8);
        std.debug.assert(@offsetOf(ShapeCmd, "offset_y") == 16);
        std.debug.assert(@offsetOf(ShapeCmd, "offset_z") == 24);
        std.debug.assert(@offsetOf(ShapeCmd, "kind") == 32);
        std.debug.assert(@offsetOf(ShapeCmd, "start_index") == 36);
        std.debug.assert(@offsetOf(ShapeCmd, "count") == 40);
        std.debug.assert(@offsetOf(ShapeCmd, "flags") == 44);

        std.debug.assert(@sizeOf(CollideBatch) == 24);
        std.debug.assert(@alignOf(CollideBatch) == 8);
        std.debug.assert(@offsetOf(CollideBatch, "single_soa") == 0);
        std.debug.assert(@offsetOf(CollideBatch, "cmds") == 8);
        std.debug.assert(@offsetOf(CollideBatch, "cmd_count") == 16);
        std.debug.assert(@offsetOf(CollideBatch, "fault_mode") == 20);
    }

    std.debug.assert(@sizeOf(SpatialV2Stats) == 48);
    std.debug.assert(@alignOf(SpatialV2Stats) == 8);
    std.debug.assert(@offsetOf(SpatialV2Stats, "movements_evaluated") == 0);
    std.debug.assert(@offsetOf(SpatialV2Stats, "axis_sweeps_evaluated") == 8);
    std.debug.assert(@offsetOf(SpatialV2Stats, "shapes_visited") == 16);
    std.debug.assert(@offsetOf(SpatialV2Stats, "boxes_tested") == 24);
    std.debug.assert(@offsetOf(SpatialV2Stats, "simd_vectors_evaluated") == 32);
    std.debug.assert(@offsetOf(SpatialV2Stats, "active_simd_level") == 40);
}

const DEFAULT_EPSILON: f64 = 1.0e-7;
const Vec4 = @Vector(4, f64);

const ValidatedSoa = struct {
    min_x: [*]const f64,
    min_y: [*]const f64,
    min_z: [*]const f64,
    max_x: [*]const f64,
    max_y: [*]const f64,
    max_z: [*]const f64,
    box_count: u32,
    capacity: u32,
};

const AxisPointers = struct {
    p1_min: [*]const f64,
    p1_max: [*]const f64,
    p2_min: [*]const f64,
    p2_max: [*]const f64,
    a_min: [*]const f64,
    a_max: [*]const f64,
    off_p1: f64,
    off_p2: f64,
    off_a: f64,
    seam_bit: u32,
    e_p1_lo: f64,
    e_p1_hi: f64,
    e_p2_lo: f64,
    e_p2_hi: f64,
    e_a_min: f64,
    e_a_max: f64,
};

fn validateEntityBox(box: abi.Aabb) bool {
    if (!std.math.isFinite(box.min_x) or !std.math.isFinite(box.max_x) or
        !std.math.isFinite(box.min_y) or !std.math.isFinite(box.max_y) or
        !std.math.isFinite(box.min_z) or !std.math.isFinite(box.max_z))
    {
        return false;
    }
    if (!((box.min_x + DEFAULT_EPSILON) <= (box.max_x - DEFAULT_EPSILON))) return false;
    if (!((box.min_y + DEFAULT_EPSILON) <= (box.max_y - DEFAULT_EPSILON))) return false;
    if (!((box.min_z + DEFAULT_EPSILON) <= (box.max_z - DEFAULT_EPSILON))) return false;
    return true;
}

fn validateSoaView(view: VoxelSoaView, require_padded_4: bool) CollideError!ValidatedSoa {
    if (view.box_count > view.capacity) return error.InvalidArg;
    if (require_padded_4 and (view.capacity & 3) != 0) return error.InvalidArg;
    if (view.box_count == 0) {
        const dummy: [*]const f64 = @ptrCast(&DEFAULT_EPSILON);
        return .{
            .min_x = dummy,
            .min_y = dummy,
            .min_z = dummy,
            .max_x = dummy,
            .max_y = dummy,
            .max_z = dummy,
            .box_count = 0,
            .capacity = view.capacity,
        };
    }
    return .{
        .min_x = view.min_x orelse return error.InvalidArg,
        .min_y = view.min_y orelse return error.InvalidArg,
        .min_z = view.min_z orelse return error.InvalidArg,
        .max_x = view.max_x orelse return error.InvalidArg,
        .max_y = view.max_y orelse return error.InvalidArg,
        .max_z = view.max_z orelse return error.InvalidArg,
        .box_count = view.box_count,
        .capacity = view.capacity,
    };
}

fn countTotalShapesAndValidate(
    batch: CollideBatch,
    out_fault: *SpatialV2FaultMode,
    out_single: *?ValidatedSoa,
) CollideError!u32 {
    const fault = SpatialV2FaultMode.fromRaw(batch.fault_mode) orelse return error.InvalidArg;
    out_fault.* = fault;

    if (batch.cmd_count == 0) {
        out_single.* = null;
        return 0;
    }

    const cmds_ptr = batch.cmds orelse return error.InvalidArg;
    const cmds = cmds_ptr[0..batch.cmd_count];

    var single_opt: ?ValidatedSoa = null;
    if (batch.single_soa) |s_ptr| {
        single_opt = try validateSoaView(s_ptr.*, false);
    }

    var total_shapes: u32 = 0;
    for (cmds) |cmd| {
        const kind = ShapeCmdKind.fromRaw(cmd.kind) orelse return error.InvalidArg;
        switch (kind) {
            .empty_run => {
                total_shapes = std.math.add(u32, total_shapes, cmd.count) catch return error.InvalidArg;
            },
            .single_run => {
                if (cmd.count == 0) continue;
                const s = single_opt orelse return error.InvalidArg;
                const end_idx = std.math.add(u32, cmd.start_index, cmd.count) catch return error.InvalidArg;
                if (end_idx > s.box_count) return error.InvalidArg;
                total_shapes = std.math.add(u32, total_shapes, cmd.count) catch return error.InvalidArg;
            },
            .multi_soa => {
                const m_ptr = cmd.multi_soa orelse return error.InvalidArg;
                _ = try validateSoaView(m_ptr.*, true);
                total_shapes = std.math.add(u32, total_shapes, 1) catch return error.InvalidArg;
            },
        }
    }

    out_single.* = single_opt;
    return total_shapes;
}

fn selectAxisPointers(
    axis: Axis,
    soa: ValidatedSoa,
    box: abi.Aabb,
    eps: f64,
    off_x: f64,
    off_y: f64,
    off_z: f64,
) AxisPointers {
    return switch (axis) {
        .x => .{
            .p1_min = soa.min_y,
            .p1_max = soa.max_y,
            .p2_min = soa.min_z,
            .p2_max = soa.max_z,
            .a_min = soa.min_x,
            .a_max = soa.max_x,
            .off_p1 = off_y,
            .off_p2 = off_z,
            .off_a = off_x,
            .seam_bit = SHAPE_FLAG_SEAM_X,
            .e_p1_lo = box.min_y + eps,
            .e_p1_hi = box.max_y - eps,
            .e_p2_lo = box.min_z + eps,
            .e_p2_hi = box.max_z - eps,
            .e_a_min = box.min_x,
            .e_a_max = box.max_x,
        },
        .y => .{
            .p1_min = soa.min_z,
            .p1_max = soa.max_z,
            .p2_min = soa.min_x,
            .p2_max = soa.max_x,
            .a_min = soa.min_y,
            .a_max = soa.max_y,
            .off_p1 = off_z,
            .off_p2 = off_x,
            .off_a = off_y,
            .seam_bit = SHAPE_FLAG_SEAM_Y,
            .e_p1_lo = box.min_z + eps,
            .e_p1_hi = box.max_z - eps,
            .e_p2_lo = box.min_x + eps,
            .e_p2_hi = box.max_x - eps,
            .e_a_min = box.min_y,
            .e_a_max = box.max_y,
        },
        .z => .{
            .p1_min = soa.min_x,
            .p1_max = soa.max_x,
            .p2_min = soa.min_y,
            .p2_max = soa.max_y,
            .a_min = soa.min_z,
            .a_max = soa.max_z,
            .off_p1 = off_x,
            .off_p2 = off_y,
            .off_a = off_z,
            .seam_bit = SHAPE_FLAG_SEAM_Z,
            .e_p1_lo = box.min_x + eps,
            .e_p1_hi = box.max_x - eps,
            .e_p2_lo = box.min_y + eps,
            .e_p2_hi = box.max_y - eps,
            .e_a_min = box.min_z,
            .e_a_max = box.max_z,
        },
    };
}

fn sweepSingleRunBaseline(
    ap: AxisPointers,
    start_index: u32,
    end_index: u32,
    eps: f64,
    initial_delta: f64,
    stats: *SpatialV2Stats,
) struct { next_index: u32, delta: f64, early_zero: bool } {
    var idx = start_index;
    var delta = initial_delta;
    const neg_eps = -eps;

    const v_p1_lo: Vec4 = @splat(ap.e_p1_lo);
    const v_p1_hi: Vec4 = @splat(ap.e_p1_hi);
    const v_p2_lo: Vec4 = @splat(ap.e_p2_lo);
    const v_p2_hi: Vec4 = @splat(ap.e_p2_hi);
    const v_a_max: Vec4 = @splat(ap.e_a_max);
    const v_a_min: Vec4 = @splat(ap.e_a_min);
    const v_a_max_eps: Vec4 = @splat(ap.e_a_max - eps);
    const v_a_min_eps: Vec4 = @splat(ap.e_a_min + eps);
    const v_neg_eps: Vec4 = @splat(neg_eps);
    const v_pos_eps: Vec4 = @splat(eps);

    outer: while (idx + 4 <= end_index) {
        if (@abs(delta) < eps) {
            stats.shapes_visited += 1;
            return .{ .next_index = end_index, .delta = 0.0, .early_zero = true };
        }
        if (!(delta > 0.0) and !(delta < 0.0)) {
            const rem_shapes: u64 = end_index - idx;
            stats.shapes_visited += rem_shapes;
            stats.boxes_tested += rem_shapes;
            return .{ .next_index = end_index, .delta = delta, .early_zero = false };
        }

        stats.simd_vectors_evaluated += 1;
        const base: usize = idx;
        const b_p1_min: Vec4 = ap.p1_min[base..][0..4].*;
        const b_p1_max: Vec4 = ap.p1_max[base..][0..4].*;
        const b_p2_min: Vec4 = ap.p2_min[base..][0..4].*;
        const b_p2_max: Vec4 = ap.p2_max[base..][0..4].*;
        const b_a_min: Vec4 = ap.a_min[base..][0..4].*;
        const b_a_max: Vec4 = ap.a_max[base..][0..4].*;

        const perp = (v_p1_lo < b_p1_max) & (b_p1_min <= v_p1_hi) &
            (v_p2_lo < b_p2_max) & (b_p2_min <= v_p2_hi);

        const was_pos = delta > 0.0;
        const d_vec: Vec4 = if (was_pos) (b_a_min - v_a_max) else (b_a_max - v_a_min);
        const hit: @Vector(4, bool) = if (was_pos)
            (perp & (v_a_max_eps < b_a_min) & (d_vec >= v_neg_eps))
        else
            (perp & (b_a_max <= v_a_min_eps) & (d_vec <= v_pos_eps));

        if (!@reduce(.Or, hit)) {
            stats.shapes_visited += 4;
            stats.boxes_tested += 4;
            idx += 4;
            continue;
        }

        inline for (0..4) |lane| {
            if (lane > 0) {
                if (@abs(delta) < eps) {
                    stats.shapes_visited += 1;
                    return .{ .next_index = end_index, .delta = 0.0, .early_zero = true };
                }
                if ((was_pos and !(delta > 0.0)) or (!was_pos and !(delta < 0.0))) {
                    idx += @intCast(lane);
                    continue :outer;
                }
            }
            stats.shapes_visited += 1;
            stats.boxes_tested += 1;
            if (hit[lane]) {
                const d = d_vec[lane];
                if (was_pos) {
                    if (d < delta) delta = d;
                } else {
                    if (d > delta) delta = d;
                }
            }
        }
        idx += 4;
    }

    return .{ .next_index = idx, .delta = delta, .early_zero = false };
}

fn sweepMultiSoaBaseline(
    ap: AxisPointers,
    box_count: u32,
    has_offset: bool,
    check_seam: bool,
    eps: f64,
    initial_delta: f64,
    stats: *SpatialV2Stats,
) CollideError!f64 {
    if (box_count == 0 or (!(initial_delta > 0.0) and !(initial_delta < 0.0))) {
        stats.boxes_tested += box_count;
        return initial_delta;
    }

    var cur_delta = initial_delta;
    const is_pos = initial_delta > 0.0;
    const neg_eps = -eps;

    const v_p1_lo: Vec4 = @splat(ap.e_p1_lo);
    const v_p1_hi: Vec4 = @splat(ap.e_p1_hi);
    const v_p2_lo: Vec4 = @splat(ap.e_p2_lo);
    const v_p2_hi: Vec4 = @splat(ap.e_p2_hi);
    const v_a_max: Vec4 = @splat(ap.e_a_max);
    const v_a_min: Vec4 = @splat(ap.e_a_min);
    const v_a_max_eps: Vec4 = @splat(ap.e_a_max - eps);
    const v_a_min_eps: Vec4 = @splat(ap.e_a_min + eps);
    const v_neg_eps: Vec4 = @splat(neg_eps);
    const v_pos_eps: Vec4 = @splat(eps);

    const v_off_p1: Vec4 = @splat(ap.off_p1);
    const v_off_p2: Vec4 = @splat(ap.off_p2);
    const v_off_a: Vec4 = @splat(ap.off_a);

    var i: u32 = 0;
    while (i < box_count) : (i += 4) {
        const rem = box_count - i;
        const valid: @Vector(4, bool) = if (rem >= 4)
            @splat(true)
        else
            .{ true, rem > 1, rem > 2, false };

        stats.simd_vectors_evaluated += 1;
        stats.boxes_tested += @min(@as(u64, 4), @as(u64, rem));

        const base: usize = i;
        const raw_p1_min: Vec4 = ap.p1_min[base..][0..4].*;
        const raw_p1_max: Vec4 = ap.p1_max[base..][0..4].*;
        const raw_p2_min: Vec4 = ap.p2_min[base..][0..4].*;
        const raw_p2_max: Vec4 = ap.p2_max[base..][0..4].*;
        const raw_a_min: Vec4 = ap.a_min[base..][0..4].*;
        const raw_a_max: Vec4 = ap.a_max[base..][0..4].*;

        const b_p1_min = if (has_offset) (raw_p1_min + v_off_p1) else raw_p1_min;
        const b_p1_max = if (has_offset) (raw_p1_max + v_off_p1) else raw_p1_max;
        const b_p2_min = if (has_offset) (raw_p2_min + v_off_p2) else raw_p2_min;
        const b_p2_max = if (has_offset) (raw_p2_max + v_off_p2) else raw_p2_max;
        const b_a_min = if (has_offset) (raw_a_min + v_off_a) else raw_a_min;
        const b_a_max = if (has_offset) (raw_a_max + v_off_a) else raw_a_max;

        const perp = valid &
            (v_p1_lo < b_p1_max) & (b_p1_min <= v_p1_hi) &
            (v_p2_lo < b_p2_max) & (b_p2_min <= v_p2_hi);

        if (is_pos) {
            if (check_seam) {
                const pen = perp & (b_a_min <= v_a_max_eps) & (v_a_max_eps < b_a_max);
                if (@reduce(.Or, pen)) return error.FallbackRequired;
            }
            const d_vec = b_a_min - v_a_max;
            const hit = perp & (v_a_max_eps < b_a_min) & (d_vec >= v_neg_eps);
            if (@reduce(.Or, hit)) {
                inline for (0..4) |lane| {
                    if (hit[lane]) {
                        const d = d_vec[lane];
                        if (d < cur_delta) cur_delta = d;
                    }
                }
            }
        } else {
            if (check_seam) {
                const pen = perp & (b_a_min < v_a_min_eps) & (v_a_min_eps <= b_a_max);
                if (@reduce(.Or, pen)) return error.FallbackRequired;
            }
            const d_vec = b_a_max - v_a_min;
            const hit = perp & (b_a_max <= v_a_min_eps) & (d_vec <= v_pos_eps);
            if (@reduce(.Or, hit)) {
                inline for (0..4) |lane| {
                    if (hit[lane]) {
                        const d = d_vec[lane];
                        if (d > cur_delta) cur_delta = d;
                    }
                }
            }
        }
    }

    return cur_delta;
}

fn collideAxisValidated(
    axis: Axis,
    box: abi.Aabb,
    initial_delta: f64,
    cmds: []const ShapeCmd,
    single_opt: ?ValidatedSoa,
    fault: SpatialV2FaultMode,
    use_avx2: bool,
    stats: *SpatialV2Stats,
) CollideError!f64 {
    stats.axis_sweeps_evaluated += 1;

    if ((initial_delta > 0.0 or initial_delta < 0.0) and !validateEntityBox(box)) {
        return error.FallbackRequired;
    }

    const eps: f64 = if (fault == .ignore_epsilon) 0.0 else DEFAULT_EPSILON;
    const neg_eps: f64 = -eps;
    var delta = initial_delta;

    for (cmds) |cmd| {
        const kind = ShapeCmdKind.fromRaw(cmd.kind).?;
        switch (kind) {
            .empty_run => {
                if (cmd.count == 0) continue;
                if (@abs(delta) < eps) {
                    stats.shapes_visited += 1;
                    return 0.0;
                }
                stats.shapes_visited += cmd.count;
            },
            .single_run => {
                if (cmd.count == 0) continue;
                const s = single_opt.?;
                const ap = selectAxisPointers(axis, s, box, eps, 0.0, 0.0, 0.0);
                var idx = cmd.start_index;
                const end_idx = cmd.start_index + cmd.count;

                if (idx + 4 <= end_idx) {
                    if (use_avx2) {
                        const step = avx2_kernels.sweepSingleRunAvx2(
                            ap.p1_min,
                            ap.p1_max,
                            ap.p2_min,
                            ap.p2_max,
                            ap.a_min,
                            ap.a_max,
                            idx,
                            end_idx,
                            ap.e_p1_lo,
                            ap.e_p1_hi,
                            ap.e_p2_lo,
                            ap.e_p2_hi,
                            ap.e_a_min,
                            ap.e_a_max,
                            eps,
                            delta,
                            &stats.shapes_visited,
                            &stats.boxes_tested,
                            &stats.simd_vectors_evaluated,
                        );
                        if (step.early_zero) return 0.0;
                        idx = step.next_index;
                        delta = step.delta;
                    } else {
                        const step = sweepSingleRunBaseline(ap, idx, end_idx, eps, delta, stats);
                        if (step.early_zero) return 0.0;
                        idx = step.next_index;
                        delta = step.delta;
                    }
                }

                const e_a_max_eps = ap.e_a_max - eps;
                const e_a_min_eps = ap.e_a_min + eps;

                while (idx < end_idx) : (idx += 1) {
                    if (@abs(delta) < eps) {
                        stats.shapes_visited += 1;
                        return 0.0;
                    }
                    stats.shapes_visited += 1;
                    stats.boxes_tested += 1;

                    const k: usize = idx;
                    if ((ap.e_p1_lo < ap.p1_max[k]) and (ap.p1_min[k] <= ap.e_p1_hi) and
                        (ap.e_p2_lo < ap.p2_max[k]) and (ap.p2_min[k] <= ap.e_p2_hi))
                    {
                        if (delta > 0.0) {
                            const c0 = ap.a_min[k];
                            if (e_a_max_eps < c0) {
                                const d = c0 - ap.e_a_max;
                                if (d >= neg_eps and d < delta) {
                                    delta = d;
                                }
                            }
                        } else if (delta < 0.0) {
                            const c1 = ap.a_max[k];
                            if (c1 <= e_a_min_eps) {
                                const d = c1 - ap.e_a_min;
                                if (d <= eps and d > delta) {
                                    delta = d;
                                }
                            }
                        }
                    }
                }
            },
            .multi_soa => {
                if (@abs(delta) < eps) {
                    stats.shapes_visited += 1;
                    return 0.0;
                }
                stats.shapes_visited += 1;

                const m = validateSoaView(cmd.multi_soa.?.*, true) catch unreachable;
                if (m.box_count == 0) continue;

                const ap = selectAxisPointers(
                    axis,
                    m,
                    box,
                    eps,
                    cmd.offset_x,
                    cmd.offset_y,
                    cmd.offset_z,
                );
                const has_offset = (cmd.flags & SHAPE_FLAG_HAS_OFFSET) != 0;
                const check_seam = (fault == .none) and ((cmd.flags & ap.seam_bit) != 0);

                if (use_avx2) {
                    const out = avx2_kernels.sweepMultiSoaAvx2(
                        ap.p1_min,
                        ap.p1_max,
                        ap.p2_min,
                        ap.p2_max,
                        ap.a_min,
                        ap.a_max,
                        m.box_count,
                        has_offset,
                        ap.off_p1,
                        ap.off_p2,
                        ap.off_a,
                        check_seam,
                        ap.e_p1_lo,
                        ap.e_p1_hi,
                        ap.e_p2_lo,
                        ap.e_p2_hi,
                        ap.e_a_min,
                        ap.e_a_max,
                        eps,
                        delta,
                        &stats.boxes_tested,
                        &stats.simd_vectors_evaluated,
                    );
                    if (out.seam_fallback) return error.FallbackRequired;
                    delta = out.delta;
                } else {
                    delta = try sweepMultiSoaBaseline(
                        ap,
                        m.box_count,
                        has_offset,
                        check_seam,
                        eps,
                        delta,
                        stats,
                    );
                }
            },
        }
    }

    return delta;
}

pub fn collideAxis(
    raw_axis: u32,
    entity_box: abi.Aabb,
    delta: f64,
    batch: CollideBatch,
    out_stats: ?*SpatialV2Stats,
) CollideError!f64 {
    const axis = Axis.fromRaw(raw_axis) orelse return error.InvalidArg;
    var fault: SpatialV2FaultMode = .none;
    var single_opt: ?ValidatedSoa = null;
    const total_shapes = try countTotalShapesAndValidate(batch, &fault, &single_opt);

    const simd_level = cpu_features.activeSimdLevel();
    var stats: SpatialV2Stats = .{
        .movements_evaluated = 0,
        .axis_sweeps_evaluated = 0,
        .shapes_visited = 0,
        .boxes_tested = 0,
        .simd_vectors_evaluated = 0,
        .active_simd_level = @intFromEnum(simd_level),
    };

    if (!validateEntityBox(entity_box)) return error.FallbackRequired;

    if (total_shapes == 0) {
        stats.axis_sweeps_evaluated = 1;
        if (out_stats) |dst| dst.* = stats;
        return delta;
    }

    const use_avx2 = (builtin.cpu.arch == .x86_64) and (simd_level == .avx2);
    const cmds = batch.cmds.?[0..batch.cmd_count];
    const out = try collideAxisValidated(
        axis,
        entity_box,
        delta,
        cmds,
        single_opt,
        fault,
        use_avx2,
        &stats,
    );
    if (out_stats) |dst| dst.* = stats;
    return out;
}

fn offsetBox(base: abi.Aabb, res: Vec3) abi.Aabb {
    return .{
        .min_x = base.min_x + res.x,
        .min_y = base.min_y + res.y,
        .min_z = base.min_z + res.z,
        .max_x = base.max_x + res.x,
        .max_y = base.max_y + res.y,
        .max_z = base.max_z + res.z,
    };
}

pub fn collideMovement(
    movement: Vec3,
    entity_box: abi.Aabb,
    batch: CollideBatch,
    out_stats: ?*SpatialV2Stats,
) CollideError!Vec3 {
    var fault: SpatialV2FaultMode = .none;
    var single_opt: ?ValidatedSoa = null;
    const total_shapes = try countTotalShapesAndValidate(batch, &fault, &single_opt);

    const simd_level = cpu_features.activeSimdLevel();
    var stats: SpatialV2Stats = .{
        .movements_evaluated = 1,
        .axis_sweeps_evaluated = 0,
        .shapes_visited = 0,
        .boxes_tested = 0,
        .simd_vectors_evaluated = 0,
        .active_simd_level = @intFromEnum(simd_level),
    };

    if (!validateEntityBox(entity_box)) return error.FallbackRequired;

    if (total_shapes == 0) {
        if (out_stats) |dst| dst.* = stats;
        return movement;
    }

    const use_avx2 = (builtin.cpu.arch == .x86_64) and (simd_level == .avx2);
    const cmds = batch.cmds.?[0..batch.cmd_count];

    var z_first = (@abs(movement.x) < @abs(movement.z));
    if (fault == .swap_xz_order) {
        z_first = !z_first;
    }

    const axis_order: [3]Axis = if (z_first)
        .{ .y, .z, .x }
    else
        .{ .y, .x, .z };

    var res: Vec3 = .{ .x = 0.0, .y = 0.0, .z = 0.0 };

    for (axis_order) |ax| {
        const comp = switch (ax) {
            .x => movement.x,
            .y => movement.y,
            .z => movement.z,
        };
        if (comp != 0.0) {
            const moved_box = offsetBox(entity_box, res);
            const collided = try collideAxisValidated(
                ax,
                moved_box,
                comp,
                cmds,
                single_opt,
                fault,
                use_avx2,
                &stats,
            );
            switch (ax) {
                .x => res.x = collided,
                .y => res.y = collided,
                .z => res.z = collided,
            }
        }
    }

    if (out_stats) |dst| dst.* = stats;
    return res;
}
