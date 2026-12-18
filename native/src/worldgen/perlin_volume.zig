const std = @import("std");
const abi = @import("abi");

pub const WorldgenFaultMode = enum(u32) {
    none = 0,
    skip_smoothstep = 1,
    drop_y_tail = 2,

    pub fn fromRaw(raw: u32) ?WorldgenFaultMode {
        return switch (raw) {
            0 => .none,
            1 => .skip_smoothstep,
            2 => .drop_y_tail,
            else => null,
        };
    }
};

pub const PerlinVolumeParams = extern struct {
    offset_x: f64,
    offset_y: f64,
    offset_z: f64,
    xz_scale: f64,
    y_scale: f64,
    size_x: i32,
    size_y: i32,
    size_z: i32,
    min_block_x: i32,
    min_block_y: i32,
    min_block_z: i32,
    step_block_x: i32,
    step_block_y: i32,
    step_block_z: i32,
    amplitude_f32_bits: u32,
    fault_mode: u32,
    reserved: u32,
};

pub const SmearedPerlinVolumeParams = extern struct {
    offset_x: f64,
    offset_y: f64,
    offset_z: f64,
    xz_scale: f64,
    y_scale: f64,
    fudge_y_scale: f64,
    size_x: i32,
    size_y: i32,
    size_z: i32,
    min_block_x: i32,
    min_block_y: i32,
    min_block_z: i32,
    step_block_x: i32,
    step_block_y: i32,
    step_block_z: i32,
    amplitude_f32_bits: u32,
    fault_mode: u32,
    reserved: u32,
};

pub const WorldgenStats = extern struct {
    volumes_evaluated: u64,
    columns_evaluated: u64,
    simd_lanes_evaluated: u64,
    cells_accumulated: u64,
};

comptime {
    std.debug.assert(@sizeOf(PerlinVolumeParams) == 88);
    std.debug.assert(@alignOf(PerlinVolumeParams) == 8);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "offset_x") == 0);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "offset_y") == 8);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "offset_z") == 16);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "xz_scale") == 24);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "y_scale") == 32);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "size_x") == 40);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "size_y") == 44);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "size_z") == 48);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "min_block_x") == 52);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "min_block_y") == 56);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "min_block_z") == 60);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "step_block_x") == 64);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "step_block_y") == 68);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "step_block_z") == 72);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "amplitude_f32_bits") == 76);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "fault_mode") == 80);
    std.debug.assert(@offsetOf(PerlinVolumeParams, "reserved") == 84);

    std.debug.assert(@sizeOf(SmearedPerlinVolumeParams) == 96);
    std.debug.assert(@alignOf(SmearedPerlinVolumeParams) == 8);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "offset_x") == 0);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "offset_y") == 8);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "offset_z") == 16);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "xz_scale") == 24);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "y_scale") == 32);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "fudge_y_scale") == 40);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "size_x") == 48);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "size_y") == 52);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "size_z") == 56);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "min_block_x") == 60);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "min_block_y") == 64);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "min_block_z") == 68);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "step_block_x") == 72);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "step_block_y") == 76);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "step_block_z") == 80);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "amplitude_f32_bits") == 84);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "fault_mode") == 88);
    std.debug.assert(@offsetOf(SmearedPerlinVolumeParams, "reserved") == 92);

    std.debug.assert(@sizeOf(WorldgenStats) == 32);
    std.debug.assert(@alignOf(WorldgenStats) == 8);
    std.debug.assert(@offsetOf(WorldgenStats, "volumes_evaluated") == 0);
    std.debug.assert(@offsetOf(WorldgenStats, "columns_evaluated") == 8);
    std.debug.assert(@offsetOf(WorldgenStats, "simd_lanes_evaluated") == 16);
    std.debug.assert(@offsetOf(WorldgenStats, "cells_accumulated") == 24);
}

