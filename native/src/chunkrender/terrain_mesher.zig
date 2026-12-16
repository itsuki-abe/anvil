const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");
const avx2_kernels = @import("avx2_kernels");
const cpu_features = @import("../spatial/phase1b_exports.zig").cpu_features;
const exp = @import("mesher_v4_exports.zig");

const Vec4f = @Vector(4, f32);

const DIR_STEPS = [6]i32{ -20, 20, -400, 400, -1, 1 };

const ADJ_CORNERS = [6][4]u3{
    .{ 4, 5, 2, 3 },
    .{ 5, 4, 2, 3 },
    .{ 1, 0, 5, 4 },
    .{ 4, 5, 0, 1 },
    .{ 1, 0, 2, 3 },
    .{ 0, 1, 2, 3 },
};

const VERT_WEIGHT_INDICES = [6][4][8]u4{
    .{
        .{ 10, 3, 10, 9, 4, 9, 4, 3 },
        .{ 10, 2, 10, 8, 4, 8, 4, 2 },
        .{ 11, 2, 11, 8, 5, 8, 5, 2 },
        .{ 11, 3, 11, 9, 5, 9, 5, 3 },
    },
    .{
        .{ 5, 3, 5, 9, 11, 9, 11, 3 },
        .{ 5, 2, 5, 8, 11, 8, 11, 2 },
        .{ 4, 2, 4, 8, 10, 8, 10, 2 },
        .{ 4, 3, 4, 9, 10, 9, 10, 3 },
    },
    .{
        .{ 1, 10, 1, 4, 7, 4, 7, 10 },
        .{ 1, 11, 1, 5, 7, 5, 7, 11 },
        .{ 0, 11, 0, 5, 6, 5, 6, 11 },
        .{ 0, 10, 0, 4, 6, 4, 6, 10 },
    },
    .{
        .{ 1, 10, 7, 10, 7, 4, 1, 4 },
        .{ 0, 10, 6, 10, 6, 4, 0, 4 },
        .{ 0, 11, 6, 11, 6, 5, 0, 5 },
        .{ 1, 11, 7, 11, 7, 5, 1, 5 },
    },
    .{
        .{ 1, 3, 1, 9, 7, 9, 7, 3 },
        .{ 1, 2, 1, 8, 7, 8, 7, 2 },
        .{ 0, 2, 0, 8, 6, 8, 6, 2 },
        .{ 0, 3, 0, 9, 6, 9, 6, 3 },
    },
    .{
        .{ 6, 3, 6, 9, 0, 9, 0, 3 },
        .{ 6, 2, 6, 8, 0, 8, 0, 2 },
        .{ 7, 2, 7, 8, 1, 8, 1, 2 },
        .{ 7, 3, 7, 9, 1, 9, 1, 3 },
    },
};

const AMBIENT_REMAP = [6][4]u2{
    .{ 0, 1, 2, 3 },
    .{ 2, 3, 0, 1 },
    .{ 3, 0, 1, 2 },
    .{ 0, 1, 2, 3 },
    .{ 3, 0, 1, 2 },
    .{ 1, 2, 3, 0 },
};

inline fn javaF2I(a: f32) i32 {
    if (std.math.isNan(a)) return 0;
    if (a >= 2147483648.0) return std.math.maxInt(i32);
    if (a <= -2147483648.0) return std.math.minInt(i32);
    return @intFromFloat(a);
}

pub inline fn javaMathRoundF32(a: f32) i32 {
    const int_bits: i32 = @bitCast(a);
    const biased_exp: i32 = (int_bits & 0x7F80_0000) >> 23;
    const shift: i32 = 149 - biased_exp;
    if ((shift & -32) == 0) {
        var r: i32 = (int_bits & 0x007F_FFFF) | 0x0080_0000;
        if (int_bits < 0) {
            r = -r;
        }
        const sh: u5 = @intCast(shift);
        return ((r >> sh) + 1) >> 1;
    }
    return javaF2I(a);
}

pub inline fn packPositionChannel(f: f32) u32 {
    @setFloatMode(.strict);
    const scaled: f32 = f * 15.0;
    const rounded: i32 = javaMathRoundF32(scaled);
    return @as(u32, @bitCast(rounded +% 7)) & 0xFF;
}

inline fn as8BitChannel(val: f32) i32 {
    @setFloatMode(.strict);
    return javaF2I(@floor(val * 255.0));
}

inline fn clamp01(val: f32) f32 {
    @setFloatMode(.strict);
    if (val < 0.0) return 0.0;
    if (val > 1.0) return 1.0;
    return val;
}

inline fn scaleBrightnessByte(b_short: i32, scale: f32) u8 {
    @setFloatMode(.strict);
    const b_i16: i16 = @truncate(b_short);
    const prod: f32 = @as(f32, @floatFromInt(b_i16)) * scale;
    const tr: i32 = javaF2I(prod);
    if (tr <= 0) return 0;
    if (tr >= 255) return 255;
    return @intCast(tr);
}

inline fn clampShortToByteMask(b_short: i32) u8 {
    const u: u32 = @bitCast(b_short);
    return @truncate(u & 0xFF);
}

inline fn readSelfLight(voxel_light_8000: [*]const u32, idx: i32) u32 {
    return voxel_light_8000[@intCast(idx)] & 0x00FF_00FF;
}

inline fn readFlatLightForCenter(
    voxel_flags_8000: [*]const u16,
    voxel_light_8000: [*]const u32,
    center_idx: i32,
    light_idx: i32,
    has_raw_msb: bool,
    self_emission: u32,
) u32 {
    if ((voxel_flags_8000[@intCast(center_idx)] & exp.ANVIL_VOXEL_FLAG_EMISSIVE) != 0) {
        return 0x00F0_00F0;
    }
    const raw_word: u32 = voxel_light_8000[@intCast(light_idx)];
    var packed_lc: u32 = undefined;
    if (has_raw_msb) {
        const msb: u32 = raw_word >> 24;
        const r_blk: u32 = msb & 0x0F;
        const r_sky: u32 = (msb >> 4) & 0x0F;
        packed_lc = (r_blk << 4) | (r_sky << 20);
    } else {
        packed_lc = raw_word & 0x00FF_00FF;
    }
    const cur_blk: u32 = (packed_lc >> 4) & 0x0F;
    if (cur_blk < self_emission) {
        return (packed_lc & 0x00FF_0000) | ((self_emission & 0x0F) << 4);
    }
    return packed_lc;
}

inline fn readShade(voxel_shade_8000: [*]const u32, idx: i32) f32 {
    return @bitCast(voxel_shade_8000[@intCast(idx)]);
}

inline fn isPermeable(voxel_flags_8000: [*]const u16, idx: i32) bool {
    return (voxel_flags_8000[@intCast(idx)] & exp.ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE) != 0;
}

inline fn isSolidRender(voxel_flags_8000: [*]const u16, idx: i32) bool {
    return (voxel_flags_8000[@intCast(idx)] & exp.ANVIL_VOXEL_FLAG_SOLID_RENDER) != 0;
}

inline fn isCollisionFull(voxel_flags_8000: [*]const u16, idx: i32) bool {
    return (voxel_flags_8000[@intCast(idx)] & exp.ANVIL_VOXEL_FLAG_COLLISION_FULL_BLOCK) != 0;
}

inline fn smoothBlendVanilla(n1_in: u32, n2_in: u32, n3_in: u32, center: u32) u32 {
    var n1 = n1_in;
    var n2 = n2_in;
    var n3 = n3_in;
    if (((center >> 20) & 15) > 2 or ((center >> 4) & 15) > 2) {
        if (n1 == 0) {
            n1 = center;
        } else if (((n1 >> 20) & 15) == 0) {
            n1 |= center & 0x00FF_0000;
        }
        if (n2 == 0) {
            n2 = center;
        } else if (((n2 >> 20) & 15) == 0) {
            n2 |= center & 0x00FF_0000;
        }
        if (n3 == 0) {
            n3 = center;
        } else if (((n3 >> 20) & 15) == 0) {
            n3 |= center & 0x00FF_0000;
        }
    }
    return ((n1 +% n2 +% n3 +% center) >> 2) & 0x00FF_00FF;
}

