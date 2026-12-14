const std = @import("std");

const Vec8f32 = @Vector(8, f32);
const Vec8u32 = @Vector(8, u32);

pub const RawQuadInput = extern struct {
    pos_xyz_f32_bits: [12]u32,
    packed_uv: [4]u64,
    light_coords: [4]u32,
    brightness: [4]u32,
    color_argb: u32,
    overlay_coords: u32,
    light_emission: u32,
    direction_ordinal: u32,
};

comptime {
    std.debug.assert(@sizeOf(RawQuadInput) == 128);
}

pub const TransparencySpanOutcome = struct {
    mask: u32,
    simd_vecs: u64,
};

inline fn div255Clamped(prod: u64) u32 {
    const q: u64 = (prod * 0x80808081) >> 39;
    return @intCast(@min(q, 255));
}

inline fn swizzleArgbToAbgr(color_argb: u32, swap_rb_fault: bool) u32 {
    if (swap_rb_fault) {
        return color_argb;
    }
    return (color_argb & 0xFF00FF00) | ((color_argb >> 16) & 0xFF) | ((color_argb & 0xFF) << 16);
}

inline fn scaleAndSwizzleColor(color_argb: u32, raw_brightness: u32, swap_rb_fault: bool) u32 {
    const b_signed: i32 = @as(i16, @bitCast(@as(u16, @truncate(raw_brightness))));
    if (b_signed == 255) {
        return swizzleArgbToAbgr(color_argb, swap_rb_fault);
    }
    if (b_signed <= 0) {
        return color_argb & 0xFF000000;
    }
    const b_pos: u64 = @intCast(b_signed);
    const a: u32 = color_argb & 0xFF000000;
    const r: u32 = div255Clamped(@as(u64, (color_argb >> 16) & 0xFF) * b_pos);
    const g: u32 = div255Clamped(@as(u64, (color_argb >> 8) & 0xFF) * b_pos);
    const b: u32 = div255Clamped(@as(u64, color_argb & 0xFF) * b_pos);

    if (swap_rb_fault) {
        return a | (r << 16) | (g << 8) | b;
    }
    return a | (b << 16) | (g << 8) | r;
}

inline fn resolveQuadColors(q: *align(1) const RawQuadInput, swap_rb_fault: bool) [4]u32 {
    const b0 = q.brightness[0];
    const b1 = q.brightness[1];
    const b2 = q.brightness[2];
    const b3 = q.brightness[3];
    if (((b0 ^ b1) | (b2 ^ b3) | (b0 ^ b2)) == 0) {
        const c = scaleAndSwizzleColor(q.color_argb, b0, swap_rb_fault);
        return .{ c, c, c, c };
    }
    return .{
        scaleAndSwizzleColor(q.color_argb, b0, swap_rb_fault),
        scaleAndSwizzleColor(q.color_argb, b1, swap_rb_fault),
        scaleAndSwizzleColor(q.color_argb, b2, swap_rb_fault),
        scaleAndSwizzleColor(q.color_argb, b3, swap_rb_fault),
    };
}

inline fn computeLightWithEmission(lc: u32, emission_raw: u32) u32 {
    const emission: i32 = @bitCast(emission_raw);
    if (emission == 0) return lc;
    const sky_in: i32 = @intCast((lc >> 20) & 0xF);
    const blk_in: i32 = @intCast((lc >> 4) & 0xF);
    const sky_out: u32 = @bitCast(@max(sky_in, emission));
    const blk_out: u32 = @bitCast(@max(blk_in, emission));
    return (blk_out << 4) | (sky_out << 20);
}

inline fn resolveQuadLights(q: *align(1) const RawQuadInput) [4]u32 {
    const e = q.light_emission;
    const l0 = q.light_coords[0];
    const l1 = q.light_coords[1];
    const l2 = q.light_coords[2];
    const l3 = q.light_coords[3];
    if (e == 0) {
        return .{ l0, l1, l2, l3 };
    }
    if (((l0 ^ l1) | (l2 ^ l3) | (l0 ^ l2)) == 0) {
        const l = computeLightWithEmission(l0, e);
        return .{ l, l, l, l };
    }
    return .{
        computeLightWithEmission(l0, e),
        computeLightWithEmission(l1, e),
        computeLightWithEmission(l2, e),
        computeLightWithEmission(l3, e),
    };
}