pub const HALF_ROUND_OFF: f64 = @bitCast(@as(u64, 0x416fffff_ffffffff));
pub const ROUND_OFF: f64 = 33554432.0;
pub const SHIFT_UP_EPSILON_F64: f64 = @as(f64, @as(f32, 1.0e-7));

const Y_CACHE_CAP: usize = 512;
const Z_CACHE_CAP: usize = 256;

const GRAD_X = [16]f32{ 1.0, -1.0, 1.0, -1.0, 1.0, -1.0, 1.0, -1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, -1.0, 0.0 };
const GRAD_Y = [16]f32{ 1.0, 1.0, -1.0, -1.0, 0.0, 0.0, 0.0, 0.0, 1.0, -1.0, 1.0, -1.0, 1.0, -1.0, 1.0, -1.0 };
const GRAD_Z = [16]f32{ 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, -1.0, -1.0, 1.0, 1.0, -1.0, -1.0, 0.0, 1.0, 0.0, -1.0 };

const CellCorners = struct {
    xz000: f32,
    xz100: f32,
    xz010: f32,
    xz110: f32,
    xz001: f32,
    xz101: f32,
    xz011: f32,
    xz111: f32,
    gy000: f32,
    gy100: f32,
    gy010: f32,
    gy110: f32,
    gy001: f32,
    gy101: f32,
    gy011: f32,
    gy111: f32,
};

pub inline fn wrap(value: f64) f64 {
    @setFloatMode(.strict);
    if (value >= -HALF_ROUND_OFF and value < HALF_ROUND_OFF) {
        return value;
    }
    return value - @floor(value / ROUND_OFF + 0.5) * ROUND_OFF;
}

pub fn mthFloor(value: f64) i32 {
    @setFloatMode(.strict);
    const f = @floor(value);
    if (std.math.isNan(f)) return 0;
    if (f >= 2147483647.0) return std.math.maxInt(i32);
    if (f <= -2147483648.0) return std.math.minInt(i32);
    return @intFromFloat(f);
}

pub inline fn computeFudgeY(y_scaled: f64, yf_f64: f64, fudge_y_scale: f64) f64 {
    @setFloatMode(.strict);
    const chosen: f64 = if (y_scaled >= 0.0 and y_scaled < yf_f64) y_scaled else yf_f64;
    const floored: i32 = mthFloor((chosen / fudge_y_scale) + SHIFT_UP_EPSILON_F64);
    return @as(f64, @floatFromInt(floored)) * fudge_y_scale;
}

pub inline fn smoothstepScalar(t: f32) f32 {
    @setFloatMode(.strict);
    return ((t * t) * t) * (t * (t * 6.0 - 15.0) + 10.0);
}

inline fn smoothstepVec(comptime N: usize, t: @Vector(N, f32)) @Vector(N, f32) {
    @setFloatMode(.strict);
    const six: @Vector(N, f32) = @splat(6.0);
    const fifteen: @Vector(N, f32) = @splat(15.0);
    const ten: @Vector(N, f32) = @splat(10.0);
    return ((t * t) * t) * (t * (t * six - fifteen) + ten);
}

pub inline fn lerpScalar(delta: f32, start: f32, end: f32) f32 {
    @setFloatMode(.strict);
    return start + delta * (end - start);
}

pub inline fn lerp3Scalar(
    dx: f32,
    dy: f32,
    dz: f32,
    c000: f32,
    c100: f32,
    c010: f32,
    c110: f32,
    c001: f32,
    c101: f32,
    c011: f32,
    c111: f32,
) f32 {
    @setFloatMode(.strict);
    const x00 = lerpScalar(dx, c000, c100);
    const x10 = lerpScalar(dx, c010, c110);
    const y0 = lerpScalar(dy, x00, x10);
    const x01 = lerpScalar(dx, c001, c101);
    const x11 = lerpScalar(dx, c011, c111);
    const y1 = lerpScalar(dy, x01, x11);
    return lerpScalar(dz, y0, y1);
}