inline fn smoothWeightedBlend(c1: u32, c2: u32, c3: u32, c4: u32, w1: f32, w2: f32, w3: f32, w4: f32) u32 {
    @setFloatMode(.strict);
    const s1: f32 = @floatFromInt((c1 >> 16) & 0xFF);
    const s2: f32 = @floatFromInt((c2 >> 16) & 0xFF);
    const s3: f32 = @floatFromInt((c3 >> 16) & 0xFF);
    const s4: f32 = @floatFromInt((c4 >> 16) & 0xFF);
    const b1: f32 = @floatFromInt(c1 & 0xFF);
    const b2: f32 = @floatFromInt(c2 & 0xFF);
    const b3: f32 = @floatFromInt(c3 & 0xFF);
    const b4: f32 = @floatFromInt(c4 & 0xFF);

    const sky_f: f32 = (((s1 * w1) + (s2 * w2)) + (s3 * w3)) + (s4 * w4);
    const blk_f: f32 = (((b1 * w1) + (b2 * w2)) + (b3 * w3)) + (b4 * w4);
    const sky_u: u32 = @as(u32, @bitCast(javaF2I(sky_f))) & 0xFF;
    const blk_u: u32 = @as(u32, @bitCast(javaF2I(blk_f))) & 0xFF;
    return blk_u | (sky_u << 16);
}

const QuadShapeInfo = struct {
    face_shape: [12]f32,
    face_partial: bool,
    face_cubic: bool,
    is_axis_aligned: bool,
};

inline fn prepareQuadShape(vert_bits: *const [12]u32, dir: u3, coll_full: bool, compute_ao_shape: bool) QuadShapeInfo {
    @setFloatMode(.strict);
    var min_x: f32 = 32.0;
    var min_y: f32 = 32.0;
    var min_z: f32 = 32.0;
    var max_x: f32 = -32.0;
    var max_y: f32 = -32.0;
    var max_z: f32 = -32.0;

    inline for (0..4) |i| {
        const x: f32 = @bitCast(vert_bits[i * 3 + 0]);
        const y: f32 = @bitCast(vert_bits[i * 3 + 1]);
        const z: f32 = @bitCast(vert_bits[i * 3 + 2]);
        if (x < min_x) min_x = x;
        if (y < min_y) min_y = y;
        if (z < min_z) min_z = z;
        if (x > max_x) max_x = x;
        if (y > max_y) max_y = y;
        if (z > max_z) max_z = z;
    }

    var shape: [12]f32 = undefined;
    if (compute_ao_shape) {
        shape[0] = min_y;
        shape[1] = max_y;
        shape[2] = min_z;
        shape[3] = max_z;
        shape[4] = min_x;
        shape[5] = max_x;
        shape[6] = 1.0 - min_y;
        shape[7] = 1.0 - max_y;
        shape[8] = 1.0 - min_z;
        shape[9] = 1.0 - max_z;
        shape[10] = 1.0 - min_x;
        shape[11] = 1.0 - max_x;
    }

    const min_eps: f32 = 1.0e-4;
    const max_eps: f32 = 0.9999;

    const face_partial = switch (dir) {
        0, 1 => (min_x >= min_eps or min_z >= min_eps or max_x <= max_eps or max_z <= max_eps),
        2, 3 => (min_x >= min_eps or min_y >= min_eps or max_x <= max_eps or max_y <= max_eps),
        4, 5 => (min_y >= min_eps or min_z >= min_eps or max_y <= max_eps or max_z <= max_eps),
        else => unreachable,
    };

    const face_cubic = switch (dir) {
        0 => (min_y == max_y and (min_y < min_eps or coll_full)),
        1 => (min_y == max_y and (max_y > max_eps or coll_full)),
        2 => (min_z == max_z and (min_z < min_eps or coll_full)),
        3 => (min_z == max_z and (max_z > max_eps or coll_full)),
        4 => (min_x == max_x and (min_x < min_eps or coll_full)),
        5 => (min_x == max_x and (max_x > max_eps or coll_full)),
        else => unreachable,
    };

    const axis_aligned = switch (dir) {
        0, 1 => (min_y == max_y),
        2, 3 => (min_z == max_z),
        4, 5 => (min_x == max_x),
        else => unreachable,
    };

    return .{
        .face_shape = shape,
        .face_partial = face_partial,
        .face_cubic = face_cubic,
        .is_axis_aligned = axis_aligned,
    };
}

const LitQuadOutcome = struct {
    brightness: [4]u8,
    light: [4]u32,
};

fn lightQuadVanillaAo(
    voxel_flags_8000: [*]const u16,
    voxel_shade_8000: [*]const u32,
    voxel_light_8000: [*]const u32,
    center_idx: i32,
    dir: u3,
    dir_shade: f32,
    shape_info: *const QuadShapeInfo,
) LitQuadOutcome {
    @setFloatMode(.strict);
    const step_dir = DIR_STEPS[dir];
    const base_idx: i32 = if (shape_info.face_cubic) center_idx + step_dir else center_idx;
    const corners = ADJ_CORNERS[dir];

    const c0_step = DIR_STEPS[corners[0]];
    const c1_step = DIR_STEPS[corners[1]];
    const c2_step = DIR_STEPS[corners[2]];
    const c3_step = DIR_STEPS[corners[3]];

    const p0 = base_idx + c0_step;
    const light0 = readSelfLight(voxel_light_8000, p0);
    const shade0 = readShade(voxel_shade_8000, p0);

    const p1 = base_idx + c1_step;
    const light1 = readSelfLight(voxel_light_8000, p1);
    const shade1 = readShade(voxel_shade_8000, p1);

    const p2 = base_idx + c2_step;
    const light2 = readSelfLight(voxel_light_8000, p2);
    const shade2 = readShade(voxel_shade_8000, p2);

    const p3 = base_idx + c3_step;
    const light3 = readSelfLight(voxel_light_8000, p3);
    const shade3 = readShade(voxel_shade_8000, p3);

    const lp0 = isPermeable(voxel_flags_8000, p0 + step_dir);
    const lp1 = isPermeable(voxel_flags_8000, p1 + step_dir);
    const lp2 = isPermeable(voxel_flags_8000, p2 + step_dir);
    const lp3 = isPermeable(voxel_flags_8000, p3 + step_dir);

    var shade02: f32 = undefined;
    var light02: u32 = undefined;
    if (!lp2 and !lp0) {
        shade02 = shade0;
        light02 = light0;
    } else {
        const p02 = p0 + c2_step;
        shade02 = readShade(voxel_shade_8000, p02);
        light02 = readSelfLight(voxel_light_8000, p02);
    }

    var shade03: f32 = undefined;
    var light03: u32 = undefined;
    if (!lp3 and !lp0) {
        shade03 = shade0;
        light03 = light0;
    } else {
        const p03 = p0 + c3_step;
        shade03 = readShade(voxel_shade_8000, p03);
        light03 = readSelfLight(voxel_light_8000, p03);
    }

    var shade12: f32 = undefined;
    var light12: u32 = undefined;
    if (!lp2 and !lp1) {
        shade12 = shade0;
        light12 = light0;
    } else {
        const p12 = p1 + c2_step;
        shade12 = readShade(voxel_shade_8000, p12);
        light12 = readSelfLight(voxel_light_8000, p12);
    }

    var shade13: f32 = undefined;
    var light13: u32 = undefined;
    if (!lp3 and !lp1) {
        shade13 = shade0;
        light13 = light0;
    } else {
        const p13 = p1 + c3_step;
        shade13 = readShade(voxel_shade_8000, p13);
        light13 = readSelfLight(voxel_light_8000, p13);
    }

    const next_idx = center_idx + step_dir;
    const light_center: u32 = if (shape_info.face_cubic or !isSolidRender(voxel_flags_8000, next_idx))
        readSelfLight(voxel_light_8000, next_idx)
    else
        readSelfLight(voxel_light_8000, center_idx);

    const shade_center: f32 = readShade(voxel_shade_8000, base_idx);
    const remap = AMBIENT_REMAP[dir];

    const t1: f32 = (((shade3 + shade0) + shade03) + shade_center) * 0.25;
    const t2: f32 = (((shade2 + shade0) + shade02) + shade_center) * 0.25;
    const t3: f32 = (((shade2 + shade1) + shade12) + shade_center) * 0.25;
    const t4: f32 = (((shade3 + shade1) + shade13) + shade_center) * 0.25;

    const tc1: u32 = smoothBlendVanilla(light3, light0, light03, light_center);
    const tc2: u32 = smoothBlendVanilla(light2, light0, light02, light_center);
    const tc3: u32 = smoothBlendVanilla(light2, light1, light12, light_center);
    const tc4: u32 = smoothBlendVanilla(light3, light1, light13, light_center);

    var out: LitQuadOutcome = undefined;

    if (shape_info.face_partial) {
        const fs = &shape_info.face_shape;
        const wi = &VERT_WEIGHT_INDICES[dir];

        const w01: Vec4f = Vec4f{ fs[wi[0][0]], fs[wi[1][0]], fs[wi[2][0]], fs[wi[3][0]] } *
            Vec4f{ fs[wi[0][1]], fs[wi[1][1]], fs[wi[2][1]], fs[wi[3][1]] };
        const w23: Vec4f = Vec4f{ fs[wi[0][2]], fs[wi[1][2]], fs[wi[2][2]], fs[wi[3][2]] } *
            Vec4f{ fs[wi[0][3]], fs[wi[1][3]], fs[wi[2][3]], fs[wi[3][3]] };
        const w45: Vec4f = Vec4f{ fs[wi[0][4]], fs[wi[1][4]], fs[wi[2][4]], fs[wi[3][4]] } *
            Vec4f{ fs[wi[0][5]], fs[wi[1][5]], fs[wi[2][5]], fs[wi[3][5]] };
        const w67: Vec4f = Vec4f{ fs[wi[0][6]], fs[wi[1][6]], fs[wi[2][6]], fs[wi[3][6]] } *
            Vec4f{ fs[wi[0][7]], fs[wi[1][7]], fs[wi[2][7]], fs[wi[3][7]] };

        const blended: Vec4f = (((@as(Vec4f, @splat(t1)) * w01) + (@as(Vec4f, @splat(t2)) * w23)) +
            (@as(Vec4f, @splat(t3)) * w45)) + (@as(Vec4f, @splat(t4)) * w67);

        inline for (0..4) |lane| {
            const dst_v = remap[lane];
            const b_raw = as8BitChannel(clamp01(blended[lane]));
            out.brightness[dst_v] = scaleBrightnessByte(b_raw, dir_shade);
            out.light[dst_v] = smoothWeightedBlend(tc1, tc2, tc3, tc4, w01[lane], w23[lane], w45[lane], w67[lane]);
        }
    } else {
        out.light[remap[0]] = tc1;
        out.light[remap[1]] = tc2;
        out.light[remap[2]] = tc3;
        out.light[remap[3]] = tc4;
        out.brightness[remap[0]] = scaleBrightnessByte(as8BitChannel(t1), dir_shade);
        out.brightness[remap[1]] = scaleBrightnessByte(as8BitChannel(t2), dir_shade);
        out.brightness[remap[2]] = scaleBrightnessByte(as8BitChannel(t3), dir_shade);
        out.brightness[remap[3]] = scaleBrightnessByte(as8BitChannel(t4), dir_shade);
    }

    return out;
}