inline fn writeVertexEntity36(
    dst: [*]u8,
    tx_bits: u32,
    ty_bits: u32,
    tz_bits: u32,
    abgr_color: u32,
    packed_uv: u64,
    overlay: u32,
    light: u32,
    normal_xyz: [3]u8,
) void {
    std.mem.writeInt(u32, dst[0..4], tx_bits, .little);
    std.mem.writeInt(u32, dst[4..8], ty_bits, .little);
    std.mem.writeInt(u32, dst[8..12], tz_bits, .little);
    std.mem.writeInt(u32, dst[12..16], abgr_color, .little);
    std.mem.writeInt(u64, dst[16..24], packed_uv, .little);
    std.mem.writeInt(u32, dst[24..28], overlay, .little);
    std.mem.writeInt(u32, dst[28..32], light, .little);
    dst[32] = normal_xyz[0];
    dst[33] = normal_xyz[1];
    dst[34] = normal_xyz[2];
}

inline fn writeVertexBlock28(
    dst: [*]u8,
    tx_bits: u32,
    ty_bits: u32,
    tz_bits: u32,
    abgr_color: u32,
    packed_uv: u64,
    light: u32,
) void {
    std.mem.writeInt(u32, dst[0..4], tx_bits, .little);
    std.mem.writeInt(u32, dst[4..8], ty_bits, .little);
    std.mem.writeInt(u32, dst[8..12], tz_bits, .little);
    std.mem.writeInt(u32, dst[12..16], abgr_color, .little);
    std.mem.writeInt(u64, dst[16..24], packed_uv, .little);
    std.mem.writeInt(u32, dst[24..28], light, .little);
}