inline fn lerpVec(
    comptime N: usize,
    delta: @Vector(N, f32),
    start: @Vector(N, f32),
    end: @Vector(N, f32),
) @Vector(N, f32) {
    @setFloatMode(.strict);
    return start + delta * (end - start);
}

inline fn lerp3Vec(
    comptime N: usize,
    dx: @Vector(N, f32),
    dy: @Vector(N, f32),
    dz: @Vector(N, f32),
    c000: @Vector(N, f32),
    c100: @Vector(N, f32),
    c010: @Vector(N, f32),
    c110: @Vector(N, f32),
    c001: @Vector(N, f32),
    c101: @Vector(N, f32),
    c011: @Vector(N, f32),
    c111: @Vector(N, f32),
) @Vector(N, f32) {
    @setFloatMode(.strict);
    const x00 = lerpVec(N, dx, c000, c100);
    const x10 = lerpVec(N, dx, c010, c110);
    const y0 = lerpVec(N, dy, x00, x10);
    const x01 = lerpVec(N, dx, c001, c101);
    const x11 = lerpVec(N, dx, c011, c111);
    const y1 = lerpVec(N, dy, x01, x11);
    return lerpVec(N, dz, y0, y1);
}

inline fn permute(perms: *const [256]u8, idx: i32) i32 {
    return @as(i32, perms[@as(usize, @intCast(idx & 255))]);
}

inline fn permuteGradIndex(perms: *const [256]u8, idx: i32) usize {
    return @as(usize, perms[@as(usize, @intCast(idx & 255))] & 15);
}

inline fn dotXz(grad_idx: usize, dx: f32, dz: f32) f32 {
    @setFloatMode(.strict);
    return GRAD_X[grad_idx] * dx + GRAD_Z[grad_idx] * dz;
}

inline fn computeCorners(
    perms: *const [256]u8,
    px0: i32,
    px1: i32,
    yi: i32,
    zi: i32,
    xf: f32,
    zf: f32,
) CellCorners {
    @setFloatMode(.strict);
    const xf_m1 = xf - 1.0;
    const zf_m1 = zf - 1.0;

    const p00 = permute(perms, px0 +% yi);
    const p01 = permute(perms, px0 +% yi +% 1);
    const p10 = permute(perms, px1 +% yi);
    const p11 = permute(perms, px1 +% yi +% 1);

    const g000 = permuteGradIndex(perms, p00 +% zi);
    const g100 = permuteGradIndex(perms, p10 +% zi);
    const g010 = permuteGradIndex(perms, p01 +% zi);
    const g110 = permuteGradIndex(perms, p11 +% zi);
    const g001 = permuteGradIndex(perms, p00 +% zi +% 1);
    const g101 = permuteGradIndex(perms, p10 +% zi +% 1);
    const g011 = permuteGradIndex(perms, p01 +% zi +% 1);
    const g111 = permuteGradIndex(perms, p11 +% zi +% 1);

    return .{
        .xz000 = dotXz(g000, xf, zf),
        .xz100 = dotXz(g100, xf_m1, zf),
        .xz010 = dotXz(g010, xf, zf),
        .xz110 = dotXz(g110, xf_m1, zf),
        .xz001 = dotXz(g001, xf, zf_m1),
        .xz101 = dotXz(g101, xf_m1, zf_m1),
        .xz011 = dotXz(g011, xf, zf_m1),
        .xz111 = dotXz(g111, xf_m1, zf_m1),
        .gy000 = GRAD_Y[g000],
        .gy100 = GRAD_Y[g100],
        .gy010 = GRAD_Y[g010],
        .gy110 = GRAD_Y[g110],
        .gy001 = GRAD_Y[g001],
        .gy101 = GRAD_Y[g101],
        .gy011 = GRAD_Y[g011],
        .gy111 = GRAD_Y[g111],
    };
}