const NeoCalculatedFace = struct {
    brightness: [4]f32,
    lightmap: [4]u32,
};

inline fn blendNeoForgeFaceCorner(
    la_in: u32,
    lb_in: u32,
    lc_in: u32,
    li_in: u32,
    ca: bool,
    cb: bool,
    cc: bool,
    ci: bool,
) u32 {
    const ba: u32 = la_in & 0xFF;
    const bb: u32 = lb_in & 0xFF;
    const bc: u32 = lc_in & 0xFF;
    const bi: u32 = li_in & 0xFF;

    const sa: u32 = (la_in >> 16) & 0xFF;
    const sb: u32 = (lb_in >> 16) & 0xFF;
    const sc: u32 = (lc_in >> 16) & 0xFF;
    const si: u32 = (li_in >> 16) & 0xFF;

    var min_blk: u32 = 0x10000;
    var min_sky: u32 = 0x10000;
    if (ca) {
        min_blk = ba;
        min_sky = sa;
    }
    if (cb) {
        if (bb < min_blk) min_blk = bb;
        if (sb < min_sky) min_sky = sb;
    }
    if (cc) {
        if (bc < min_blk) min_blk = bc;
        if (sc < min_sky) min_sky = sc;
    }
    if (ci) {
        if (bi < min_blk) min_blk = bi;
        if (si < min_sky) min_sky = si;
    }
    min_blk &= 0xFFFF;
    min_sky &= 0xFFFF;

    const pa: u32 = (@max(min_blk, ba) & 0xFF) | ((@max(min_sky, sa) & 0xFF) << 16);
    const pb: u32 = (@max(min_blk, bb) & 0xFF) | ((@max(min_sky, sb) & 0xFF) << 16);
    const pc: u32 = (@max(min_blk, bc) & 0xFF) | ((@max(min_sky, sc) & 0xFF) << 16);
    const pi: u32 = (@max(min_blk, bi) & 0xFF) | ((@max(min_sky, si) & 0xFF) << 16);

    return ((pa +% pb +% pc +% pi) >> 2) & 0x00FF_00FF;
}

fn calculateNeoForgeFullFace(
    voxel_flags_8000: [*]const u16,
    voxel_shade_8000: [*]const u32,
    voxel_light_8000: [*]const u32,
    center_idx: i32,
    dir: u3,
    level_brightness: f32,
    sample_outside: bool,
) NeoCalculatedFace {
    @setFloatMode(.strict);
    const sample_idx: i32 = if (sample_outside) center_idx + DIR_STEPS[dir] else center_idx;
    const corners = ADJ_CORNERS[dir];

    const c0_step = DIR_STEPS[corners[0]];
    const c1_step = DIR_STEPS[corners[1]];
    const c2_step = DIR_STEPS[corners[2]];
    const c3_step = DIR_STEPS[corners[3]];

    const s0 = sample_idx + c0_step;
    const sl0 = readSelfLight(voxel_light_8000, s0);
    const sb0 = readShade(voxel_shade_8000, s0);
    const sc0 = isPermeable(voxel_flags_8000, s0);

    const s1 = sample_idx + c1_step;
    const sl1 = readSelfLight(voxel_light_8000, s1);
    const sb1 = readShade(voxel_shade_8000, s1);
    const sc1 = isPermeable(voxel_flags_8000, s1);

    const s2 = sample_idx + c2_step;
    const sl2 = readSelfLight(voxel_light_8000, s2);
    const sb2 = readShade(voxel_shade_8000, s2);
    const sc2 = isPermeable(voxel_flags_8000, s2);

    const s3 = sample_idx + c3_step;
    const sl3 = readSelfLight(voxel_light_8000, s3);
    const sb3 = readShade(voxel_shade_8000, s3);
    const sc3 = isPermeable(voxel_flags_8000, s3);

    var cb0: f32 = undefined;
    var cl0: u32 = undefined;
    var cc0: bool = undefined;
    if (!sc2 and !sc0) {
        cb0 = sb0;
        cl0 = sl0;
        cc0 = false;
    } else {
        const p = s0 + c2_step;
        cb0 = readShade(voxel_shade_8000, p);
        cl0 = readSelfLight(voxel_light_8000, p);
        cc0 = isPermeable(voxel_flags_8000, p);
    }

    var cb1: f32 = undefined;
    var cl1: u32 = undefined;
    var cc1: bool = undefined;
    if (!sc3 and !sc0) {
        cb1 = sb0;
        cl1 = sl0;
        cc1 = false;
    } else {
        const p = s0 + c3_step;
        cb1 = readShade(voxel_shade_8000, p);
        cl1 = readSelfLight(voxel_light_8000, p);
        cc1 = isPermeable(voxel_flags_8000, p);
    }

    var cb2: f32 = undefined;
    var cl2: u32 = undefined;
    var cc2: bool = undefined;
    if (!sc2 and !sc1) {
        cb2 = sb1;
        cl2 = sl1;
        cc2 = false;
    } else {
        const p = s1 + c2_step;
        cb2 = readShade(voxel_shade_8000, p);
        cl2 = readSelfLight(voxel_light_8000, p);
        cc2 = isPermeable(voxel_flags_8000, p);
    }

    var cb3: f32 = undefined;
    var cl3: u32 = undefined;
    var cc3: bool = undefined;
    if (!sc3 and !sc1) {
        cb3 = sb1;
        cl3 = sl1;
        cc3 = false;
    } else {
        const p = s1 + c3_step;
        cb3 = readShade(voxel_shade_8000, p);
        cl3 = readSelfLight(voxel_light_8000, p);
        cc3 = isPermeable(voxel_flags_8000, p);
    }

    const ib = readShade(voxel_shade_8000, sample_idx);
    const il = readSelfLight(voxel_light_8000, sample_idx);
    const ic = isPermeable(voxel_flags_8000, sample_idx);

    return .{
        .brightness = .{
            ((((sb3 + sb0) + cb1) + ib) * 0.25) * level_brightness,
            ((((sb2 + sb0) + cb0) + ib) * 0.25) * level_brightness,
            ((((sb2 + sb1) + cb2) + ib) * 0.25) * level_brightness,
            ((((sb3 + sb1) + cb3) + ib) * 0.25) * level_brightness,
        },
        .lightmap = .{
            blendNeoForgeFaceCorner(sl3, sl0, cl1, il, sc3, sc0, cc1, ic),
            blendNeoForgeFaceCorner(sl2, sl0, cl0, il, sc2, sc0, cc0, ic),
            blendNeoForgeFaceCorner(sl2, sl1, cl2, il, sc2, sc1, cc2, ic),
            blendNeoForgeFaceCorner(sl3, sl1, cl3, il, sc3, sc1, cc3, ic),
        },
    };
}

