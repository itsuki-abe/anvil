const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");
const avx2_kernels = @import("avx2_kernels");
const exports = @import("exports.zig");
const cpu_features = @import("../spatial/cpu_features.zig");

const Vec4f32 = @Vector(4, f32);

const DIRECTION_UNIT_NORMALS = [6][3]f32{
    .{ 0.0, -1.0, 0.0 },
    .{ 0.0, 1.0, 0.0 },
    .{ 0.0, 0.0, -1.0 },
    .{ 0.0, 0.0, 1.0 },
    .{ -1.0, 0.0, 0.0 },
    .{ 1.0, 0.0, 0.0 },
};

inline fn jomlFmaScalar(a: f32, b: f32, c: f32, use_fma: bool) f32 {
    if (use_fma) {
        return @mulAdd(f32, a, b, c);
    }
    return (a * b) + c;
}

inline fn normalIntValue(v: f32) u8 {
    if (std.math.isNan(v)) return 0;
    const clamped: f32 = if (v < -1.0) -1.0 else if (v > 1.0) 1.0 else v;
    const scaled: i32 = @intFromFloat(clamped * 127.0);
    return @truncate(@as(u32, @bitCast(scaled)));
}

fn computeDirectionNormalBytes(
    normal_m: *const [9]f32,
    dir_ordinal: usize,
    trusted_normals: bool,
    use_fma: bool,
) [3]u8 {
    const unit = DIRECTION_UNIT_NORMALS[dir_ordinal];
    const dx = unit[0];
    const dy = unit[1];
    const dz = unit[2];

    var nx = jomlFmaScalar(normal_m[0], dx, jomlFmaScalar(normal_m[3], dy, normal_m[6] * dz, use_fma), use_fma);
    var ny = jomlFmaScalar(normal_m[1], dx, jomlFmaScalar(normal_m[4], dy, normal_m[7] * dz, use_fma), use_fma);
    var nz = jomlFmaScalar(normal_m[2], dx, jomlFmaScalar(normal_m[5], dy, normal_m[8] * dz, use_fma), use_fma);

    if (!trusted_normals) {
        const len_sq = jomlFmaScalar(nx, nx, jomlFmaScalar(ny, ny, nz * nz, use_fma), use_fma);
        const sqrt_f32: f32 = @floatCast(@sqrt(@as(f64, len_sq)));
        const inv_len: f32 = 1.0 / sqrt_f32;
        nx *= inv_len;
        ny *= inv_len;
        nz *= inv_len;
    }

    return .{
        normalIntValue(nx),
        normalIntValue(ny),
        normalIntValue(nz),
    };
}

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