inline fn evalSameCellSimd(
    comptime N: usize,
    corners: CellCorners,
    sx: f32,
    sz: f32,
    amplitude: f32,
    yf_vec: @Vector(N, f32),
    sy_vec: @Vector(N, f32),
    inout_ptr: *[N]u32,
) void {
    @setFloatMode(.strict);
    const one: @Vector(N, f32) = @splat(1.0);
    const yf_m1 = yf_vec - one;

    const c000 = @as(@Vector(N, f32), @splat(corners.xz000)) + @as(@Vector(N, f32), @splat(corners.gy000)) * yf_vec;
    const c100 = @as(@Vector(N, f32), @splat(corners.xz100)) + @as(@Vector(N, f32), @splat(corners.gy100)) * yf_vec;
    const c010 = @as(@Vector(N, f32), @splat(corners.xz010)) + @as(@Vector(N, f32), @splat(corners.gy010)) * yf_m1;
    const c110 = @as(@Vector(N, f32), @splat(corners.xz110)) + @as(@Vector(N, f32), @splat(corners.gy110)) * yf_m1;
    const c001 = @as(@Vector(N, f32), @splat(corners.xz001)) + @as(@Vector(N, f32), @splat(corners.gy001)) * yf_vec;
    const c101 = @as(@Vector(N, f32), @splat(corners.xz101)) + @as(@Vector(N, f32), @splat(corners.gy101)) * yf_vec;
    const c011 = @as(@Vector(N, f32), @splat(corners.xz011)) + @as(@Vector(N, f32), @splat(corners.gy011)) * yf_m1;
    const c111 = @as(@Vector(N, f32), @splat(corners.xz111)) + @as(@Vector(N, f32), @splat(corners.gy111)) * yf_m1;

    const sample = lerp3Vec(
        N,
        @splat(sx),
        sy_vec,
        @splat(sz),
        c000,
        c100,
        c010,
        c110,
        c001,
        c101,
        c011,
        c111,
    );
    const cur_bits: @Vector(N, u32) = inout_ptr.*;
    const cur_f32: @Vector(N, f32) = @bitCast(cur_bits);
    const out_f32 = cur_f32 + @as(@Vector(N, f32), @splat(amplitude)) * sample;
    inout_ptr.* = @bitCast(out_f32);
}

inline fn fillYWindow(
    comptime is_smeared: bool,
    min_block_y: i32,
    step_block_y: i32,
    y_scale: f64,
    offset_y: f64,
    fudge_y_scale: f64,
    skip_smoothstep: bool,
    y_start: usize,
    y_count: usize,
    yi_out: *[Y_CACHE_CAP]i32,
    yf_out: *[Y_CACHE_CAP]f32,
    sy_out: *[Y_CACHE_CAP]f32,
) void {
    @setFloatMode(.strict);
    var k: usize = 0;
    while (k < y_count) : (k += 1) {
        const iy_i32: i32 = @intCast(y_start + k);
        const block_y: i32 = min_block_y +% (iy_i32 *% step_block_y);
        const y_scaled: f64 = @as(f64, @floatFromInt(block_y)) * y_scale;
        const yw: f64 = wrap(y_scaled) + offset_y;
        const yi: i32 = mthFloor(yw);
        const yf_f64: f64 = yw - @as(f64, @floatFromInt(yi));
        const yf_raw: f32 = @floatCast(yf_f64);
        yi_out[k] = yi;
        if (is_smeared) {
            sy_out[k] = yf_raw;
            yf_out[k] = @floatCast(yf_f64 - computeFudgeY(y_scaled, yf_f64, fudge_y_scale));
        } else {
            yf_out[k] = yf_raw;
        }
    }

    if (skip_smoothstep) {
        if (!is_smeared) {
            @memcpy(sy_out[0..y_count], yf_out[0..y_count]);
        }
        return;
    }

    const src_for_smooth: *const [Y_CACHE_CAP]f32 = if (is_smeared) sy_out else yf_out;
    var v: usize = 0;
    const vec_end = (y_count / 4) * 4;
    while (v < vec_end) : (v += 4) {
        const t_vec: @Vector(4, f32) = src_for_smooth[v..][0..4].*;
        sy_out[v..][0..4].* = smoothstepVec(4, t_vec);
    }
    while (v < y_count) : (v += 1) {
        sy_out[v] = smoothstepScalar(src_for_smooth[v]);
    }
}