inline fn computeNeoCornerWeights(dir: u3, x_in: f32, y_in: f32, z_in: f32) [4]f32 {
    @setFloatMode(.strict);
    const x = clamp01(x_in);
    const y = clamp01(y_in);
    const z = clamp01(z_in);
    return switch (dir) {
        0 => .{ (1.0 - x) * z, (1.0 - x) * (1.0 - z), x * (1.0 - z), x * z },
        1 => .{ x * z, x * (1.0 - z), (1.0 - x) * (1.0 - z), (1.0 - x) * z },
        2 => .{ y * (1.0 - x), y * x, (1.0 - y) * x, (1.0 - y) * (1.0 - x) },
        3 => .{ y * (1.0 - x), (1.0 - y) * (1.0 - x), (1.0 - y) * x, y * x },
        4 => .{ y * z, y * (1.0 - z), (1.0 - y) * (1.0 - z), (1.0 - y) * z },
        5 => .{ (1.0 - y) * z, (1.0 - y) * (1.0 - z), y * (1.0 - z), y * z },
        else => unreachable,
    };
}

inline fn computeNeoDepth(dir: u3, x: f32, y: f32, z: f32) f32 {
    @setFloatMode(.strict);
    return switch (dir) {
        0 => y,
        1 => 1.0 - y,
        2 => z,
        3 => 1.0 - z,
        4 => x,
        5 => 1.0 - x,
        else => unreachable,
    };
}

inline fn interpolateNeoBrightness(face: *const NeoCalculatedFace, w: [4]f32) f32 {
    @setFloatMode(.strict);
    return clamp01((((face.brightness[0] * w[0]) + (face.brightness[1] * w[1])) + (face.brightness[2] * w[2])) + (face.brightness[3] * w[3]));
}

inline fn lerpNeoLightmap(lm1: u32, w1: f32, lm2: u32, w2: f32) u32 {
    @setFloatMode(.strict);
    const b1: f32 = @floatFromInt(lm1 & 0xFF);
    const b2: f32 = @floatFromInt(lm2 & 0xFF);
    const blk: u32 = @as(u32, @bitCast(javaMathRoundF32((b1 * w1) + (b2 * w2)))) & 0xFF;

    const s1: f32 = @floatFromInt((lm1 >> 16) & 0xFF);
    const s2: f32 = @floatFromInt((lm2 >> 16) & 0xFF);
    const sky: u32 = @as(u32, @bitCast(javaMathRoundF32((s1 * w1) + (s2 * w2)))) & 0xFF;

    return blk | (sky << 16);
}

inline fn maxNeoLightmap(lm1: u32, lm2: u32) u32 {
    const blk = @max(lm1 & 0xFF, lm2 & 0xFF);
    const sky = @max((lm1 >> 16) & 0xFF, (lm2 >> 16) & 0xFF);
    return blk | (sky << 16);
}

inline fn computePackedQuadNormal(vert_bits: *const [12]u32) u32 {
    @setFloatMode(.strict);
    const p0x: f32 = @bitCast(vert_bits[0]);
    const p0y: f32 = @bitCast(vert_bits[1]);
    const p0z: f32 = @bitCast(vert_bits[2]);
    const p1x: f32 = @bitCast(vert_bits[3]);
    const p1y: f32 = @bitCast(vert_bits[4]);
    const p1z: f32 = @bitCast(vert_bits[5]);
    const p2x: f32 = @bitCast(vert_bits[6]);
    const p2y: f32 = @bitCast(vert_bits[7]);
    const p2z: f32 = @bitCast(vert_bits[8]);
    const p3x: f32 = @bitCast(vert_bits[9]);
    const p3y: f32 = @bitCast(vert_bits[10]);
    const p3z: f32 = @bitCast(vert_bits[11]);

    const dx0 = p3x - p1x;
    const dy0 = p3y - p1y;
    const dz0 = p3z - p1z;
    const dx1 = p2x - p0x;
    const dy1 = p2y - p0y;
    const dz1 = p2z - p0z;

    var nx = (dy1 * dz0) - (dz1 * dy0);
    var ny = (dz1 * dx0) - (dx1 * dz0);
    var nz = (dx1 * dy0) - (dy1 * dx0);

    const sq = ((nx * nx) + (ny * ny)) + (nz * nz);
    const len: f32 = @floatCast(@sqrt(@as(f64, sq)));
    if (len > 0.0) {
        nx /= len;
        ny /= len;
        nz /= len;
    }

    const bx: u32 = @as(u8, @bitCast(@as(i8, @truncate(javaMathRoundF32(nx * 127.0)))));
    const by: u32 = @as(u8, @bitCast(@as(i8, @truncate(javaMathRoundF32(ny * 127.0)))));
    const bz: u32 = @as(u8, @bitCast(@as(i8, @truncate(javaMathRoundF32(nz * 127.0)))));
    return bx | (by << 8) | (bz << 16);
}

inline fn unpackNormalComponent(packed_n: u32, axis: u2) f32 {
    @setFloatMode(.strict);
    const shift: u5 = @as(u5, axis) * 8;
    const byte_u8: u8 = @truncate(packed_n >> shift);
    const signed_b: i8 = @bitCast(byte_u8);
    return @as(f32, @floatFromInt(signed_b)) / 127.0;
}

fn lightQuadNeoForgeAo(
    voxel_flags_8000: [*]const u16,
    voxel_shade_8000: [*]const u32,
    voxel_light_8000: [*]const u32,
    center_idx: i32,
    dir: u3,
    shade_dir: u3,
    has_shade_override: bool,
    cardinals: *const [6]f32,
    vert_bits: *const [12]u32,
    coll_full: bool,
    shape_info: *const QuadShapeInfo,
) LitQuadOutcome {
    @setFloatMode(.strict);
    var out: LitQuadOutcome = undefined;

    if (shape_info.is_axis_aligned) {
        const lvl_b = if (has_shade_override) cardinals[shade_dir] else cardinals[dir];
        const full_face = calculateNeoForgeFullFace(
            voxel_flags_8000,
            voxel_shade_8000,
            voxel_light_8000,
            center_idx,
            dir,
            lvl_b,
            shape_info.face_cubic,
        );
        inline for (0..4) |v| {
            const vx: f32 = @bitCast(vert_bits[v * 3 + 0]);
            const vy: f32 = @bitCast(vert_bits[v * 3 + 1]);
            const vz: f32 = @bitCast(vert_bits[v * 3 + 2]);
            const w = computeNeoCornerWeights(dir, vx, vy, vz);
            out.brightness[v] = clampShortToByteMask(as8BitChannel(interpolateNeoBrightness(&full_face, w)));
            out.light[v] = smoothWeightedBlend(
                full_face.lightmap[0],
                full_face.lightmap[1],
                full_face.lightmap[2],
                full_face.lightmap[3],
                w[0],
                w[1],
                w[2],
                w[3],
            );
        }
        return out;
    }

    const packed_normal = computePackedQuadNormal(vert_bits);
    var cached_mask: u16 = 0;
    var cached_faces: [12]NeoCalculatedFace = undefined;

    for (0..4) |v| {
        const vx: f32 = @bitCast(vert_bits[v * 3 + 0]);
        const vy: f32 = @bitCast(vert_bits[v * 3 + 1]);
        const vz: f32 = @bitCast(vert_bits[v * 3 + 2]);

        var weighted_b: f32 = 0.0;
        var weighted_lm: u32 = 0;
        var max_b: f32 = 0.0;
        var max_lm: u32 = 0;

        inline for (0..3) |axis_usize| {
            const axis: u2 = @intCast(axis_usize);
            const nc = unpackNormalComponent(packed_n_val: {
                break :packed_n_val packed_normal;
            }, axis);
            if (nc != 0.0) {
                const axis_dir: u3 = switch (axis) {
                    0 => if (nc > 0.0) 5 else 4,
                    1 => if (nc > 0.0) 1 else 0,
                    2 => if (nc > 0.0) 3 else 2,
                    else => unreachable,
                };
                const depth = computeNeoDepth(axis_dir, vx, vy, vz);
                const sample_out = (depth < 1.0e-4) or coll_full;
                const slot_idx: u4 = @as(u4, axis_dir) + (if (sample_out) @as(u4, 6) else @as(u4, 0));
                const slot_bit: u16 = @as(u16, 1) << slot_idx;
                if ((cached_mask & slot_bit) == 0) {
                    const lvl_b = if (has_shade_override) cardinals[shade_dir] else cardinals[axis_dir];
                    cached_faces[slot_idx] = calculateNeoForgeFullFace(
                        voxel_flags_8000,
                        voxel_shade_8000,
                        voxel_light_8000,
                        center_idx,
                        axis_dir,
                        lvl_b,
                        sample_out,
                    );
                    cached_mask |= slot_bit;
                }
                const ff = &cached_faces[slot_idx];
                const w = computeNeoCornerWeights(axis_dir, vx, vy, vz);
                const b = interpolateNeoBrightness(ff, w);
                const lm = smoothWeightedBlend(ff.lightmap[0], ff.lightmap[1], ff.lightmap[2], ff.lightmap[3], w[0], w[1], w[2], w[3]);

                const aw = nc * nc;
                weighted_b += b * aw;
                weighted_lm = lerpNeoLightmap(weighted_lm, 1.0, lm, aw);
                if (b > max_b) max_b = b;
                max_lm = maxNeoLightmap(max_lm, lm);
            }
        }

        const final_b = clamp01((weighted_b * 0.75) + (max_b * 0.25));
        out.brightness[v] = clampShortToByteMask(as8BitChannel(final_b));
        out.light[v] = lerpNeoLightmap(weighted_lm, 0.75, max_lm, 0.25);
    }

    return out;
}