inline fn resolveQuadColors(quad: *const exports.BakedQuadInput, swap_rb_fault: bool) [4]u32 {
    const b0 = quad.brightness[0];
    const b1 = quad.brightness[1];
    const b2 = quad.brightness[2];
    const b3 = quad.brightness[3];
    if (((b0 ^ b1) | (b2 ^ b3) | (b0 ^ b2)) == 0) {
        const c = scaleAndSwizzleColor(quad.color_argb, b0, swap_rb_fault);
        return .{ c, c, c, c };
    }
    return .{
        scaleAndSwizzleColor(quad.color_argb, b0, swap_rb_fault),
        scaleAndSwizzleColor(quad.color_argb, b1, swap_rb_fault),
        scaleAndSwizzleColor(quad.color_argb, b2, swap_rb_fault),
        scaleAndSwizzleColor(quad.color_argb, b3, swap_rb_fault),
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

inline fn resolveQuadLights(quad: *const exports.BakedQuadInput) [4]u32 {
    const e = quad.light_emission;
    const l0 = quad.light_coords[0];
    const l1 = quad.light_coords[1];
    const l2 = quad.light_coords[2];
    const l3 = quad.light_coords[3];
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

fn packSingleQuadSimd4(
    pose_m: *const [16]f32,
    matrix_props: u32,
    format_kind: u32,
    use_fma: bool,
    flip_y_and_swap_rb: bool,
    normal_table: *const [6][3]u8,
    quad: *const exports.BakedQuadInput,
    dst: [*]u8,
) u64 {
    const vx = Vec4f32{
        @bitCast(quad.pos_xyz_f32_bits[0]),
        @bitCast(quad.pos_xyz_f32_bits[3]),
        @bitCast(quad.pos_xyz_f32_bits[6]),
        @bitCast(quad.pos_xyz_f32_bits[9]),
    };
    const vy = Vec4f32{
        @bitCast(quad.pos_xyz_f32_bits[1]),
        @bitCast(quad.pos_xyz_f32_bits[4]),
        @bitCast(quad.pos_xyz_f32_bits[7]),
        @bitCast(quad.pos_xyz_f32_bits[10]),
    };
    const vz = Vec4f32{
        @bitCast(quad.pos_xyz_f32_bits[2]),
        @bitCast(quad.pos_xyz_f32_bits[5]),
        @bitCast(quad.pos_xyz_f32_bits[8]),
        @bitCast(quad.pos_xyz_f32_bits[11]),
    };

    var tx: Vec4f32 = undefined;
    var ty: Vec4f32 = undefined;
    var tz: Vec4f32 = undefined;
    var simd_vecs: u64 = 0;

    if ((matrix_props & 4) != 0) {
        tx = vx;
        ty = vy;
        tz = vz;
        simd_vecs = 1;
    } else if ((matrix_props & 8) != 0) {
        tx = vx + @as(Vec4f32, @splat(pose_m[12]));
        ty = vy + @as(Vec4f32, @splat(pose_m[13]));
        tz = vz + @as(Vec4f32, @splat(pose_m[14]));
        simd_vecs = 3;
    } else {
        const m00: Vec4f32 = @splat(pose_m[0]);
        const m01: Vec4f32 = @splat(pose_m[1]);
        const m02: Vec4f32 = @splat(pose_m[2]);
        const m10: Vec4f32 = @splat(pose_m[4]);
        const m11: Vec4f32 = @splat(pose_m[5]);
        const m12: Vec4f32 = @splat(pose_m[6]);
        const m20: Vec4f32 = @splat(pose_m[8]);
        const m21: Vec4f32 = @splat(pose_m[9]);
        const m22: Vec4f32 = @splat(pose_m[10]);
        const m30: Vec4f32 = @splat(pose_m[12]);
        const m31: Vec4f32 = @splat(pose_m[13]);
        const m32: Vec4f32 = @splat(pose_m[14]);

        if (use_fma) {
            tx = @mulAdd(Vec4f32, m00, vx, @mulAdd(Vec4f32, m10, vy, @mulAdd(Vec4f32, m20, vz, m30)));
            ty = @mulAdd(Vec4f32, m01, vx, @mulAdd(Vec4f32, m11, vy, @mulAdd(Vec4f32, m21, vz, m31)));
            tz = @mulAdd(Vec4f32, m02, vx, @mulAdd(Vec4f32, m12, vy, @mulAdd(Vec4f32, m22, vz, m32)));
        } else {
            tx = (m00 * vx) + ((m10 * vy) + ((m20 * vz) + m30));
            ty = (m01 * vx) + ((m11 * vy) + ((m21 * vz) + m31));
            tz = (m02 * vx) + ((m12 * vy) + ((m22 * vz) + m32));
        }
        simd_vecs = 3;
    }

    if (flip_y_and_swap_rb) {
        ty = -ty;
    }

    const tx_bits: [4]u32 = @bitCast(tx);
    const ty_bits: [4]u32 = @bitCast(ty);
    const tz_bits: [4]u32 = @bitCast(tz);
    const colors = resolveQuadColors(quad, flip_y_and_swap_rb);
    const lights = resolveQuadLights(quad);

    if (format_kind == 0) {
        const normal_xyz = normal_table[quad.direction_ordinal];
        const ov = quad.overlay_coords;
        inline for (0..4) |v| {
            const v_dst = dst + v * 36;
            std.mem.writeInt(u32, v_dst[0..4], tx_bits[v], .little);
            std.mem.writeInt(u32, v_dst[4..8], ty_bits[v], .little);
            std.mem.writeInt(u32, v_dst[8..12], tz_bits[v], .little);
            std.mem.writeInt(u32, v_dst[12..16], colors[v], .little);
            std.mem.writeInt(u64, v_dst[16..24], quad.packed_uv[v], .little);
            std.mem.writeInt(u32, v_dst[24..28], ov, .little);
            std.mem.writeInt(u32, v_dst[28..32], lights[v], .little);
            v_dst[32] = normal_xyz[0];
            v_dst[33] = normal_xyz[1];
            v_dst[34] = normal_xyz[2];
        }
    } else {
        inline for (0..4) |v| {
            const v_dst = dst + v * 28;
            std.mem.writeInt(u32, v_dst[0..4], tx_bits[v], .little);
            std.mem.writeInt(u32, v_dst[4..8], ty_bits[v], .little);
            std.mem.writeInt(u32, v_dst[8..12], tz_bits[v], .little);
            std.mem.writeInt(u32, v_dst[12..16], colors[v], .little);
            std.mem.writeInt(u64, v_dst[16..24], quad.packed_uv[v], .little);
            std.mem.writeInt(u32, v_dst[24..28], lights[v], .little);
        }
    }

    return simd_vecs;
}

pub fn packBakedQuads(
    pose_hdr: ?*const exports.BatchPoseHeader,
    quads: ?[*]const exports.BakedQuadInput,
    quad_count: u32,
    dst_vertex_bytes: ?[*]u8,
    dst_cap_bytes: u32,
    out_stats: ?*exports.BatchStats,
) abi.ErrorCode {
    const hdr = pose_hdr orelse return .invalid_arg;
    if (hdr.format_kind > 1 or hdr.fault_mode > 2) {
        return .invalid_arg;
    }
    if (quad_count == 0) {
        if (out_stats) |st| {
            st.* = .{
                .quads_packed = 0,
                .vertices_emitted = 0,
                .pixels_processed = 0,
                .simd_vectors_evaluated = 0,
            };
        }
        return .ok;
    }

    const q_ptr = quads orelse return .invalid_arg;
    const dst_ptr = dst_vertex_bytes orelse return .invalid_arg;

    const quad_stride: usize = if (hdr.format_kind == 0) 144 else 112;
    const needed_bytes: u64 = @as(u64, quad_count) * @as(u64, quad_stride);
    if (needed_bytes > @as(u64, dst_cap_bytes)) {
        return .buffer_too_small;
    }

    const count: usize = @intCast(quad_count);
    var used_dirs: u8 = 0;
    for (0..count) |i| {
        const d = q_ptr[i].direction_ordinal;
        if (d >= 6) {
            return .invalid_arg;
        }
        used_dirs |= (@as(u8, 1) << @intCast(d));
    }

    const pose_m: [16]f32 = @bitCast(hdr.pose_m_f32_bits);
    const trusted_normals = (hdr.flags & exports.ANVIL_BATCH_FLAG_TRUSTED_NORMALS) != 0;
    const use_fma = (hdr.flags & exports.ANVIL_BATCH_FLAG_USE_FMA) != 0;
    const flip_y_and_swap_rb = hdr.fault_mode == @intFromEnum(exports.BatchFaultMode.flip_y_and_swap_rb);

    var normal_table: [6][3]u8 = .{.{ 0, 0, 0 }} ** 6;
    if (hdr.format_kind == 0) {
        const normal_m: [9]f32 = @bitCast(hdr.normal_m_f32_bits);
        for (0..6) |d| {
            if ((used_dirs & (@as(u8, 1) << @intCast(d))) != 0) {
                normal_table[d] = computeDirectionNormalBytes(&normal_m, d, trusted_normals, use_fma);
            }
        }
    }

    var simd_vecs: u64 = 0;
    var processed: usize = 0;

    if (builtin.cpu.arch == .x86_64 and count >= 2 and cpu_features.activeSimdLevel() == .avx2) {
        const pair_count = count / 2;
        simd_vecs += avx2_kernels.batch.packQuadPairsAvx2(
            &pose_m,
            hdr.matrix_props,
            hdr.format_kind,
            use_fma,
            flip_y_and_swap_rb,
            &normal_table,
            @ptrCast(q_ptr),
            pair_count,
            dst_ptr,
        );
        processed = pair_count * 2;
    }

    while (processed < count) : (processed += 1) {
        simd_vecs += packSingleQuadSimd4(
            &pose_m,
            hdr.matrix_props,
            hdr.format_kind,
            use_fma,
            flip_y_and_swap_rb,
            &normal_table,
            &q_ptr[processed],
            dst_ptr + processed * quad_stride,
        );
    }

    if (out_stats) |st| {
        st.* = .{
            .quads_packed = quad_count,
            .vertices_emitted = @as(u64, quad_count) * 4,
            .pixels_processed = 0,
            .simd_vectors_evaluated = simd_vecs,
        };
    }

    return .ok;
}

test "div255Clamped matches exact integer division across full signed i16 brightness range" {
    const sample_channels = [_]u32{ 0, 1, 2, 17, 127, 128, 200, 254, 255 };
    var b: i32 = -32768;
    while (b <= 32767) : (b += 1) {
        const raw_b: u32 = @as(u16, @bitCast(@as(i16, @intCast(b))));
        for (sample_channels) |c| {
            const expected_r: u32 = @intCast(std.math.clamp(@divTrunc(@as(i64, c) * @as(i64, b), 255), 0, 255));
            const argb: u32 = 0xAA000000 | (c << 16) | (c << 8) | c;
            const abgr = scaleAndSwizzleColor(argb, raw_b, false);
            const expected_abgr: u32 = 0xAA000000 | (expected_r << 16) | (expected_r << 8) | expected_r;
            try std.testing.expectEqual(expected_abgr, abgr);
        }
    }
    var k: u64 = 0;
    while (k <= 32767) : (k += 1) {
        const boundary_lo = k * 255 + 254;
        const boundary_hi = (k + 1) * 255;
        try std.testing.expectEqual(@as(u64, k), (boundary_lo * 0x80808081) >> 39);
        try std.testing.expectEqual(@as(u64, k + 1), (boundary_hi * 0x80808081) >> 39);
    }
}

test "pack_baked_quads entity 36b preserves byte 35 padding and matches reference" {
    var pose = std.mem.zeroes(exports.BatchPoseHeader);
    pose.pose_m_f32_bits[0] = @bitCast(@as(f32, 2.0));
    pose.pose_m_f32_bits[5] = @bitCast(@as(f32, 0.5));
    pose.pose_m_f32_bits[10] = @bitCast(@as(f32, -1.0));
    pose.pose_m_f32_bits[12] = @bitCast(@as(f32, 3.0));
    pose.pose_m_f32_bits[13] = @bitCast(@as(f32, -4.0));
    pose.pose_m_f32_bits[14] = @bitCast(@as(f32, 5.0));
    pose.pose_m_f32_bits[15] = @bitCast(@as(f32, 1.0));

    pose.normal_m_f32_bits[0] = @bitCast(@as(f32, 0.5));
    pose.normal_m_f32_bits[4] = @bitCast(@as(f32, 2.0));
    pose.normal_m_f32_bits[8] = @bitCast(@as(f32, -1.0));
    pose.matrix_props = 0;
    pose.format_kind = @intFromEnum(exports.BatchFormatKind.entity_36b);
    pose.flags = 0;
    pose.fault_mode = @intFromEnum(exports.BatchFaultMode.none);

    var quad = std.mem.zeroes(exports.BakedQuadInput);
    const coords = [12]f32{
        0.0, 0.0, 0.0,
        1.0, 0.0, 0.0,
        1.0, 2.0, 0.0,
        0.0, 2.0, 0.0,
    };
    for (coords, 0..) |c, idx| {
        quad.pos_xyz_f32_bits[idx] = @bitCast(c);
    }
    const uv_u: u64 = @as(u32, @bitCast(@as(f32, 0.25)));
    const uv_v: u64 = @as(u32, @bitCast(@as(f32, 0.75)));
    const packed_uv0: u64 = (uv_v << 32) | uv_u;
    quad.packed_uv = .{ packed_uv0, packed_uv0, packed_uv0, packed_uv0 };
    quad.light_coords = .{ 0x00200040, 0x00F00010, 0x00000000, 0x00A000A0 };
    quad.brightness = .{ 255, 128, 0xFFF0, 64 };
    quad.color_argb = 0xCC8040FF;
    quad.overlay_coords = 0x000A0003;
    quad.light_emission = 12;
    quad.direction_ordinal = 1;

    var dst: [144]u8 = [_]u8{0xA5} ** 144;
    var stats = std.mem.zeroes(exports.BatchStats);

    const rc = exports.anvil_batch_pack_baked_quads(
        &pose,
        @ptrCast(&quad),
        1,
        &dst,
        dst.len,
        &stats,
    );
    try std.testing.expectEqual(@as(i32, @intFromEnum(abi.ErrorCode.ok)), rc);
    try std.testing.expectEqual(@as(u64, 1), stats.quads_packed);
    try std.testing.expectEqual(@as(u64, 4), stats.vertices_emitted);

    try std.testing.expectEqual(@as(u8, 0xA5), dst[35]);
    try std.testing.expectEqual(@as(u8, 0xA5), dst[71]);
    try std.testing.expectEqual(@as(u8, 0xA5), dst[107]);
    try std.testing.expectEqual(@as(u8, 0xA5), dst[143]);

    const tx0: f32 = @bitCast(std.mem.readInt(u32, dst[0..4], .little));
    const ty0: f32 = @bitCast(std.mem.readInt(u32, dst[4..8], .little));
    const tz0: f32 = @bitCast(std.mem.readInt(u32, dst[8..12], .little));
    try std.testing.expectEqual(@as(f32, 3.0), tx0);
    try std.testing.expectEqual(@as(f32, -4.0), ty0);
    try std.testing.expectEqual(@as(f32, 5.0), tz0);

    const color0 = std.mem.readInt(u32, dst[12..16], .little);
    try std.testing.expectEqual(@as(u32, 0xCCFF4080), color0);

    const color2 = std.mem.readInt(u32, dst[36 * 2 + 12 ..][0..4], .little);
    try std.testing.expectEqual(@as(u32, 0xCC000000), color2);

    const light0 = std.mem.readInt(u32, dst[28..32], .little);
    try std.testing.expectEqual(@as(u32, (12 << 4) | (12 << 20)), light0);
    const light1 = std.mem.readInt(u32, dst[36 + 28 ..][0..4], .little);
    try std.testing.expectEqual(@as(u32, (12 << 4) | (15 << 20)), light1);

    try std.testing.expectEqual(@as(u8, 0), dst[32]);
    try std.testing.expectEqual(@as(u8, 127), dst[33]);
    try std.testing.expectEqual(@as(u8, 0), dst[34]);
}

test "pack_baked_quads block 28b avx2 vs baseline parity and fault mode" {
    defer _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));

    var pose = std.mem.zeroes(exports.BatchPoseHeader);
    pose.pose_m_f32_bits[0] = @bitCast(@as(f32, 1.25));
    pose.pose_m_f32_bits[1] = @bitCast(@as(f32, -0.5));
    pose.pose_m_f32_bits[4] = @bitCast(@as(f32, 0.75));
    pose.pose_m_f32_bits[5] = @bitCast(@as(f32, 1.5));
    pose.pose_m_f32_bits[10] = @bitCast(@as(f32, -2.0));
    pose.pose_m_f32_bits[12] = @bitCast(@as(f32, 10.0));
    pose.pose_m_f32_bits[13] = @bitCast(@as(f32, 20.0));
    pose.pose_m_f32_bits[14] = @bitCast(@as(f32, -30.0));
    pose.pose_m_f32_bits[15] = @bitCast(@as(f32, 1.0));
    pose.normal_m_f32_bits[0] = @bitCast(@as(f32, 1.0));
    pose.normal_m_f32_bits[4] = @bitCast(@as(f32, 1.0));
    pose.normal_m_f32_bits[8] = @bitCast(@as(f32, 1.0));
    pose.format_kind = @intFromEnum(exports.BatchFormatKind.block_28b);
    pose.flags = exports.ANVIL_BATCH_FLAG_TRUSTED_NORMALS;

    var quads: [5]exports.BakedQuadInput = undefined;
    for (&quads, 0..) |*q, qi| {
        q.* = std.mem.zeroes(exports.BakedQuadInput);
        for (0..4) |v| {
            const base: f32 = @floatFromInt(qi * 4 + v);
            q.pos_xyz_f32_bits[v * 3 + 0] = @bitCast(base * 0.25);
            q.pos_xyz_f32_bits[v * 3 + 1] = @bitCast(base * 0.5 + 1.0);
            q.pos_xyz_f32_bits[v * 3 + 2] = @bitCast(base * -0.125);
            q.packed_uv[v] = (@as(u64, @as(u32, @bitCast(base * 0.0625))) << 32) |
                @as(u64, @as(u32, @bitCast(base * 0.03125)));
            q.light_coords[v] = 0x00E00070;
            q.brightness[v] = @intCast(200 + v * 10);
        }
        q.color_argb = 0xFF2080E0;
        q.overlay_coords = 0;
        q.light_emission = @intCast(qi * 3);
        q.direction_ordinal = @intCast(qi % 6);
    }

    var out_auto: [5 * 112]u8 = [_]u8{0x5A} ** (5 * 112);
    var out_base: [5 * 112]u8 = [_]u8{0x5A} ** (5 * 112);
    var stats_auto = std.mem.zeroes(exports.BatchStats);
    var stats_base = std.mem.zeroes(exports.BatchStats);

    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_batch_pack_baked_quads(&pose, &quads, 5, &out_auto, out_auto.len, &stats_auto),
    );

    _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_baseline));
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_batch_pack_baked_quads(&pose, &quads, 5, &out_base, out_base.len, &stats_base),
    );
    try std.testing.expectEqualSlices(u8, &out_base, &out_auto);

    var pose_fault = pose;
    pose_fault.fault_mode = @intFromEnum(exports.BatchFaultMode.flip_y_and_swap_rb);
    var out_fault: [5 * 112]u8 = [_]u8{0x5A} ** (5 * 112);
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_batch_pack_baked_quads(&pose_fault, &quads, 5, &out_fault, out_fault.len, null),
    );
    const orig_y: f32 = @bitCast(std.mem.readInt(u32, out_auto[4..8], .little));
    const fault_y: f32 = @bitCast(std.mem.readInt(u32, out_fault[4..8], .little));
    try std.testing.expectEqual(-orig_y, fault_y);
    try std.testing.expect(!std.mem.eql(u8, out_auto[12..16], out_fault[12..16]));
}