fn evalVolumeCore(
    comptime is_smeared: bool,
    perms: *const [256]u8,
    offset_x: f64,
    offset_y: f64,
    offset_z: f64,
    xz_scale: f64,
    y_scale: f64,
    fudge_y_scale: f64,
    size_x: i32,
    size_y: i32,
    size_z: i32,
    min_block_x: i32,
    min_block_y: i32,
    min_block_z: i32,
    step_block_x: i32,
    step_block_y: i32,
    step_block_z: i32,
    amplitude_f32_bits: u32,
    raw_fault_mode: u32,
    inout_bits: []u32,
    out_stats: ?*WorldgenStats,
) abi.ErrorCode {
    @setFloatMode(.strict);
    if (size_x <= 0 or size_y <= 0 or size_z <= 0) {
        return .invalid_arg;
    }
    if (step_block_x <= 0 or step_block_y <= 0 or step_block_z <= 0) {
        return .invalid_arg;
    }
    const fault_mode = WorldgenFaultMode.fromRaw(raw_fault_mode) orelse return .invalid_arg;

    const sx_len: usize = @intCast(size_x);
    const sy_len: usize = @intCast(size_y);
    const sz_len: usize = @intCast(size_z);

    const prod_xy: u128 = @as(u128, sx_len) * @as(u128, sy_len);
    const total_u128: u128 = prod_xy * @as(u128, sz_len);
    if (total_u128 > @as(u128, std.math.maxInt(i32))) {
        return .invalid_arg;
    }
    const total_cells: usize = @intCast(total_u128);
    if (inout_bits.len < total_cells) {
        return .buffer_too_small;
    }

    const skip_smoothstep = (fault_mode == .skip_smoothstep);
    const drop_y_tail = (fault_mode == .drop_y_tail);
    const amplitude: f32 = @bitCast(amplitude_f32_bits);

    var zi_cache: [Z_CACHE_CAP]i32 align(32) = undefined;
    var zf_cache: [Z_CACHE_CAP]f32 align(32) = undefined;
    var sz_cache: [Z_CACHE_CAP]f32 align(32) = undefined;
    const use_z_cache = sz_len <= Z_CACHE_CAP;
    if (use_z_cache) {
        var iz: usize = 0;
        while (iz < sz_len) : (iz += 1) {
            const iz_i32: i32 = @intCast(iz);
            const block_z: i32 = min_block_z +% (iz_i32 *% step_block_z);
            const zw: f64 = wrap(@as(f64, @floatFromInt(block_z)) * xz_scale) + offset_z;
            const zi: i32 = mthFloor(zw);
            const zf: f32 = @floatCast(zw - @as(f64, @floatFromInt(zi)));
            zi_cache[iz] = zi;
            zf_cache[iz] = zf;
            sz_cache[iz] = if (skip_smoothstep) zf else smoothstepScalar(zf);
        }
    }

    var yi_cache: [Y_CACHE_CAP]i32 align(32) = undefined;
    var yf_cache: [Y_CACHE_CAP]f32 align(32) = undefined;
    var sy_cache: [Y_CACHE_CAP]f32 align(32) = undefined;
    const precomputed_full_y = sy_len <= Y_CACHE_CAP;
    if (precomputed_full_y) {
        fillYWindow(
            is_smeared,
            min_block_y,
            step_block_y,
            y_scale,
            offset_y,
            fudge_y_scale,
            skip_smoothstep,
            0,
            sy_len,
            &yi_cache,
            &yf_cache,
            &sy_cache,
        );
    }

    const simd_y_end: usize = (sy_len / 4) * 4;
    var simd_lanes_total: u64 = 0;
    var cells_total: u64 = 0;

    var ix: usize = 0;
    while (ix < sx_len) : (ix += 1) {
        const ix_i32: i32 = @intCast(ix);
        const block_x: i32 = min_block_x +% (ix_i32 *% step_block_x);
        const xw: f64 = wrap(@as(f64, @floatFromInt(block_x)) * xz_scale) + offset_x;
        const xi: i32 = mthFloor(xw);
        const xf: f32 = @floatCast(xw - @as(f64, @floatFromInt(xi)));
        const px0: i32 = permute(perms, xi);
        const px1: i32 = permute(perms, xi +% 1);
        const sx: f32 = if (skip_smoothstep) xf else smoothstepScalar(xf);

        var iz: usize = 0;
        while (iz < sz_len) : (iz += 1) {
            var zi: i32 = undefined;
            var zf: f32 = undefined;
            var sz: f32 = undefined;
            if (use_z_cache) {
                zi = zi_cache[iz];
                zf = zf_cache[iz];
                sz = sz_cache[iz];
            } else {
                const iz_i32: i32 = @intCast(iz);
                const block_z: i32 = min_block_z +% (iz_i32 *% step_block_z);
                const zw: f64 = wrap(@as(f64, @floatFromInt(block_z)) * xz_scale) + offset_z;
                zi = mthFloor(zw);
                zf = @floatCast(zw - @as(f64, @floatFromInt(zi)));
                sz = if (skip_smoothstep) zf else smoothstepScalar(zf);
            }

            const col_base: usize = ((ix * sz_len) + iz) * sy_len;
            var has_corners = false;
            var cached_yi: i32 = 0;
            var corners: CellCorners = undefined;

            var y_base: usize = 0;
            while (y_base < sy_len) : (y_base += Y_CACHE_CAP) {
                const win_len = @min(Y_CACHE_CAP, sy_len - y_base);
                if (!precomputed_full_y) {
                    fillYWindow(
                        is_smeared,
                        min_block_y,
                        step_block_y,
                        y_scale,
                        offset_y,
                        fudge_y_scale,
                        skip_smoothstep,
                        y_base,
                        win_len,
                        &yi_cache,
                        &yf_cache,
                        &sy_cache,
                    );
                }

                const win_simd_end: usize = if (y_base >= simd_y_end)
                    0
                else
                    @min(win_len, simd_y_end - y_base);

                var k: usize = 0;
                while (k + 8 <= win_simd_end) {
                    const yi0 = yi_cache[k];
                    const yi_vec8: @Vector(8, i32) = yi_cache[k..][0..8].*;
                    if (@reduce(.And, yi_vec8 == @as(@Vector(8, i32), @splat(yi0)))) {
                        if (!has_corners or cached_yi != yi0) {
                            corners = computeCorners(perms, px0, px1, yi0, zi, xf, zf);
                            cached_yi = yi0;
                            has_corners = true;
                        }
                        const yf_vec8: @Vector(8, f32) = yf_cache[k..][0..8].*;
                        const sy_vec8: @Vector(8, f32) = sy_cache[k..][0..8].*;
                        evalSameCellSimd(8, corners, sx, sz, amplitude, yf_vec8, sy_vec8, inout_bits[col_base + y_base + k ..][0..8]);
                        simd_lanes_total += 8;
                        cells_total += 8;
                        k += 8;
                    } else {
                        break;
                    }
                }

                while (k < win_simd_end) : (k += 4) {
                    const yi0 = yi_cache[k];
                    const yi_vec4: @Vector(4, i32) = yi_cache[k..][0..4].*;
                    if (@reduce(.And, yi_vec4 == @as(@Vector(4, i32), @splat(yi0)))) {
                        if (!has_corners or cached_yi != yi0) {
                            corners = computeCorners(perms, px0, px1, yi0, zi, xf, zf);
                            cached_yi = yi0;
                            has_corners = true;
                        }
                        const yf_vec4: @Vector(4, f32) = yf_cache[k..][0..4].*;
                        const sy_vec4: @Vector(4, f32) = sy_cache[k..][0..4].*;
                        evalSameCellSimd(4, corners, sx, sz, amplitude, yf_vec4, sy_vec4, inout_bits[col_base + y_base + k ..][0..4]);
                    } else {
                        var xz000_a: [4]f32 = undefined;
                        var xz100_a: [4]f32 = undefined;
                        var xz010_a: [4]f32 = undefined;
                        var xz110_a: [4]f32 = undefined;
                        var xz001_a: [4]f32 = undefined;
                        var xz101_a: [4]f32 = undefined;
                        var xz011_a: [4]f32 = undefined;
                        var xz111_a: [4]f32 = undefined;
                        var gy000_a: [4]f32 = undefined;
                        var gy100_a: [4]f32 = undefined;
                        var gy010_a: [4]f32 = undefined;
                        var gy110_a: [4]f32 = undefined;
                        var gy001_a: [4]f32 = undefined;
                        var gy101_a: [4]f32 = undefined;
                        var gy011_a: [4]f32 = undefined;
                        var gy111_a: [4]f32 = undefined;

                        inline for (0..4) |lane| {
                            const y_lane = yi_cache[k + lane];
                            if (!has_corners or cached_yi != y_lane) {
                                corners = computeCorners(perms, px0, px1, y_lane, zi, xf, zf);
                                cached_yi = y_lane;
                                has_corners = true;
                            }
                            xz000_a[lane] = corners.xz000;
                            xz100_a[lane] = corners.xz100;
                            xz010_a[lane] = corners.xz010;
                            xz110_a[lane] = corners.xz110;
                            xz001_a[lane] = corners.xz001;
                            xz101_a[lane] = corners.xz101;
                            xz011_a[lane] = corners.xz011;
                            xz111_a[lane] = corners.xz111;
                            gy000_a[lane] = corners.gy000;
                            gy100_a[lane] = corners.gy100;
                            gy010_a[lane] = corners.gy010;
                            gy110_a[lane] = corners.gy110;
                            gy001_a[lane] = corners.gy001;
                            gy101_a[lane] = corners.gy101;
                            gy011_a[lane] = corners.gy011;
                            gy111_a[lane] = corners.gy111;
                        }

                        const yf_vec4: @Vector(4, f32) = yf_cache[k..][0..4].*;
                        const sy_vec4: @Vector(4, f32) = sy_cache[k..][0..4].*;
                        const yf_m1 = yf_vec4 - @as(@Vector(4, f32), @splat(1.0));

                        const c000 = @as(@Vector(4, f32), xz000_a) + @as(@Vector(4, f32), gy000_a) * yf_vec4;
                        const c100 = @as(@Vector(4, f32), xz100_a) + @as(@Vector(4, f32), gy100_a) * yf_vec4;
                        const c010 = @as(@Vector(4, f32), xz010_a) + @as(@Vector(4, f32), gy010_a) * yf_m1;
                        const c110 = @as(@Vector(4, f32), xz110_a) + @as(@Vector(4, f32), gy110_a) * yf_m1;
                        const c001 = @as(@Vector(4, f32), xz001_a) + @as(@Vector(4, f32), gy001_a) * yf_vec4;
                        const c101 = @as(@Vector(4, f32), xz101_a) + @as(@Vector(4, f32), gy101_a) * yf_vec4;
                        const c011 = @as(@Vector(4, f32), xz011_a) + @as(@Vector(4, f32), gy011_a) * yf_m1;
                        const c111 = @as(@Vector(4, f32), xz111_a) + @as(@Vector(4, f32), gy111_a) * yf_m1;

                        const sample = lerp3Vec(
                            4,
                            @splat(sx),
                            sy_vec4,
                            @splat(sz),
                            c000,
                            c100,
                            c010,
                            c110,
                            c001,
                            c101,
                            c011,
                            c111,
                        );
                        const dst_ptr = inout_bits[col_base + y_base + k ..][0..4];
                        const cur_bits: @Vector(4, u32) = dst_ptr.*;
                        const cur_f32: @Vector(4, f32) = @bitCast(cur_bits);
                        const out_f32 = cur_f32 + @as(@Vector(4, f32), @splat(amplitude)) * sample;
                        dst_ptr.* = @bitCast(out_f32);
                    }
                    simd_lanes_total += 4;
                    cells_total += 4;
                }

                if (!drop_y_tail) {
                    while (k < win_len) : (k += 1) {
                        const yi = yi_cache[k];
                        if (!has_corners or cached_yi != yi) {
                            corners = computeCorners(perms, px0, px1, yi, zi, xf, zf);
                            cached_yi = yi;
                            has_corners = true;
                        }
                        const yf = yf_cache[k];
                        const sy = sy_cache[k];
                        const yf_m1 = yf - 1.0;

                        const c000 = corners.xz000 + corners.gy000 * yf;
                        const c100 = corners.xz100 + corners.gy100 * yf;
                        const c010 = corners.xz010 + corners.gy010 * yf_m1;
                        const c110 = corners.xz110 + corners.gy110 * yf_m1;
                        const c001 = corners.xz001 + corners.gy001 * yf;
                        const c101 = corners.xz101 + corners.gy101 * yf;
                        const c011 = corners.xz011 + corners.gy011 * yf_m1;
                        const c111 = corners.xz111 + corners.gy111 * yf_m1;

                        const sample = lerp3Scalar(sx, sy, sz, c000, c100, c010, c110, c001, c101, c011, c111);
                        const idx = col_base + y_base + k;
                        const cur: f32 = @bitCast(inout_bits[idx]);
                        inout_bits[idx] = @bitCast(cur + amplitude * sample);
                        cells_total += 1;
                    }
                }
            }
        }
    }

    if (out_stats) |dst| {
        dst.* = .{
            .volumes_evaluated = 1,
            .columns_evaluated = @as(u64, sx_len) * @as(u64, sz_len),
            .simd_lanes_evaluated = simd_lanes_total,
            .cells_accumulated = cells_total,
        };
    }

    return .ok;
}

