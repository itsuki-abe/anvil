const std = @import("std");

const Vec8u = @Vector(8, u32);
const Vec8i = @Vector(8, i32);

pub const RawMeshQuadInput = extern struct {
    local_x: u8,
    local_y: u8,
    local_z: u8,
    nominal_dir: u8,
    cull_dir: u8,
    shade_dir: u8,
    layer_id: u8,
    light_emission: u8,
    quad_flags: u32,
    tint_color_argb: u32,
    baked_quad_slot: u32,
    pos_x_f32_bits: u32,
    pos_y_f32_bits: u32,
    pos_z_f32_bits: u32,
    vert_xyz_f32_bits: [12]u32,
    reserved0: u32,
    reserved1: u32,
};

comptime {
    std.debug.assert(@sizeOf(RawMeshQuadInput) == 88);
    std.debug.assert(@alignOf(RawMeshQuadInput) == 4);
}

pub const CullBatch64Outcome = extern struct {
    visible_mask: u64,
    batches_8: u32,
    invalid_arg: u32,
};

const QUAD_FLAG_HAS_CULL_DIR: u32 = 2;
const QUAD_FLAG_SKIP_FAST_CULL: u32 = 8;
const DIR_STEPS = [6]i32{ -20, 20, -400, 400, -1, 1 };

pub noinline fn evaluateHiddenFaceCull64Avx2(
    quads_ptr: [*]const RawMeshQuadInput,
    batch_len: u32,
    voxel_flags_8000: [*]const u16,
    dedup_stride: u32,
) CullBatch64Outcome {
    var mask: u64 = 0;
    var batches: u32 = 0;
    var i: u32 = 0;

    const v_16: Vec8u = @splat(16);
    const v_6: Vec8u = @splat(6);
    const v_3: Vec8u = @splat(3);
    const v_stride: Vec8u = @splat(dedup_stride);
    const v_zero_u: Vec8u = @splat(0);
    const v_one_u: Vec8u = @splat(1);
    const v_two_i: Vec8i = @splat(2);
    const v_twenty_i: Vec8i = @splat(20);
    const v_400_i: Vec8i = @splat(400);
    const v_one_i: Vec8i = @splat(1);
    const v_has_cull: Vec8u = @splat(QUAD_FLAG_HAS_CULL_DIR);
    const v_skip_cull: Vec8u = @splat(QUAD_FLAG_SKIP_FAST_CULL);

    while (i + 8 <= batch_len) : (i += 8) {
        batches += 1;
        const q = quads_ptr + i;

        const lx: Vec8u = .{ q[0].local_x, q[1].local_x, q[2].local_x, q[3].local_x, q[4].local_x, q[5].local_x, q[6].local_x, q[7].local_x };
        const ly: Vec8u = .{ q[0].local_y, q[1].local_y, q[2].local_y, q[3].local_y, q[4].local_y, q[5].local_y, q[6].local_y, q[7].local_y };
        const lz: Vec8u = .{ q[0].local_z, q[1].local_z, q[2].local_z, q[3].local_z, q[4].local_z, q[5].local_z, q[6].local_z, q[7].local_z };
        const ndir: Vec8u = .{ q[0].nominal_dir, q[1].nominal_dir, q[2].nominal_dir, q[3].nominal_dir, q[4].nominal_dir, q[5].nominal_dir, q[6].nominal_dir, q[7].nominal_dir };
        const cdir: Vec8u = .{ q[0].cull_dir, q[1].cull_dir, q[2].cull_dir, q[3].cull_dir, q[4].cull_dir, q[5].cull_dir, q[6].cull_dir, q[7].cull_dir };
        const sdir: Vec8u = .{ q[0].shade_dir, q[1].shade_dir, q[2].shade_dir, q[3].shade_dir, q[4].shade_dir, q[5].shade_dir, q[6].shade_dir, q[7].shade_dir };
        const layer: Vec8u = .{ q[0].layer_id, q[1].layer_id, q[2].layer_id, q[3].layer_id, q[4].layer_id, q[5].layer_id, q[6].layer_id, q[7].layer_id };
        const qflags: Vec8u = .{ q[0].quad_flags, q[1].quad_flags, q[2].quad_flags, q[3].quad_flags, q[4].quad_flags, q[5].quad_flags, q[6].quad_flags, q[7].quad_flags };
        const slot: Vec8u = .{ q[0].baked_quad_slot, q[1].baked_quad_slot, q[2].baked_quad_slot, q[3].baked_quad_slot, q[4].baked_quad_slot, q[5].baked_quad_slot, q[6].baked_quad_slot, q[7].baked_quad_slot };

        const has_cull = (qflags & v_has_cull) != v_zero_u;
        const bad_cull = has_cull & (cdir >= v_6);
        const bad = (lx >= v_16) | (ly >= v_16) | (lz >= v_16) |
            (ndir >= v_6) | (sdir >= v_6) | (layer >= v_3) |
            (slot >= v_stride) | bad_cull;
        if (@reduce(.Or, bad)) {
            return .{ .visible_mask = 0, .batches_8 = batches, .invalid_arg = 1 };
        }

        const gx: Vec8i = @as(Vec8i, @intCast(lx)) + v_two_i;
        const gy: Vec8i = @as(Vec8i, @intCast(ly)) + v_two_i;
        const gz: Vec8i = @as(Vec8i, @intCast(lz)) + v_two_i;
        const center_idx: Vec8i = ((gz * v_twenty_i) + gy) * v_twenty_i + gx;

        const safe_cdir: Vec8u = @select(u32, has_cull, cdir, v_zero_u);
        const axis: Vec8u = safe_cdir >> @splat(1);
        const mag: Vec8i = @select(
            i32,
            axis == v_zero_u,
            v_twenty_i,
            @select(i32, axis == v_one_u, v_400_i, v_one_i),
        );
        const is_pos = (safe_cdir & v_one_u) != v_zero_u;
        const dir_step: Vec8i = @select(i32, is_pos, mag, -mag);

        const fast_cull = has_cull & ((qflags & v_skip_cull) == v_zero_u);
        const target_idx: Vec8u = @intCast(@select(i32, fast_cull, center_idx + dir_step, center_idx));

        const n_flags: Vec8u = .{
            voxel_flags_8000[target_idx[0]],
            voxel_flags_8000[target_idx[1]],
            voxel_flags_8000[target_idx[2]],
            voxel_flags_8000[target_idx[3]],
            voxel_flags_8000[target_idx[4]],
            voxel_flags_8000[target_idx[5]],
            voxel_flags_8000[target_idx[6]],
            voxel_flags_8000[target_idx[7]],
        };

        const opp_dir: Vec8u = safe_cdir ^ v_one_u;
        const shift_amt: @Vector(8, u5) = @intCast(@as(Vec8u, @splat(4)) + opp_dir);
        const opp_bit: Vec8u = v_one_u << shift_amt;

        const occluded = fast_cull & ((n_flags & opp_bit) != v_zero_u);
        const vis8: u8 = @bitCast(~occluded);
        mask |= (@as(u64, vis8) << @intCast(i));
    }

    while (i < batch_len) : (i += 1) {
        const q = quads_ptr[i];
        const has_cull = (q.quad_flags & QUAD_FLAG_HAS_CULL_DIR) != 0;
        if (q.local_x >= 16 or q.local_y >= 16 or q.local_z >= 16 or
            q.nominal_dir >= 6 or q.shade_dir >= 6 or q.layer_id >= 3 or
            q.baked_quad_slot >= dedup_stride or (has_cull and q.cull_dir >= 6))
        {
            return .{ .visible_mask = 0, .batches_8 = batches, .invalid_arg = 1 };
        }
        var vis = true;
        if (has_cull and (q.quad_flags & QUAD_FLAG_SKIP_FAST_CULL) == 0) {
            const c_idx: i32 = ((@as(i32, q.local_z) + 2) * 20 + (@as(i32, q.local_y) + 2)) * 20 + (@as(i32, q.local_x) + 2);
            const n_idx: usize = @intCast(c_idx + DIR_STEPS[q.cull_dir]);
            const opp: u4 = @intCast(q.cull_dir ^ 1);
            const opp_mask: u16 = @as(u16, 1) << (@as(u4, 4) + opp);
            if ((voxel_flags_8000[n_idx] & opp_mask) != 0) {
                vis = false;
            }
        }
        if (vis) {
            mask |= (@as(u64, 1) << @intCast(i));
        }
    }

    return .{
        .visible_mask = mask,
        .batches_8 = batches,
        .invalid_arg = 0,
    };
}

