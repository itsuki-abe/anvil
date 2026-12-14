const std = @import("std");
const abi = @import("abi");

pub const PrecomputedPlane = extern struct {
    nx: f32,
    ny: f32,
    nz: f32,
    pw: f32,
    use_max_x: u8,
    use_max_y: u8,
    use_max_z: u8,
    pad: u8,
};

const Vec4f64 = @Vector(4, f64);
const Vec4f32 = @Vector(4, f32);
const Vec8f32 = @Vector(8, f32);
const Vec8u8 = @Vector(8, u8);

pub noinline fn stubReady() bool {
    _ = abi;
    return true;
}

inline fn loadCameraRelative8(arr: [*]const f64, idx: usize, cam_v: Vec4f64) Vec8f32 {
    @setFloatMode(.strict);
    const lo_f64: Vec4f64 = @as(*align(1) const [4]f64, @ptrCast(arr + idx)).*;
    const hi_f64: Vec4f64 = @as(*align(1) const [4]f64, @ptrCast(arr + idx + 4)).*;
    const lo_f32: Vec4f32 = @floatCast(lo_f64 - cam_v);
    const hi_f32: Vec4f32 = @floatCast(hi_f64 - cam_v);
    return @shuffle(f32, lo_f32, hi_f32, [8]i32{ 0, 1, 2, 3, -1, -2, -3, -4 });
}

pub noinline fn cullShadowCascadeAvx2(
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    max_dist_sq_f32: f32,
    planes: [*]const PrecomputedPlane,
    plane_count: u32,
    min_x: [*]const f64,
    min_y: [*]const f64,
    min_z: [*]const f64,
    max_x: [*]const f64,
    max_y: [*]const f64,
    max_z: [*]const f64,
    vec8_count: usize,
    out_flags: [*]u8,
) u64 {
    @setFloatMode(.strict);
    const cam_xv: Vec4f64 = @splat(cam_x);
    const cam_yv: Vec4f64 = @splat(cam_y);
    const cam_zv: Vec4f64 = @splat(cam_z);
    const zero_v: Vec8f32 = @splat(0.0);
    const max_dist_v: Vec8f32 = @splat(max_dist_sq_f32);
    const ones_u8: Vec8u8 = @splat(1);
    const zeros_u8: Vec8u8 = @splat(0);

    var emitted: u64 = 0;
    const end_idx: usize = vec8_count * 8;
    var i: usize = 0;
    while (i < end_idx) : (i += 8) {
        const rmin_x = loadCameraRelative8(min_x, i, cam_xv);
        const rmin_y = loadCameraRelative8(min_y, i, cam_yv);
        const rmin_z = loadCameraRelative8(min_z, i, cam_zv);
        const rmax_x = loadCameraRelative8(max_x, i, cam_xv);
        const rmax_y = loadCameraRelative8(max_y, i, cam_yv);
        const rmax_z = loadCameraRelative8(max_z, i, cam_zv);

        var keep = (rmin_x <= rmax_x) & (rmin_y <= rmax_y) & (rmin_z <= rmax_z);

        const dx = @max(@max(rmin_x, -rmax_x), zero_v);
        const dy = @max(@max(rmin_y, -rmax_y), zero_v);
        const dz = @max(@max(rmin_z, -rmax_z), zero_v);
        const dist_sq = ((dx * dx) + (dy * dy)) + (dz * dz);
        keep = keep & (dist_sq <= max_dist_v);

        var p: u32 = 0;
        while (p < plane_count) : (p += 1) {
            const pl = planes[p];
            const nx_v: Vec8f32 = @splat(pl.nx);
            const ny_v: Vec8f32 = @splat(pl.ny);
            const nz_v: Vec8f32 = @splat(pl.nz);
            const pw_v: Vec8f32 = @splat(pl.pw);
            const px = if (pl.use_max_x != 0) rmax_x else rmin_x;
            const py = if (pl.use_max_y != 0) rmax_y else rmin_y;
            const pz = if (pl.use_max_z != 0) rmax_z else rmin_z;
            const dot = (((nx_v * px) + (ny_v * py)) + (nz_v * pz)) + pw_v;
            keep = keep & (dot >= zero_v);
        }

        const flags_vec: Vec8u8 = @select(u8, keep, ones_u8, zeros_u8);
        const flags_arr: [8]u8 = flags_vec;
        @as(*align(1) [8]u8, @ptrCast(out_flags + i)).* = flags_arr;
        emitted += @as(u64, flags_arr[0]) + @as(u64, flags_arr[1]) + @as(u64, flags_arr[2]) + @as(u64, flags_arr[3]) +
            @as(u64, flags_arr[4]) + @as(u64, flags_arr[5]) + @as(u64, flags_arr[6]) + @as(u64, flags_arr[7]);
    }
    return emitted;
}

test "avx2 client slice stub compiles" {
    try std.testing.expect(stubReady());
}