pub fn addToVolume(
    perms: *const [256]u8,
    params: PerlinVolumeParams,
    inout_bits: []u32,
    out_stats: ?*WorldgenStats,
) abi.ErrorCode {
    if (params.reserved != 0) return .invalid_arg;
    return evalVolumeCore(
        false,
        perms,
        params.offset_x,
        params.offset_y,
        params.offset_z,
        params.xz_scale,
        params.y_scale,
        0.0,
        params.size_x,
        params.size_y,
        params.size_z,
        params.min_block_x,
        params.min_block_y,
        params.min_block_z,
        params.step_block_x,
        params.step_block_y,
        params.step_block_z,
        params.amplitude_f32_bits,
        params.fault_mode,
        inout_bits,
        out_stats,
    );
}

pub fn smearedAddToVolume(
    perms: *const [256]u8,
    params: SmearedPerlinVolumeParams,
    inout_bits: []u32,
    out_stats: ?*WorldgenStats,
) abi.ErrorCode {
    if (params.reserved != 0) return .invalid_arg;
    return evalVolumeCore(
        true,
        perms,
        params.offset_x,
        params.offset_y,
        params.offset_z,
        params.xz_scale,
        params.y_scale,
        params.fudge_y_scale,
        params.size_x,
        params.size_y,
        params.size_z,
        params.min_block_x,
        params.min_block_y,
        params.min_block_z,
        params.step_block_x,
        params.step_block_y,
        params.step_block_z,
        params.amplitude_f32_bits,
        params.fault_mode,
        inout_bits,
        out_stats,
    );
}
