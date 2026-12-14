const std = @import("std");

const Vec8f = @Vector(8, f32);
const Vec8i = @Vector(8, i32);

pub noinline fn stubReady() bool {
    return true;
}

pub noinline fn evaluateFrustum8Avx2(
    planes: *const [24]f32,
    min_x: *const [8]f32,
    min_y: *const [8]f32,
    min_z: *const [8]f32,
    max_x: *const [8]f32,
    max_y: *const [8]f32,
    max_z: *const [8]f32,
) u8 {
    const v_min_x: Vec8f = min_x.*;
    const v_min_y: Vec8f = min_y.*;
    const v_min_z: Vec8f = min_z.*;
    const v_max_x: Vec8f = max_x.*;
    const v_max_y: Vec8f = max_y.*;
    const v_max_z: Vec8f = max_z.*;

    const pos_inf: Vec8f = @splat(std.math.inf(f32));
    const is_inf = (@abs(v_min_x) == pos_inf) | (@abs(v_min_y) == pos_inf) | (@abs(v_min_z) == pos_inf) |
        (@abs(v_max_x) == pos_inf) | (@abs(v_max_y) == pos_inf) | (@abs(v_max_z) == pos_inf);

    var alive: @Vector(8, bool) = @splat(true);

    inline for (0..6) |p| {
        const nx = planes[p * 4 + 0];
        const ny = planes[p * 4 + 1];
        const nz = planes[p * 4 + 2];
        const nw = planes[p * 4 + 3];

        const px: Vec8f = if (nx < 0.0) v_min_x else v_max_x;
        const py: Vec8f = if (ny < 0.0) v_min_y else v_max_y;
        const pz: Vec8f = if (nz < 0.0) v_min_z else v_max_z;

        const vx: Vec8f = @splat(nx);
        const vy: Vec8f = @splat(ny);
        const vz: Vec8f = @splat(nz);
        const neg_w: Vec8f = @splat(-nw);

        const dot: Vec8f = ((vx * px) + (vy * py)) + (vz * pz);
        alive = alive & (dot >= neg_w);
    }

    return @bitCast(alive | is_inf);
}

pub noinline fn evaluateRayPlaneSlab8Avx2(
    orig_u: f32,
    orig_v: f32,
    orig_w: f32,
    w_near: f32,
    w_far: f32,
    positive_dir: bool,
    ray_du: *const [8]f32,
    ray_dv: *const [8]f32,
    ray_dw: *const [8]f32,
    out_rel_u: *[8]i32,
    out_rel_v: *[8]i32,
) u8 {
    const v_du: Vec8f = ray_du.*;
    const v_dv: Vec8f = ray_dv.*;
    const v_dw: Vec8f = ray_dw.*;

    const same_dir: @Vector(8, bool) = if (positive_dir)
        (v_dw > @as(Vec8f, @splat(1.0e-3)))
    else
        (v_dw < @as(Vec8f, @splat(-1.0e-3)));

    const safe_dw: Vec8f = @select(f32, same_dir, v_dw, @as(Vec8f, @splat(1.0)));
    const dw_near: Vec8f = @splat(w_near - orig_w);
    const dw_far: Vec8f = @splat(w_far - orig_w);

    const t_near: Vec8f = dw_near / safe_dw;
    const t_far: Vec8f = dw_far / safe_dw;
    const t_end: Vec8f = @splat(0.9998);
    const t_clamped: Vec8f = @min(t_far, t_end);

    const valid_t = same_dir &
        (t_near > @as(Vec8f, @splat(1.0e-4))) &
        ((t_clamped - t_near) > @as(Vec8f, @splat(5.0e-4)));

    const u_at: Vec8f = @as(Vec8f, @splat(orig_u)) + (v_du * t_near);
    const v_at: Vec8f = @as(Vec8f, @splat(orig_v)) + (v_dv * t_near);

    const fu: Vec8f = @floor(u_at);
    const fv: Vec8f = @floor(v_at);
    const frac_u: Vec8f = u_at - fu;
    const frac_v: Vec8f = v_at - fv;

    const margin_lo: Vec8f = @splat(2.0e-3);
    const margin_hi: Vec8f = @splat(1.0 - 2.0e-3);
    const coord_lim: Vec8f = @splat(2048.0);

    const valid = valid_t &
        (frac_u > margin_lo) & (frac_u < margin_hi) &
        (frac_v > margin_lo) & (frac_v < margin_hi) &
        (@abs(fu) < coord_lim) & (@abs(fv) < coord_lim);

    const zero_f: Vec8f = @splat(0.0);
    const safe_fu: Vec8f = @select(f32, valid, fu, zero_f);
    const safe_fv: Vec8f = @select(f32, valid, fv, zero_f);

    const iu: Vec8i = @intFromFloat(safe_fu);
    const iv: Vec8i = @intFromFloat(safe_fv);
    out_rel_u.* = iu;
    out_rel_v.* = iv;

    return @bitCast(valid);
}

test "avx2 8-wide frustum kernel lane bitmask mapping" {
    try std.testing.expect(stubReady());
    const planes = [24]f32{
        1.0,  0.0,  0.0, 10.0,
        -1.0, 0.0,  0.0, 10.0,
        0.0,  1.0,  0.0, 10.0,
        0.0,  -1.0, 0.0, 10.0,
        0.0,  0.0,  1.0, -1.0,
        0.0,  0.0,  -1.0, 50.0,
    };
    const min_x = [8]f32{ -1.0, -25.0, -1.0, -1.0, 15.0, -1.0, -1.0, -1.0 };
    const max_x = [8]f32{ 1.0, -20.0, 1.0, 1.0, 20.0, 1.0, 1.0, 1.0 };
    const min_y = [8]f32{ -1.0, -1.0, -30.0, -1.0, -1.0, 12.0, -1.0, -1.0 };
    const max_y = [8]f32{ 1.0, 1.0, -20.0, 1.0, 1.0, 15.0, 1.0, 1.0 };
    const min_z = [8]f32{ 2.0, 2.0, 2.0, 0.1, 2.0, 2.0, 60.0, 5.0 };
    const max_z = [8]f32{ 4.0, 4.0, 4.0, 0.5, 4.0, 4.0, 70.0, 8.0 };

    const mask = evaluateFrustum8Avx2(&planes, &min_x, &min_y, &min_z, &max_x, &max_y, &max_z);
    const expected = [8]u8{ 1, 0, 0, 0, 0, 0, 0, 1 };
    for (0..8) |lane| {
        const bit: u8 = @intCast((mask >> @intCast(lane)) & 1);
        try std.testing.expectEqual(expected[lane], bit);
    }
}