const IndigoGeometryFlags = struct {
    is_parallel: bool,
    on_face: bool,
    is_cubic: bool,
};

inline fn indigoDirectionAxis(dir: u3) usize {
    return switch (dir) {
        0, 1 => 1,
        2, 3 => 2,
        4, 5 => 0,
        else => unreachable,
    };
}

inline fn isIndigoParallelToFace(dir: u3, vert_bits: *const [12]u32) bool {
    @setFloatMode(.strict);
    const axis = indigoDirectionAxis(dir);
    const v0: f32 = @bitCast(vert_bits[axis]);
    const v1: f32 = @bitCast(vert_bits[3 + axis]);
    const v2: f32 = @bitCast(vert_bits[6 + axis]);
    const v3: f32 = @bitCast(vert_bits[9 + axis]);
    return (@abs(v1 - v0) < 1.0e-5) and (@abs(v2 - v0) < 1.0e-5) and (@abs(v3 - v0) < 1.0e-5);
}

fn computeIndigoLightFace(vert_bits: *const [12]u32, nominal_dir: u3, has_nominal: bool) u3 {
    @setFloatMode(.strict);
    if (has_nominal and isIndigoParallelToFace(nominal_dir, vert_bits)) {
        return nominal_dir;
    }
    const p0x: f32 = @bitCast(vert_bits[0]);
    const p0y: f32 = @bitCast(vert_bits[1]);
    const p0z: f32 = @bitCast(vert_bits[2]);
    const p1x: f32 = @bitCast(vert_bits[3]);
    const p1y: f32 = @bitCast(vert_bits[4]);
    const p1z: f32 = @bitCast(vert_bits[5]);
    const p2x: f32 = @bitCast(vert_bits[6]);
    const p2y: f32 = @bitCast(vert_bits[7]);
    const p2z: f32 = @bitCast(vert_bits[8]);
    const p3x: f32 = @bitCast(vert_bits[9]);
    const p3y: f32 = @bitCast(vert_bits[10]);
    const p3z: f32 = @bitCast(vert_bits[11]);

    const dx1 = p2x - p0x;
    const dy1 = p2y - p0y;
    const dz1 = p2z - p0z;
    const dx2 = p3x - p1x;
    const dy2 = p3y - p1y;
    const dz2 = p3z - p1z;

    var nx = (dy1 * dz2) - (dz1 * dy2);
    var ny = (dz1 * dx2) - (dx1 * dz2);
    var nz = (dx1 * dy2) - (dy1 * dx2);

    const sq = ((nx * nx) + (ny * ny)) + (nz * nz);
    const len: f32 = @floatCast(@sqrt(@as(f64, sq)));
    if (len > 0.0) {
        nx /= len;
        ny /= len;
        nz /= len;
    }

    var axis: u2 = 1;
    var max_abs: f32 = @abs(ny);
    const abs_x: f32 = @abs(nx);
    if (abs_x > max_abs) {
        axis = 0;
        max_abs = abs_x;
    }
    if (@abs(nz) > max_abs) {
        axis = 2;
    }

    return switch (axis) {
        0 => if (nx > 0.0) 5 else 4,
        1 => if (ny > 0.0) 1 else 0,
        2 => if (nz > 0.0) 3 else 2,
        else => unreachable,
    };
}

fn computeIndigoGeometryFlags(vert_bits: *const [12]u32, light_face: u3) IndigoGeometryFlags {
    @setFloatMode(.strict);
    const parallel = isIndigoParallelToFace(light_face, vert_bits);
    var on_face = false;
    if (parallel) {
        const axis = indigoDirectionAxis(light_face);
        const c: f32 = @bitCast(vert_bits[axis]);
        on_face = if ((light_face & 1) != 0) (c >= 0.9999) else (c <= 1.0e-4);
    }

    const ax0: usize = switch (light_face) {
        4, 5 => 1,
        0, 1 => 0,
        2, 3 => 1,
        else => unreachable,
    };
    const ax1: usize = switch (light_face) {
        4, 5 => 2,
        0, 1 => 2,
        2, 3 => 0,
        else => unreachable,
    };

    var mask: u8 = 0;
    var cubic = true;
    inline for (0..4) |v| {
        if (cubic) {
            const a: f32 = @bitCast(vert_bits[v * 3 + ax0]);
            const b: f32 = @bitCast(vert_bits[v * 3 + ax1]);
            if (a <= 1.0e-4) {
                if (b <= 1.0e-4) {
                    mask |= 1;
                } else if (b >= 0.9999) {
                    mask |= 2;
                } else {
                    cubic = false;
                }
            } else if (a >= 0.9999) {
                if (b <= 1.0e-4) {
                    mask |= 4;
                } else if (b >= 0.9999) {
                    mask |= 8;
                } else {
                    cubic = false;
                }
            } else {
                cubic = false;
            }
        }
    }

    return .{
        .is_parallel = parallel,
        .on_face = on_face,
        .is_cubic = cubic and (mask == 15),
    };
}

inline fn indigoFirstCubicVertex(vert_bits: *const [12]u32, light_face: u3) u2 {
    @setFloatMode(.strict);
    const x: f32 = @bitCast(vert_bits[0]);
    const y: f32 = @bitCast(vert_bits[1]);
    const z: f32 = @bitCast(vert_bits[2]);
    var b0: bool = false;
    var b1: bool = false;
    switch (light_face) {
        0 => {
            b0 = x > 1.0e-4;
            b1 = z < 0.9999;
        },
        1 => {
            b0 = x > 1.0e-4;
            b1 = z > 1.0e-4;
        },
        2 => {
            b0 = x < 0.9999;
            b1 = y < 0.9999;
        },
        3 => {
            b0 = x > 1.0e-4;
            b1 = y < 0.9999;
        },
        4 => {
            b0 = z > 1.0e-4;
            b1 = y < 0.9999;
        },
        5 => {
            b0 = z < 0.9999;
            b1 = y < 0.9999;
        },
        else => unreachable,
    }
    var idx: u2 = 0;
    if (b0) idx ^= 1;
    if (b1) idx ^= 3;
    return idx;
}

