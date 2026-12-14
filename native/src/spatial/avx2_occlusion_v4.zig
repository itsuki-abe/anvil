const std = @import("std");

const Vec8f = @Vector(8, f32);

pub noinline fn evaluateOctreeChildren8Avx2(
    planes: *const [24]f32,
    min_x: *const [8]f32,
    min_y: *const [8]f32,
    min_z: *const [8]f32,
    max_x: *const [8]f32,
    max_y: *const [8]f32,
    max_z: *const [8]f32,
    out_fully_inside_mask: *u8,
) u8 {
    const v_min_x: Vec8f = min_x.*;
    const v_min_y: Vec8f = min_y.*;
    const v_min_z: Vec8f = min_z.*;
    const v_max_x: Vec8f = max_x.*;
    const v_max_y: Vec8f = max_y.*;
    const v_max_z: Vec8f = max_z.*;

    var visible: @Vector(8, bool) = @splat(true);
    var inside: @Vector(8, bool) = @splat(true);

    inline for (0..6) |p| {
        const nx = planes[p * 4 + 0];
        const ny = planes[p * 4 + 1];
        const nz = planes[p * 4 + 2];
        const nw = planes[p * 4 + 3];

        const px: Vec8f = if (nx < 0.0) v_min_x else v_max_x;
        const py: Vec8f = if (ny < 0.0) v_min_y else v_max_y;
        const pz: Vec8f = if (nz < 0.0) v_min_z else v_max_z;

        const qx: Vec8f = if (nx < 0.0) v_max_x else v_min_x;
        const qy: Vec8f = if (ny < 0.0) v_max_y else v_min_y;
        const qz: Vec8f = if (nz < 0.0) v_max_z else v_min_z;

        const vx: Vec8f = @splat(nx);
        const vy: Vec8f = @splat(ny);
        const vz: Vec8f = @splat(nz);
        const neg_w: Vec8f = @splat(-nw);

        const p_dot: Vec8f = ((vx * px) + (vy * py)) + (vz * pz);
        const n_dot: Vec8f = ((vx * qx) + (vy * qy)) + (vz * qz);

        visible = visible & (p_dot >= neg_w);
        inside = inside & (n_dot >= neg_w);
    }

    const vis_bits: u8 = @bitCast(visible);
    const inside_bits: u8 = @bitCast(visible & inside);
    out_fully_inside_mask.* = inside_bits;
    return vis_bits;
}

test {
    std.testing.refAllDecls(@This());
}

test "avx2 8-wide octree frustum distinguishes outside, intersecting, and fully inside children" {
    const planes = [24]f32{
        1.0,  0.0,  0.0,  16.0,
        -1.0, 0.0,  0.0,  16.0,
        0.0,  1.0,  0.0,  16.0,
        0.0,  -1.0, 0.0,  16.0,
        0.0,  0.0,  1.0,  -2.0,
        0.0,  0.0,  -1.0, 64.0,
    };

    const min_x = [8]f32{ -4.0, -20.0, -32.0, -2.0, -4.0, -4.0, 10.0, -8.0 };
    const max_x = [8]f32{ 4.0, -12.0, -20.0, 2.0, 4.0, 4.0, 20.0, 8.0 };
    const min_y = [8]f32{ -4.0, -4.0, -4.0, -4.0, -24.0, -4.0, -4.0, -8.0 };
    const max_y = [8]f32{ 4.0, 4.0, 4.0, 4.0, -18.0, 4.0, 4.0, 8.0 };
    const min_z = [8]f32{ 4.0, 4.0, 4.0, 1.0, 4.0, 70.0, 8.0, 10.0 };
    const max_z = [8]f32{ 12.0, 12.0, 12.0, 8.0, 12.0, 80.0, 16.0, 30.0 };

    var inside_mask: u8 = 0;
    const vis_mask = evaluateOctreeChildren8Avx2(
        &planes,
        &min_x,
        &min_y,
        &min_z,
        &max_x,
        &max_y,
        &max_z,
        &inside_mask,
    );

    const expected_vis = [8]u8{ 1, 1, 0, 1, 0, 0, 1, 1 };
    const expected_inside = [8]u8{ 1, 0, 0, 0, 0, 0, 0, 1 };

    for (0..8) |lane| {
        const v_bit: u8 = @intCast((vis_mask >> @intCast(lane)) & 1);
        const i_bit: u8 = @intCast((inside_mask >> @intCast(lane)) & 1);
        try std.testing.expectEqual(expected_vis[lane], v_bit);
        try std.testing.expectEqual(expected_inside[lane], i_bit);
    }
}
