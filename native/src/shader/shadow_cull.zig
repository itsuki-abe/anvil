const std = @import("std");
const avx2_kernels = @import("avx2_kernels");
const cpu_features = @import("../spatial/cpu_features.zig");
const PrecomputedPlane = avx2_kernels.shader.PrecomputedPlane;

pub const FAULT_NONE: u32 = 0;
pub const FAULT_CULL_ALL_SHADOW_CASTERS: u32 = 3;

pub const ShadowCascadeParams = extern struct {
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    max_shadow_dist_sq: f64,
    planes_f32_bits: [48]u32,
    plane_count: u32,
    fault_mode: u32,
};

pub const CullError = error{
    InvalidArg,
    FallbackRequired,
};

pub const CullOutcome = struct {
    candidates_tested: u64,
    casters_emitted: u64,
};

const Vec4f32 = @Vector(4, f32);
const Vec4u8 = @Vector(4, u8);

inline fn loadCameraRelative4(arr: [*]const f64, idx: usize, cam: f64) Vec4f32 {
    @setFloatMode(.strict);
    return .{
        @floatCast(arr[idx + 0] - cam),
        @floatCast(arr[idx + 1] - cam),
        @floatCast(arr[idx + 2] - cam),
        @floatCast(arr[idx + 3] - cam),
    };
}

pub fn cullShadowCascadePortableRange(
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    max_dist_sq_f32: f32,
    planes: []const PrecomputedPlane,
    min_x: [*]const f64,
    min_y: [*]const f64,
    min_z: [*]const f64,
    max_x: [*]const f64,
    max_y: [*]const f64,
    max_z: [*]const f64,
    start_idx: usize,
    total_count: usize,
    out_flags: [*]u8,
) u64 {
    @setFloatMode(.strict);
    const zero_v: Vec4f32 = @splat(0.0);
    const max_dist_v: Vec4f32 = @splat(max_dist_sq_f32);
    const ones_u8: Vec4u8 = @splat(1);
    const zeros_u8: Vec4u8 = @splat(0);

    var emitted: u64 = 0;
    var i: usize = start_idx;
    while (i + 4 <= total_count) : (i += 4) {
        const rmin_x = loadCameraRelative4(min_x, i, cam_x);
        const rmin_y = loadCameraRelative4(min_y, i, cam_y);
        const rmin_z = loadCameraRelative4(min_z, i, cam_z);
        const rmax_x = loadCameraRelative4(max_x, i, cam_x);
        const rmax_y = loadCameraRelative4(max_y, i, cam_y);
        const rmax_z = loadCameraRelative4(max_z, i, cam_z);

        var keep = (rmin_x <= rmax_x) & (rmin_y <= rmax_y) & (rmin_z <= rmax_z);

        const dx = @max(@max(rmin_x, -rmax_x), zero_v);
        const dy = @max(@max(rmin_y, -rmax_y), zero_v);
        const dz = @max(@max(rmin_z, -rmax_z), zero_v);
        const dist_sq = ((dx * dx) + (dy * dy)) + (dz * dz);
        keep = keep & (dist_sq <= max_dist_v);

        for (planes) |pl| {
            const nx_v: Vec4f32 = @splat(pl.nx);
            const ny_v: Vec4f32 = @splat(pl.ny);
            const nz_v: Vec4f32 = @splat(pl.nz);
            const pw_v: Vec4f32 = @splat(pl.pw);
            const px = if (pl.use_max_x != 0) rmax_x else rmin_x;
            const py = if (pl.use_max_y != 0) rmax_y else rmin_y;
            const pz = if (pl.use_max_z != 0) rmax_z else rmin_z;
            const dot = (((nx_v * px) + (ny_v * py)) + (nz_v * pz)) + pw_v;
            keep = keep & (dot >= zero_v);
        }

        const flags_vec: Vec4u8 = @select(u8, keep, ones_u8, zeros_u8);
        const flags_arr: [4]u8 = flags_vec;
        @as(*align(1) [4]u8, @ptrCast(out_flags + i)).* = flags_arr;
        emitted += @as(u64, flags_arr[0]) + @as(u64, flags_arr[1]) + @as(u64, flags_arr[2]) + @as(u64, flags_arr[3]);
    }

    while (i < total_count) : (i += 1) {
        const rmin_x: f32 = @floatCast(min_x[i] - cam_x);
        const rmin_y: f32 = @floatCast(min_y[i] - cam_y);
        const rmin_z: f32 = @floatCast(min_z[i] - cam_z);
        const rmax_x: f32 = @floatCast(max_x[i] - cam_x);
        const rmax_y: f32 = @floatCast(max_y[i] - cam_y);
        const rmax_z: f32 = @floatCast(max_z[i] - cam_z);

        if (!(rmin_x <= rmax_x and rmin_y <= rmax_y and rmin_z <= rmax_z)) {
            out_flags[i] = 0;
            continue;
        }

        const dx: f32 = @max(@max(rmin_x, -rmax_x), 0.0);
        const dy: f32 = @max(@max(rmin_y, -rmax_y), 0.0);
        const dz: f32 = @max(@max(rmin_z, -rmax_z), 0.0);
        const dist_sq: f32 = ((dx * dx) + (dy * dy)) + (dz * dz);
        if (!(dist_sq <= max_dist_sq_f32)) {
            out_flags[i] = 0;
            continue;
        }

        var inside = true;
        for (planes) |pl| {
            const px: f32 = if (pl.use_max_x != 0) rmax_x else rmin_x;
            const py: f32 = if (pl.use_max_y != 0) rmax_y else rmin_y;
            const pz: f32 = if (pl.use_max_z != 0) rmax_z else rmin_z;
            const dot: f32 = (((pl.nx * px) + (pl.ny * py)) + (pl.nz * pz)) + pl.pw;
            if (!(dot >= 0.0)) {
                inside = false;
                break;
            }
        }

        if (inside) {
            out_flags[i] = 1;
            emitted += 1;
        } else {
            out_flags[i] = 0;
        }
    }

    return emitted;
}