test "pack_baked_quads boundary guards identity translation fma and degenerate normals" {
    var pose = std.mem.zeroes(exports.BatchPoseHeader);
    var quad = std.mem.zeroes(exports.BakedQuadInput);
    var dst: [144]u8 = [_]u8{0x7E} ** 144;
    var stats = std.mem.zeroes(exports.BatchStats);

    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.invalid_arg)),
        exports.anvil_batch_pack_baked_quads(null, @ptrCast(&quad), 1, &dst, dst.len, null),
    );
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_batch_pack_baked_quads(&pose, null, 0, null, 0, &stats),
    );
    try std.testing.expectEqual(@as(u64, 0), stats.quads_packed);

    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.buffer_too_small)),
        exports.anvil_batch_pack_baked_quads(&pose, @ptrCast(&quad), 1, &dst, 143, null),
    );

    pose.format_kind = 2;
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.invalid_arg)),
        exports.anvil_batch_pack_baked_quads(&pose, @ptrCast(&quad), 1, &dst, dst.len, null),
    );
    pose.format_kind = 0;

    quad.direction_ordinal = 6;
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.invalid_arg)),
        exports.anvil_batch_pack_baked_quads(&pose, @ptrCast(&quad), 1, &dst, dst.len, null),
    );
    quad.direction_ordinal = 0;

    quad.pos_xyz_f32_bits[0] = @bitCast(@as(f32, 1.5));
    quad.pos_xyz_f32_bits[1] = @bitCast(@as(f32, -2.5));
    quad.pos_xyz_f32_bits[2] = @bitCast(@as(f32, 3.5));
    pose.matrix_props = 8;
    pose.pose_m_f32_bits[12] = @bitCast(@as(f32, 10.0));
    pose.pose_m_f32_bits[13] = @bitCast(@as(f32, 20.0));
    pose.pose_m_f32_bits[14] = @bitCast(@as(f32, 30.0));
    pose.flags = exports.ANVIL_BATCH_FLAG_USE_FMA;

    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_batch_pack_baked_quads(&pose, @ptrCast(&quad), 1, &dst, dst.len, &stats),
    );
    const tx: f32 = @bitCast(std.mem.readInt(u32, dst[0..4], .little));
    const ty: f32 = @bitCast(std.mem.readInt(u32, dst[4..8], .little));
    const tz: f32 = @bitCast(std.mem.readInt(u32, dst[8..12], .little));
    try std.testing.expectEqual(@as(f32, 11.5), tx);
    try std.testing.expectEqual(@as(f32, 17.5), ty);
    try std.testing.expectEqual(@as(f32, 33.5), tz);
    try std.testing.expectEqual(@as(u8, 0), dst[32]);
    try std.testing.expectEqual(@as(u8, 0), dst[33]);
    try std.testing.expectEqual(@as(u8, 0), dst[34]);
    try std.testing.expectEqual(@as(u8, 0x7E), dst[35]);
}