test "avx2_mesher_v4 8-wide hidden-face culling culls full-cube neighbors and validates bounds" {
    var flags: [8000]u16 = [_]u16{1} ** 8000;
    const center_5_5_5: usize = ((5 + 2) * 20 + (5 + 2)) * 20 + (5 + 2);
    flags[center_5_5_5 + 20] = (@as(u16, 1) << 4);

    var quads: [9]RawMeshQuadInput = [_]RawMeshQuadInput{std.mem.zeroes(RawMeshQuadInput)} ** 9;
    for (0..9) |idx| {
        quads[idx].local_x = 5;
        quads[idx].local_y = 5;
        quads[idx].local_z = 5;
        quads[idx].nominal_dir = 1;
        quads[idx].cull_dir = 1;
        quads[idx].shade_dir = 1;
        quads[idx].layer_id = 0;
        quads[idx].baked_quad_slot = 0;
        quads[idx].quad_flags = if (idx == 0 or idx == 8)
            QUAD_FLAG_HAS_CULL_DIR
        else if (idx == 1)
            (QUAD_FLAG_HAS_CULL_DIR | QUAD_FLAG_SKIP_FAST_CULL)
        else
            0;
    }

    const res = evaluateHiddenFaceCull64Avx2(&quads, 9, &flags, 4);
    try std.testing.expectEqual(@as(u32, 0), res.invalid_arg);
    try std.testing.expectEqual(@as(u32, 1), res.batches_8);
    try std.testing.expectEqual(@as(u64, 0b0_1111_1110), res.visible_mask);
}