pub noinline fn packQuadPairsAvx2(
    pose_m: *const [16]f32,
    matrix_props: u32,
    format_kind: u32,
    use_fma: bool,
    flip_y_and_swap_rb: bool,
    normal_table: *const [6][3]u8,
    quads_bytes: [*]const u8,
    pair_count: usize,
    dst_bytes: [*]u8,
) u64 {
    const quads: [*]align(1) const RawQuadInput = @ptrCast(quads_bytes);
    const is_identity = (matrix_props & 4) != 0;
    const is_translation = !is_identity and ((matrix_props & 8) != 0);

    const m00: Vec8f32 = @splat(pose_m[0]);
    const m01: Vec8f32 = @splat(pose_m[1]);
    const m02: Vec8f32 = @splat(pose_m[2]);
    const m10: Vec8f32 = @splat(pose_m[4]);
    const m11: Vec8f32 = @splat(pose_m[5]);
    const m12: Vec8f32 = @splat(pose_m[6]);
    const m20: Vec8f32 = @splat(pose_m[8]);
    const m21: Vec8f32 = @splat(pose_m[9]);
    const m22: Vec8f32 = @splat(pose_m[10]);
    const m30: Vec8f32 = @splat(pose_m[12]);
    const m31: Vec8f32 = @splat(pose_m[13]);
    const m32: Vec8f32 = @splat(pose_m[14]);

    var simd_vecs: u64 = 0;
    const quad_stride: usize = if (format_kind == 0) 144 else 112;

    var p: usize = 0;
    while (p < pair_count) : (p += 1) {
        const q0 = &quads[p * 2];
        const q1 = &quads[p * 2 + 1];

        const vx = Vec8f32{
            @bitCast(q0.pos_xyz_f32_bits[0]),
            @bitCast(q0.pos_xyz_f32_bits[3]),
            @bitCast(q0.pos_xyz_f32_bits[6]),
            @bitCast(q0.pos_xyz_f32_bits[9]),
            @bitCast(q1.pos_xyz_f32_bits[0]),
            @bitCast(q1.pos_xyz_f32_bits[3]),
            @bitCast(q1.pos_xyz_f32_bits[6]),
            @bitCast(q1.pos_xyz_f32_bits[9]),
        };
        const vy = Vec8f32{
            @bitCast(q0.pos_xyz_f32_bits[1]),
            @bitCast(q0.pos_xyz_f32_bits[4]),
            @bitCast(q0.pos_xyz_f32_bits[7]),
            @bitCast(q0.pos_xyz_f32_bits[10]),
            @bitCast(q1.pos_xyz_f32_bits[1]),
            @bitCast(q1.pos_xyz_f32_bits[4]),
            @bitCast(q1.pos_xyz_f32_bits[7]),
            @bitCast(q1.pos_xyz_f32_bits[10]),
        };
        const vz = Vec8f32{
            @bitCast(q0.pos_xyz_f32_bits[2]),
            @bitCast(q0.pos_xyz_f32_bits[5]),
            @bitCast(q0.pos_xyz_f32_bits[8]),
            @bitCast(q0.pos_xyz_f32_bits[11]),
            @bitCast(q1.pos_xyz_f32_bits[2]),
            @bitCast(q1.pos_xyz_f32_bits[5]),
            @bitCast(q1.pos_xyz_f32_bits[8]),
            @bitCast(q1.pos_xyz_f32_bits[11]),
        };

        var tx: Vec8f32 = undefined;
        var ty: Vec8f32 = undefined;
        var tz: Vec8f32 = undefined;

        if (is_identity) {
            tx = vx;
            ty = vy;
            tz = vz;
            simd_vecs += 1;
        } else if (is_translation) {
            tx = vx + m30;
            ty = vy + m31;
            tz = vz + m32;
            simd_vecs += 3;
        } else if (use_fma) {
            tx = @mulAdd(Vec8f32, m00, vx, @mulAdd(Vec8f32, m10, vy, @mulAdd(Vec8f32, m20, vz, m30)));
            ty = @mulAdd(Vec8f32, m01, vx, @mulAdd(Vec8f32, m11, vy, @mulAdd(Vec8f32, m21, vz, m31)));
            tz = @mulAdd(Vec8f32, m02, vx, @mulAdd(Vec8f32, m12, vy, @mulAdd(Vec8f32, m22, vz, m32)));
            simd_vecs += 3;
        } else {
            tx = (m00 * vx) + ((m10 * vy) + ((m20 * vz) + m30));
            ty = (m01 * vx) + ((m11 * vy) + ((m21 * vz) + m31));
            tz = (m02 * vx) + ((m12 * vy) + ((m22 * vz) + m32));
            simd_vecs += 3;
        }

        if (flip_y_and_swap_rb) {
            ty = -ty;
        }

        const tx_bits: [8]u32 = @bitCast(tx);
        const ty_bits: [8]u32 = @bitCast(ty);
        const tz_bits: [8]u32 = @bitCast(tz);

        const c0 = resolveQuadColors(q0, flip_y_and_swap_rb);
        const c1 = resolveQuadColors(q1, flip_y_and_swap_rb);
        const l0 = resolveQuadLights(q0);
        const l1 = resolveQuadLights(q1);

        const out0 = dst_bytes + (p * 2) * quad_stride;
        const out1 = out0 + quad_stride;

        if (format_kind == 0) {
            const n0 = normal_table[q0.direction_ordinal];
            const n1 = normal_table[q1.direction_ordinal];
            const ov0 = q0.overlay_coords;
            const ov1 = q1.overlay_coords;
            inline for (0..4) |v| {
                writeVertexEntity36(out0 + v * 36, tx_bits[v], ty_bits[v], tz_bits[v], c0[v], q0.packed_uv[v], ov0, l0[v], n0);
            }
            inline for (0..4) |v| {
                writeVertexEntity36(out1 + v * 36, tx_bits[4 + v], ty_bits[4 + v], tz_bits[4 + v], c1[v], q1.packed_uv[v], ov1, l1[v], n1);
            }
        } else {
            inline for (0..4) |v| {
                writeVertexBlock28(out0 + v * 28, tx_bits[v], ty_bits[v], tz_bits[v], c0[v], q0.packed_uv[v], l0[v]);
            }
            inline for (0..4) |v| {
                writeVertexBlock28(out1 + v * 28, tx_bits[4 + v], ty_bits[4 + v], tz_bits[4 + v], c1[v], q1.packed_uv[v], l1[v]);
            }
        }
    }

    return simd_vecs;
}

pub noinline fn scanTransparencySpanAvx2(pixels_ptr: [*]const u8, pixel_count: usize) TransparencySpanOutcome {
    const zero_v: Vec8u32 = @splat(0);
    const ff_v: Vec8u32 = @splat(0xFF);
    const ones_v: Vec8u32 = @splat(0xFFFFFFFF);

    var zero_acc: Vec8u32 = @splat(0);
    var trans_acc: Vec8u32 = @splat(0);
    var vecs: u64 = 0;

    var i: usize = 0;
    while (i + 8 <= pixel_count) : (i += 8) {
        const px = @as(*align(1) const Vec8u32, @ptrCast(pixels_ptr + i * 4)).*;
        const alpha: Vec8u32 = px >> @splat(24);
        const z_mask: Vec8u32 = @select(u32, alpha == zero_v, ones_v, zero_v);
        const o_mask: Vec8u32 = @select(u32, alpha == ff_v, ones_v, zero_v);
        zero_acc |= z_mask;
        trans_acc |= ~(z_mask | o_mask);
        vecs += 1;
    }

    var mask: u32 = 0;
    if (@reduce(.Or, zero_acc) != 0) {
        mask |= 1;
    }
    if (@reduce(.Or, trans_acc) != 0) {
        mask |= 2;
    }

    while (i < pixel_count) : (i += 1) {
        const alpha = pixels_ptr[i * 4 + 3];
        if (alpha == 0) {
            mask |= 1;
        } else if (alpha != 255) {
            mask |= 2;
        }
    }

    return .{ .mask = mask, .simd_vecs = vecs };
}