fn calculateIndigoFullFace(
    voxel_flags_8000: [*]const u16,
    voxel_shade_8000: [*]const u32,
    voxel_light_8000: [*]const u32,
    center_idx: i32,
    dir: u3,
    level_brightness: f32,
    on_block_face: bool,
) NeoCalculatedFace {
    @setFloatMode(.strict);
    const next_idx = center_idx + DIR_STEPS[dir];
    const sample_idx: i32 = if (on_block_face) next_idx else center_idx;
    const corners = ADJ_CORNERS[dir];

    const c0_step = DIR_STEPS[corners[0]];
    const c1_step = DIR_STEPS[corners[1]];
    const c2_step = DIR_STEPS[corners[2]];
    const c3_step = DIR_STEPS[corners[3]];

    const s0 = sample_idx + c0_step;
    const sl0 = readSelfLight(voxel_light_8000, s0);
    const sb0 = readShade(voxel_shade_8000, s0);
    const sc0 = isPermeable(voxel_flags_8000, s0);

    const s1 = sample_idx + c1_step;
    const sl1 = readSelfLight(voxel_light_8000, s1);
    const sb1 = readShade(voxel_shade_8000, s1);
    const sc1 = isPermeable(voxel_flags_8000, s1);

    const s2 = sample_idx + c2_step;
    const sl2 = readSelfLight(voxel_light_8000, s2);
    const sb2 = readShade(voxel_shade_8000, s2);
    const sc2 = isPermeable(voxel_flags_8000, s2);

    const s3 = sample_idx + c3_step;
    const sl3 = readSelfLight(voxel_light_8000, s3);
    const sb3 = readShade(voxel_shade_8000, s3);
    const sc3 = isPermeable(voxel_flags_8000, s3);

    var cb0: f32 = undefined;
    var cl0: u32 = undefined;
    var cc0: bool = undefined;
    if (!sc2 and !sc0) {
        cb0 = sb0;
        cl0 = sl0;
        cc0 = false;
    } else {
        const p = s0 + c2_step;
        cb0 = readShade(voxel_shade_8000, p);
        cl0 = readSelfLight(voxel_light_8000, p);
        cc0 = isPermeable(voxel_flags_8000, p);
    }

    var cb1: f32 = undefined;
    var cl1: u32 = undefined;
    var cc1: bool = undefined;
    if (!sc3 and !sc0) {
        cb1 = sb0;
        cl1 = sl0;
        cc1 = false;
    } else {
        const p = s0 + c3_step;
        cb1 = readShade(voxel_shade_8000, p);
        cl1 = readSelfLight(voxel_light_8000, p);
        cc1 = isPermeable(voxel_flags_8000, p);
    }

    var cb2: f32 = undefined;
    var cl2: u32 = undefined;
    var cc2: bool = undefined;
    if (!sc2 and !sc1) {
        cb2 = sb1;
        cl2 = sl1;
        cc2 = false;
    } else {
        const p = s1 + c2_step;
        cb2 = readShade(voxel_shade_8000, p);
        cl2 = readSelfLight(voxel_light_8000, p);
        cc2 = isPermeable(voxel_flags_8000, p);
    }

    var cb3: f32 = undefined;
    var cl3: u32 = undefined;
    var cc3: bool = undefined;
    if (!sc3 and !sc1) {
        cb3 = sb1;
        cl3 = sl1;
        cc3 = false;
    } else {
        const p = s1 + c3_step;
        cb3 = readShade(voxel_shade_8000, p);
        cl3 = readSelfLight(voxel_light_8000, p);
        cc3 = isPermeable(voxel_flags_8000, p);
    }

    const use_next = on_block_face and !isSolidRender(voxel_flags_8000, next_idx);
    const center_sample_idx: i32 = if (use_next) next_idx else center_idx;
    const il = readSelfLight(voxel_light_8000, center_sample_idx);
    const ic = isPermeable(voxel_flags_8000, center_sample_idx);
    const ib = readShade(voxel_shade_8000, sample_idx);

    return .{
        .brightness = .{
            ((((sb3 + sb0) + cb1) + ib) * 0.25) * level_brightness,
            ((((sb2 + sb0) + cb0) + ib) * 0.25) * level_brightness,
            ((((sb2 + sb1) + cb2) + ib) * 0.25) * level_brightness,
            ((((sb3 + sb1) + cb3) + ib) * 0.25) * level_brightness,
        },
        .lightmap = .{
            blendNeoForgeFaceCorner(sl3, sl0, cl1, il, sc3, sc0, cc1, ic),
            blendNeoForgeFaceCorner(sl2, sl0, cl0, il, sc2, sc0, cc0, ic),
            blendNeoForgeFaceCorner(sl2, sl1, cl2, il, sc2, sc1, cc2, ic),
            blendNeoForgeFaceCorner(sl3, sl1, cl3, il, sc3, sc1, cc3, ic),
        },
    };
}

fn lightQuadFabricIndigoAo(
    voxel_flags_8000: [*]const u16,
    voxel_shade_8000: [*]const u32,
    voxel_light_8000: [*]const u32,
    center_idx: i32,
    nominal_dir: u3,
    has_nominal: bool,
    shade_dir: u3,
    has_shade_override: bool,
    cardinals: *const [6]f32,
    vert_bits: *const [12]u32,
    coll_full: bool,
) LitQuadOutcome {
    @setFloatMode(.strict);
    const lf = computeIndigoLightFace(vert_bits, nominal_dir, has_nominal);
    const sf: u3 = if (has_shade_override) shade_dir else lf;
    const gflags = computeIndigoGeometryFlags(vert_bits, lf);
    const on_block_face = gflags.on_face or (gflags.is_parallel and coll_full);
    const face = calculateIndigoFullFace(
        voxel_flags_8000,
        voxel_shade_8000,
        voxel_light_8000,
        center_idx,
        lf,
        cardinals[sf],
        on_block_face,
    );

    var out: LitQuadOutcome = undefined;
    if (gflags.is_cubic) {
        const first = indigoFirstCubicVertex(vert_bits, lf);
        const remap = AMBIENT_REMAP[lf];
        inline for (0..4) |lane_usize| {
            const lane: u2 = @intCast(lane_usize);
            const dst_v = remap[first +% lane];
            out.brightness[dst_v] = clampShortToByteMask(as8BitChannel(face.brightness[lane_usize]));
            out.light[dst_v] = face.lightmap[lane_usize];
        }
    } else {
        inline for (0..4) |v| {
            const vx: f32 = @bitCast(vert_bits[v * 3 + 0]);
            const vy: f32 = @bitCast(vert_bits[v * 3 + 1]);
            const vz: f32 = @bitCast(vert_bits[v * 3 + 2]);
            const w = computeNeoCornerWeights(lf, vx, vy, vz);
            const ao_v = (((face.brightness[0] * w[0]) + (face.brightness[1] * w[1])) + (face.brightness[2] * w[2])) + (face.brightness[3] * w[3]);
            out.brightness[v] = clampShortToByteMask(as8BitChannel(ao_v));
            out.light[v] = smoothWeightedBlend(
                face.lightmap[0],
                face.lightmap[1],
                face.lightmap[2],
                face.lightmap[3],
                w[0],
                w[1],
                w[2],
                w[3],
            );
        }
    }
    return out;
}

fn evaluateCullBatch64Portable(
    quads_ptr: [*]const exp.MeshQuadInput,
    batch_len: u32,
    voxel_flags_8000: [*]const u16,
    dedup_stride: u32,
) avx2_kernels.mesher_v4.CullBatch64Outcome {
    var mask: u64 = 0;
    var i: u32 = 0;
    while (i < batch_len) : (i += 1) {
        const q = quads_ptr[i];
        const has_cull = (q.quad_flags & exp.ANVIL_QUAD_FLAG_HAS_CULL_DIR) != 0;
        if (q.local_x >= 16 or q.local_y >= 16 or q.local_z >= 16 or
            q.nominal_dir >= 6 or q.shade_dir >= 6 or q.layer_id >= 3 or
            q.baked_quad_slot >= dedup_stride or (has_cull and q.cull_dir >= 6))
        {
            return .{ .visible_mask = 0, .batches_8 = 0, .invalid_arg = 1 };
        }
        var vis = true;
        if (has_cull and (q.quad_flags & exp.ANVIL_QUAD_FLAG_SKIP_FAST_CULL) == 0) {
            const c_idx: i32 = ((@as(i32, q.local_z) + 2) * 20 + (@as(i32, q.local_y) + 2)) * 20 + (@as(i32, q.local_x) + 2);
            const n_idx: usize = @intCast(c_idx + DIR_STEPS[q.cull_dir]);
            const opp: u4 = @intCast(q.cull_dir ^ 1);
            const opp_mask: u16 = @as(u16, 1) << (exp.ANVIL_VOXEL_OPAQUE_FACE_SHIFT + opp);
            if ((voxel_flags_8000[n_idx] & opp_mask) != 0) {
                vis = false;
            }
        }
        if (vis) {
            mask |= (@as(u64, 1) << @intCast(i));
        }
    }
    return .{ .visible_mask = mask, .batches_8 = 0, .invalid_arg = 0 };
}