pub fn cullShadowCascade(
    params: ShadowCascadeParams,
    min_x: ?[*]const f64,
    min_y: ?[*]const f64,
    min_z: ?[*]const f64,
    max_x: ?[*]const f64,
    max_y: ?[*]const f64,
    max_z: ?[*]const f64,
    count: u32,
    out_flags: ?[*]u8,
) CullError!CullOutcome {
    if (params.fault_mode > FAULT_CULL_ALL_SHADOW_CASTERS) {
        return error.InvalidArg;
    }
    if (params.plane_count > 12) {
        return error.InvalidArg;
    }
    if (params.plane_count == 0) {
        return error.FallbackRequired;
    }
    if (!std.math.isFinite(params.cam_x) or !std.math.isFinite(params.cam_y) or !std.math.isFinite(params.cam_z)) {
        return error.InvalidArg;
    }
    if (std.math.isNan(params.max_shadow_dist_sq) or params.max_shadow_dist_sq < 0.0) {
        return error.InvalidArg;
    }

    var planes: [12]PrecomputedPlane = undefined;
    var p: u32 = 0;
    while (p < params.plane_count) : (p += 1) {
        const nx: f32 = @bitCast(params.planes_f32_bits[p * 4 + 0]);
        const ny: f32 = @bitCast(params.planes_f32_bits[p * 4 + 1]);
        const nz: f32 = @bitCast(params.planes_f32_bits[p * 4 + 2]);
        const pw: f32 = @bitCast(params.planes_f32_bits[p * 4 + 3]);
        if (!std.math.isFinite(nx) or !std.math.isFinite(ny) or !std.math.isFinite(nz) or !std.math.isFinite(pw)) {
            return error.InvalidArg;
        }
        planes[p] = .{
            .nx = nx,
            .ny = ny,
            .nz = nz,
            .pw = pw,
            .use_max_x = if (nx >= 0.0) 1 else 0,
            .use_max_y = if (ny >= 0.0) 1 else 0,
            .use_max_z = if (nz >= 0.0) 1 else 0,
            .pad = 0,
        };
    }

    if (count == 0) {
        return .{ .candidates_tested = 0, .casters_emitted = 0 };
    }

    const mx0 = min_x orelse return error.InvalidArg;
    const my0 = min_y orelse return error.InvalidArg;
    const mz0 = min_z orelse return error.InvalidArg;
    const mx1 = max_x orelse return error.InvalidArg;
    const my1 = max_y orelse return error.InvalidArg;
    const mz1 = max_z orelse return error.InvalidArg;
    const dst = out_flags orelse return error.InvalidArg;

    const total: usize = @intCast(count);
    if (params.fault_mode == FAULT_CULL_ALL_SHADOW_CASTERS) {
        @memset(dst[0..total], 0);
        return .{ .candidates_tested = total, .casters_emitted = 0 };
    }

    const max_dist_sq_f32: f32 = @floatCast(params.max_shadow_dist_sq);
    var emitted: u64 = 0;
    var tail_start: usize = 0;

    if (cpu_features.activeSimdLevel() == .avx2 and total >= 8) {
        const vec8_count = total / 8;
        emitted += avx2_kernels.shader.cullShadowCascadeAvx2(
            params.cam_x,
            params.cam_y,
            params.cam_z,
            max_dist_sq_f32,
            &planes,
            params.plane_count,
            mx0,
            my0,
            mz0,
            mx1,
            my1,
            mz1,
            vec8_count,
            dst,
        );
        tail_start = vec8_count * 8;
    }

    if (tail_start < total) {
        emitted += cullShadowCascadePortableRange(
            params.cam_x,
            params.cam_y,
            params.cam_z,
            max_dist_sq_f32,
            planes[0..params.plane_count],
            mx0,
            my0,
            mz0,
            mx1,
            my1,
            mz1,
            tail_start,
            total,
            dst,
        );
    }

    return .{
        .candidates_tested = total,
        .casters_emitted = emitted,
    };
}