pub noinline fn abgrToArgbCopyAvx2(
    src_ptr: [*]const u8,
    dst_ints: [*]u32,
    pixel_count: usize,
    fault_mode: u32,
) u64 {
    const dst_bytes: [*]u8 = @ptrCast(dst_ints);
    const mask_ag: Vec8u32 = @splat(0xFF00FF00);
    const mask_low: Vec8u32 = @splat(0x000000FF);
    const xor_alpha: Vec8u32 = @splat(0xFF000000);

    var vecs: u64 = 0;
    var i: usize = 0;
    if (fault_mode == 0) {
        while (i + 8 <= pixel_count) : (i += 8) {
            const abgr = @as(*align(1) const Vec8u32, @ptrCast(src_ptr + i * 4)).*;
            const out = (abgr & mask_ag) | ((abgr >> @splat(16)) & mask_low) | ((abgr & mask_low) << @splat(16));
            @as(*align(1) Vec8u32, @ptrCast(dst_bytes + i * 4)).* = out;
            vecs += 1;
        }
        while (i < pixel_count) : (i += 1) {
            const abgr = std.mem.readInt(u32, (src_ptr + i * 4)[0..4], .little);
            dst_ints[i] = (abgr & 0xFF00FF00) | ((abgr >> 16) & 0xFF) | ((abgr & 0xFF) << 16);
        }
        return vecs;
    }

    while (i + 8 <= pixel_count) : (i += 8) {
        const abgr = @as(*align(1) const Vec8u32, @ptrCast(src_ptr + i * 4)).*;
        var out: Vec8u32 = undefined;
        if (fault_mode == 1) {
            out = abgr;
        } else {
            out = (abgr & mask_ag) | ((abgr >> @splat(16)) & mask_low) | ((abgr & mask_low) << @splat(16));
            if (fault_mode == 2) {
                out ^= xor_alpha;
            }
        }
        @as(*align(1) Vec8u32, @ptrCast(dst_bytes + i * 4)).* = out;
        vecs += 1;
    }

    while (i < pixel_count) : (i += 1) {
        const abgr = std.mem.readInt(u32, (src_ptr + i * 4)[0..4], .little);
        var out: u32 = undefined;
        if (fault_mode == 1) {
            out = abgr;
        } else {
            out = (abgr & 0xFF00FF00) | ((abgr >> 16) & 0xFF) | ((abgr & 0xFF) << 16);
            if (fault_mode == 2) {
                out ^= 0xFF000000;
            }
        }
        dst_ints[i] = out;
    }

    return vecs;
}

pub noinline fn fillRgbaSpanAvx2(
    dst_ptr: [*]u8,
    pixel_count: usize,
    abgr_color: u32,
) u64 {
    const fill_vec: Vec8u32 = @splat(abgr_color);
    var vecs: u64 = 0;
    var i: usize = 0;
    while (i + 8 <= pixel_count) : (i += 8) {
        @as(*align(1) Vec8u32, @ptrCast(dst_ptr + i * 4)).* = fill_vec;
        vecs += 1;
    }
    while (i < pixel_count) : (i += 1) {
        std.mem.writeInt(u32, (dst_ptr + i * 4)[0..4], abgr_color, .little);
    }
    return vecs;
}

test "avx2 batch span helpers smoke test" {
    var buf: [40]u8 = [_]u8{0} ** 40;
    const fill_vecs = fillRgbaSpanAvx2(&buf, 10, 0x80332211);
    try std.testing.expectEqual(@as(u64, 1), fill_vecs);
    const scan = scanTransparencySpanAvx2(&buf, 10);
    try std.testing.expectEqual(@as(u32, 2), scan.mask);
    var out_argb: [10]u32 = undefined;
    _ = abgrToArgbCopyAvx2(&buf, &out_argb, 10, 0);
    try std.testing.expectEqual(@as(u32, 0x80112233), out_argb[0]);
    try std.testing.expectEqual(@as(u32, 0x80112233), out_argb[9]);
}