inline fn applyQuadEmissionAndPackRg8(light_coords: u32, emission: u8) u16 {
    const lc: u32 = if (emission == 0)
        light_coords
    else blk: {
        const em: u32 = emission;
        const s: u32 = @max((light_coords >> 20) & 15, em);
        const b: u32 = @max((light_coords >> 4) & 15, em);
        break :blk (b << 4) | (s << 20);
    };
    return @intCast((lc & 0xFF) | ((lc >> 8) & 0xFF00));
}


fn partitionFacesInto7Buckets(buf: [*]u8, counts: [7]u32) void {
    var write_pos: [7]u32 = undefined;
    var ends: [7]u32 = undefined;
    var acc: u32 = 0;
    inline for (0..7) |b| {
        write_pos[b] = acc;
        acc += counts[b];
        ends[b] = acc;
    }
    var b: usize = 0;
    while (b < 7) : (b += 1) {
        while (write_pos[b] < ends[b]) {
            const src_idx: usize = write_pos[b];
            const src_off = src_idx * 32;
            const face_bucket: usize = buf[src_off + 24];
            if (face_bucket == b) {
                buf[src_off + 24] = 0;
                write_pos[b] += 1;
            } else {
                const dst_idx: usize = write_pos[face_bucket];
                const dst_off = dst_idx * 32;
                const tmp: [32]u8 = buf[dst_off..][0..32].*;
                var moving: [32]u8 = buf[src_off..][0..32].*;
                moving[24] = 0;
                buf[dst_off..][0..32].* = moving;
                buf[src_off..][0..32].* = tmp;
                write_pos[face_bucket] += 1;
            }
        }
    }
}

pub fn compileSectionQuads(
    voxel_flags_8000: [*]const u16,
    voxel_shade_8000: [*]const u32,
    voxel_light_8000: [*]const u32,
    quads_in: [*]const exp.MeshQuadInput,
    cfg: exp.MeshSectionConfig,
    lighter_mode: exp.MeshLighterMode,
    fault_mode: exp.MeshFaultMode,
    face_bufs: [3]?[*]u8,
    unique_slots: [3]?[*]u32,
    scratch_dedup_3x: [*]i32,
    dedup_stride: u32,
    out_emitted_3: *[3]u32,
    out_bucket_counts_14: ?*[14]u32,
    out_unique_3: *[3]u32,
    out_stats: ?*exp.MeshSectionStats,
) abi.ErrorCode {
    @setFloatMode(.strict);
    out_emitted_3.* = .{ 0, 0, 0 };
    out_unique_3.* = .{ 0, 0, 0 };
    if (out_bucket_counts_14) |bc| {
        bc.* = [_]u32{0} ** 14;
    }

    var cardinals: [6]f32 = undefined;
    inline for (0..6) |d| {
        cardinals[d] = @bitCast(cfg.cardinal_shade_f32_bits[d]);
    }

    const use_avx2 = (builtin.cpu.arch == .x86_64 and cpu_features.activeSimdLevel() == .avx2);
    const has_raw_msb = (cfg.flags & exp.ANVIL_MESH_CFG_FLAG_RAW_LIGHT_MSB) != 0;
    const bucket_faces = out_bucket_counts_14 != null;
    const lightweight_cull = (cfg.flags & exp.ANVIL_MESH_CFG_FLAG_LIGHTWEIGHT_CULL) != 0;
    var bucket_counts: [2][7]u32 = .{ [_]u32{0} ** 7, [_]u32{0} ** 7 };

    var total_culled: u64 = 0;
    var total_emitted: u64 = 0;
    var total_ao_lit: u64 = 0;
    var total_simd_batches: u64 = 0;

    var base_q: u32 = 0;
    while (base_q < cfg.quad_count) {
        const rem = cfg.quad_count - base_q;
        const batch_len: u32 = @min(@as(u32, 64), rem);

        const outcome = if (use_avx2)
            avx2_kernels.mesher_v4.evaluateHiddenFaceCull64Avx2(
                @ptrCast(quads_in + base_q),
                batch_len,
                voxel_flags_8000,
                dedup_stride,
            )
        else
            evaluateCullBatch64Portable(
                quads_in + base_q,
                batch_len,
                voxel_flags_8000,
                dedup_stride,
            );

        total_simd_batches += outcome.batches_8;
        if (outcome.invalid_arg != 0) {
            out_emitted_3.* = .{ 0, 0, 0 };
            out_unique_3.* = .{ 0, 0, 0 };
            return .invalid_arg;
        }

        var vis_mask: u64 = if (fault_mode == .cull_all_faces) 0 else outcome.visible_mask;
        const vis_count: u32 = @popCount(vis_mask);
        total_culled += (batch_len - vis_count);

        while (vis_mask != 0) : (vis_mask &= (vis_mask - 1)) {
            const bit_idx: u32 = @ctz(vis_mask);
            const q = &quads_in[base_q + bit_idx];
            const layer: usize = q.layer_id;

            if (lightweight_cull and
                (q.quad_flags & exp.ANVIL_QUAD_FLAG_HAS_CULL_DIR) != 0 and
                (q.quad_flags & exp.ANVIL_QUAD_FLAG_SKIP_FAST_CULL) == 0)
            {
                const lc_idx: i32 = ((@as(i32, q.local_z) + 2) * 20 + (@as(i32, q.local_y) + 2)) * 20 + (@as(i32, q.local_x) + 2);
                if ((voxel_flags_8000[@intCast(lc_idx)] & exp.ANVIL_VOXEL_FLAG_LEAVES) != 0) {
                    const lstep = DIR_STEPS[q.cull_dir];
                    const n1_idx: usize = @intCast(lc_idx + lstep);
                    if ((voxel_flags_8000[n1_idx] & exp.ANVIL_VOXEL_FLAG_LEAVES) != 0) {
                        const n2_idx: usize = @intCast(lc_idx + lstep * 2);
                        const lopp: u4 = @intCast(q.cull_dir ^ 1);
                        const lopp_mask: u16 = @as(u16, 1) << (exp.ANVIL_VOXEL_OPAQUE_FACE_SHIFT + lopp);
                        if ((voxel_flags_8000[n2_idx] & (exp.ANVIL_VOXEL_FLAG_LEAVES | lopp_mask)) != 0) {
                            total_culled += 1;
                            continue;
                        }
                    }
                }
            }

            const cur_face_idx = out_emitted_3[layer];
            if (cur_face_idx >= cfg.max_faces_per_layer[layer]) {
                return .buffer_too_small;
            }
            const dst_face_buf = face_bufs[layer] orelse return .invalid_arg;
            const dst_unique_slots = unique_slots[layer] orelse return .invalid_arg;

            var brightness_packed: u32 = undefined;
            var light_packed_u64: u64 = undefined;

            if (fault_mode == .flat_fullbright_ao) {
                if ((q.quad_flags & exp.ANVIL_QUAD_FLAG_USE_AO) != 0) {
                    total_ao_lit += 1;
                }
                brightness_packed = 0xFFFF_FFFF;
                light_packed_u64 = 0xF0F0_F0F0_F0F0_F0F0;
            } else if ((q.reserved1 & exp.ANVIL_QUAD_EXT2_PRELIT_FLUID) != 0) {
                const b: u32 = q.reserved1 & 0xFF;
                brightness_packed = b * 0x0101_0101;
                const lc: u32 = q.reserved0;
                const rg: u64 = (lc & 0xFF) | ((lc >> 8) & 0xFF00);
                light_packed_u64 = rg | (rg << 16) | (rg << 32) | (rg << 48);
            } else {
                const center_idx: i32 = ((@as(i32, q.local_z) + 2) * 20 + (@as(i32, q.local_y) + 2)) * 20 + (@as(i32, q.local_x) + 2);
                const ndir: u3 = @intCast(q.nominal_dir);
                const sdir: u3 = @intCast(q.shade_dir);
                const coll_full = isCollisionFull(voxel_flags_8000, center_idx);
                const use_ao = (q.quad_flags & exp.ANVIL_QUAD_FLAG_USE_AO) != 0;

                if (use_ao) {
                    total_ao_lit += 1;
                    const lit = switch (lighter_mode) {
                        .vanilla => blk: {
                            const shape_info = prepareQuadShape(&q.vert_xyz_f32_bits, ndir, coll_full, true);
                            break :blk lightQuadVanillaAo(
                                voxel_flags_8000,
                                voxel_shade_8000,
                                voxel_light_8000,
                                center_idx,
                                ndir,
                                cardinals[sdir],
                                &shape_info,
                            );
                        },
                        .neoforge_enhanced => blk: {
                            const shape_info = prepareQuadShape(&q.vert_xyz_f32_bits, ndir, coll_full, true);
                            break :blk lightQuadNeoForgeAo(
                                voxel_flags_8000,
                                voxel_shade_8000,
                                voxel_light_8000,
                                center_idx,
                                ndir,
                                sdir,
                                (q.reserved0 & exp.ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE) != 0,
                                &cardinals,
                                &q.vert_xyz_f32_bits,
                                coll_full,
                                &shape_info,
                            );
                        },
                        .fabric_indigo => lightQuadFabricIndigoAo(
                            voxel_flags_8000,
                            voxel_shade_8000,
                            voxel_light_8000,
                            center_idx,
                            ndir,
                            (q.reserved0 & exp.ANVIL_QUAD_EXT_NO_NOMINAL_DIR) == 0,
                            sdir,
                            (q.reserved0 & exp.ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE) != 0,
                            &cardinals,
                            &q.vert_xyz_f32_bits,
                            coll_full,
                        ),
                    };
                    brightness_packed = @as(u32, lit.brightness[0]) |
                        (@as(u32, lit.brightness[1]) << 8) |
                        (@as(u32, lit.brightness[2]) << 16) |
                        (@as(u32, lit.brightness[3]) << 24);

                    const rg0: u64 = applyQuadEmissionAndPackRg8(lit.light[0], q.light_emission);
                    const rg1: u64 = applyQuadEmissionAndPackRg8(lit.light[1], q.light_emission);
                    const rg2: u64 = applyQuadEmissionAndPackRg8(lit.light[2], q.light_emission);
                    const rg3: u64 = applyQuadEmissionAndPackRg8(lit.light[3], q.light_emission);
                    light_packed_u64 = rg0 | (rg1 << 16) | (rg2 << 32) | (rg3 << 48);
                } else {
                    const has_override = (q.reserved0 & exp.ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE) != 0;
                    const has_cull = (q.quad_flags & exp.ANVIL_QUAD_FLAG_HAS_CULL_DIR) != 0;
                    var indigo_lf: u3 = ndir;
                    const light_idx: i32 = if (lighter_mode == .fabric_indigo) blk: {
                        const has_nom = (q.reserved0 & exp.ANVIL_QUAD_EXT_NO_NOMINAL_DIR) == 0;
                        indigo_lf = computeIndigoLightFace(&q.vert_xyz_f32_bits, ndir, has_nom);
                        if (has_cull) {
                            break :blk center_idx + DIR_STEPS[q.cull_dir];
                        }
                        const gflags = computeIndigoGeometryFlags(&q.vert_xyz_f32_bits, indigo_lf);
                        const on_bf = gflags.on_face or (gflags.is_parallel and coll_full);
                        break :blk if (on_bf) center_idx + DIR_STEPS[indigo_lf] else center_idx;
                    } else blk: {
                        const use_cull_pos = ((q.reserved0 & exp.ANVIL_QUAD_EXT_FLAT_USE_CULL_POS) != 0) and has_cull;
                        if (use_cull_pos) {
                            break :blk center_idx + DIR_STEPS[q.cull_dir];
                        }
                        const shape_info = prepareQuadShape(&q.vert_xyz_f32_bits, ndir, coll_full, false);
                        break :blk if (shape_info.face_cubic) center_idx + DIR_STEPS[ndir] else center_idx;
                    };
                    const self_em: u32 = q.reserved0 & 0xFF;
                    const flat_lc: u32 = readFlatLightForCenter(
                        voxel_flags_8000,
                        voxel_light_8000,
                        center_idx,
                        light_idx,
                        has_raw_msb,
                        self_em,
                    );
                    const rg: u64 = applyQuadEmissionAndPackRg8(flat_lc, q.light_emission);
                    light_packed_u64 = rg | (rg << 16) | (rg << 32) | (rg << 48);

                    if (lighter_mode == .neoforge_enhanced and !has_override) {
                        const pn = computePackedQuadNormal(&q.vert_xyz_f32_bits);
                        var wb: f32 = 0.0;
                        inline for (0..3) |ax_u| {
                            const ax: u2 = @intCast(ax_u);
                            const nc = unpackNormalComponent(pn, ax);
                            if (nc != 0.0) {
                                const ad: usize = switch (ax) {
                                    0 => if (nc > 0.0) 5 else 4,
                                    1 => if (nc > 0.0) 1 else 0,
                                    2 => if (nc > 0.0) 3 else 2,
                                    else => unreachable,
                                };
                                wb += cardinals[ad] * (nc * nc);
                            }
                        }
                        const clamped_wb = if (wb > 1.0) @as(f32, 1.0) else wb;
                        const b: u32 = clampShortToByteMask(as8BitChannel(clamped_wb));
                        brightness_packed = b * 0x0101_0101;
                    } else if (lighter_mode == .fabric_indigo and !has_override) {
                        const b: u32 = clampShortToByteMask(as8BitChannel(cardinals[indigo_lf]));
                        brightness_packed = b * 0x0101_0101;
                    } else {
                        const b: u32 = clampShortToByteMask(as8BitChannel(cardinals[sdir]));
                        brightness_packed = b * 0x0101_0101;
                    }
                }
            }

            const dedup_off: usize = layer * @as(usize, dedup_stride) + @as(usize, q.baked_quad_slot);
            const existing = scratch_dedup_3x[dedup_off];
            const baked_quad_index: u32 = if (existing >= 0)
                @intCast(existing)
            else blk: {
                const next_idx = out_unique_3[layer];
                out_unique_3[layer] = next_idx + 1;
                dst_unique_slots[next_idx] = q.baked_quad_slot;
                scratch_dedup_3x[dedup_off] = @intCast(next_idx);
                break :blk next_idx;
            };

            const px = packPositionChannel(@bitCast(q.pos_x_f32_bits));
            const py = packPositionChannel(@bitCast(q.pos_y_f32_bits));
            const pz = packPositionChannel(@bitCast(q.pos_z_f32_bits));
            const pos_packed: u32 = px | (py << 8) | (pz << 16);
            const color_rot: u32 = @byteSwap(q.tint_color_argb);

            const write_off: usize = @as(usize, cur_face_idx) * 32;
            const out_slice = dst_face_buf[write_off..][0..32];
            std.mem.writeInt(u32, out_slice[0..4], pos_packed, .little);
            std.mem.writeInt(u32, out_slice[4..8], color_rot, .little);
            std.mem.writeInt(u32, out_slice[8..12], brightness_packed, .little);
            std.mem.writeInt(u64, out_slice[12..20], light_packed_u64, .little);
            std.mem.writeInt(u32, out_slice[20..24], baked_quad_index, .little);
            std.mem.writeInt(u64, out_slice[24..32], 0, .little);
            if (bucket_faces and layer < 2) {
                const is_bucketable =
                    (q.quad_flags & exp.ANVIL_QUAD_FLAG_HAS_CULL_DIR) != 0 and
                    (q.reserved1 & exp.ANVIL_QUAD_EXT2_PRELIT_FLUID) == 0 and
                    (q.reserved0 & exp.ANVIL_QUAD_EXT_NO_NOMINAL_DIR) == 0 and
                    (q.reserved0 & exp.ANVIL_QUAD_EXT_UNBUCKETED) == 0 and
                    q.nominal_dir == q.cull_dir;
                const bucket: u8 = if (is_bucketable) (q.cull_dir + 1) else 0;
                out_slice[24] = bucket;
                bucket_counts[layer][bucket] += 1;
            }

            out_emitted_3[layer] = cur_face_idx + 1;
            total_emitted += 1;
        }

        base_q += batch_len;
    }

    if (out_bucket_counts_14) |bc| {
        inline for (0..2) |layer| {
            if (out_emitted_3[layer] > 0) {
                partitionFacesInto7Buckets(face_bufs[layer].?, bucket_counts[layer]);
            }
            inline for (0..7) |b| {
                bc[layer * 7 + b] = bucket_counts[layer][b];
            }
        }
    }

    if (out_stats) |st| {
        st.* = .{
            .sections_compiled = 1,
            .quads_input = cfg.quad_count,
            .quads_culled = total_culled,
            .quads_emitted = total_emitted,
            .ao_quads_lit = total_ao_lit,
            .simd_batches_evaluated = total_simd_batches,
        };
    }

    return .ok;
}
