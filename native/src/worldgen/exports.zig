const std = @import("std");
const abi = @import("abi");
const pv = @import("perlin_volume.zig");
const aq = @import("aquifer.zig");

pub export fn anvil_worldgen_perlin_add_to_volume(
    perms_256: ?[*]const u8,
    params: ?*const pv.PerlinVolumeParams,
    inout_values_f32_bits: ?[*]u32,
    values_len: u32,
    out_stats: ?*pv.WorldgenStats,
) callconv(.c) i32 {
    const p_raw = perms_256 orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const prm = params orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const vals_raw = inout_values_f32_bits orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const perms_arr: *const [256]u8 = p_raw[0..256];
    const vals_slice: []u32 = vals_raw[0..values_len];
    return @intFromEnum(pv.addToVolume(perms_arr, prm.*, vals_slice, out_stats));
}

fn referenceScalarAddToVolume(
    perms: *const [256]u8,
    params: pv.PerlinVolumeParams,
    inout_bits: []u32,
) void {
    @setFloatMode(.strict);
    const gx_tbl = [16]i32{ 1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0, 1, 0, -1, 0 };
    const gy_tbl = [16]i32{ 1, 1, -1, -1, 0, 0, 0, 0, 1, -1, 1, -1, 1, -1, 1, -1 };
    const gz_tbl = [16]i32{ 0, 0, 0, 0, 1, 1, -1, -1, 1, 1, -1, -1, 0, 1, 0, -1 };
    const amp: f32 = @bitCast(params.amplitude_f32_bits);

    var index: usize = 0;
    var ix: i32 = 0;
    while (ix < params.size_x) : (ix += 1) {
        const bx: i32 = params.min_block_x +% (ix *% params.step_block_x);
        const xw: f64 = pv.wrap(@as(f64, @floatFromInt(bx)) * params.xz_scale) + params.offset_x;
        const xi: i32 = pv.mthFloor(xw);
        const xf: f32 = @floatCast(xw - @as(f64, @floatFromInt(xi)));
        const px0: i32 = @as(i32, perms[@as(usize, @intCast(xi & 255))]);
        const px1: i32 = @as(i32, perms[@as(usize, @intCast((xi +% 1) & 255))]);
        const sx: f32 = pv.smoothstepScalar(xf);

        var iz: i32 = 0;
        while (iz < params.size_z) : (iz += 1) {
            const bz: i32 = params.min_block_z +% (iz *% params.step_block_z);
            const zw: f64 = pv.wrap(@as(f64, @floatFromInt(bz)) * params.xz_scale) + params.offset_z;
            const zi: i32 = pv.mthFloor(zw);
            const zf: f32 = @floatCast(zw - @as(f64, @floatFromInt(zi)));
            const sz: f32 = pv.smoothstepScalar(zf);

            var iy: i32 = 0;
            while (iy < params.size_y) : (iy += 1) {
                const by: i32 = params.min_block_y +% (iy *% params.step_block_y);
                const yw: f64 = pv.wrap(@as(f64, @floatFromInt(by)) * params.y_scale) + params.offset_y;
                const yi: i32 = pv.mthFloor(yw);
                const yf: f32 = @floatCast(yw - @as(f64, @floatFromInt(yi)));
                const sy: f32 = pv.smoothstepScalar(yf);

                const p00: i32 = @as(i32, perms[@as(usize, @intCast((px0 +% yi) & 255))]);
                const p01: i32 = @as(i32, perms[@as(usize, @intCast((px0 +% yi +% 1) & 255))]);
                const p10: i32 = @as(i32, perms[@as(usize, @intCast((px1 +% yi) & 255))]);
                const p11: i32 = @as(i32, perms[@as(usize, @intCast((px1 +% yi +% 1) & 255))]);

                const g000: usize = @intCast(perms[@as(usize, @intCast((p00 +% zi) & 255))] & 15);
                const g100: usize = @intCast(perms[@as(usize, @intCast((p10 +% zi) & 255))] & 15);
                const g010: usize = @intCast(perms[@as(usize, @intCast((p01 +% zi) & 255))] & 15);
                const g110: usize = @intCast(perms[@as(usize, @intCast((p11 +% zi) & 255))] & 15);
                const g001: usize = @intCast(perms[@as(usize, @intCast((p00 +% zi +% 1) & 255))] & 15);
                const g101: usize = @intCast(perms[@as(usize, @intCast((p10 +% zi +% 1) & 255))] & 15);
                const g011: usize = @intCast(perms[@as(usize, @intCast((p01 +% zi +% 1) & 255))] & 15);
                const g111: usize = @intCast(perms[@as(usize, @intCast((p11 +% zi +% 1) & 255))] & 15);

                const c000 = (@as(f32, @floatFromInt(gx_tbl[g000])) * xf + @as(f32, @floatFromInt(gz_tbl[g000])) * zf) + @as(f32, @floatFromInt(gy_tbl[g000])) * yf;
                const c100 = (@as(f32, @floatFromInt(gx_tbl[g100])) * (xf - 1.0) + @as(f32, @floatFromInt(gz_tbl[g100])) * zf) + @as(f32, @floatFromInt(gy_tbl[g100])) * yf;
                const c010 = (@as(f32, @floatFromInt(gx_tbl[g010])) * xf + @as(f32, @floatFromInt(gz_tbl[g010])) * zf) + @as(f32, @floatFromInt(gy_tbl[g010])) * (yf - 1.0);
                const c110 = (@as(f32, @floatFromInt(gx_tbl[g110])) * (xf - 1.0) + @as(f32, @floatFromInt(gz_tbl[g110])) * zf) + @as(f32, @floatFromInt(gy_tbl[g110])) * (yf - 1.0);
                const c001 = (@as(f32, @floatFromInt(gx_tbl[g001])) * xf + @as(f32, @floatFromInt(gz_tbl[g001])) * (zf - 1.0)) + @as(f32, @floatFromInt(gy_tbl[g001])) * yf;
                const c101 = (@as(f32, @floatFromInt(gx_tbl[g101])) * (xf - 1.0) + @as(f32, @floatFromInt(gz_tbl[g101])) * (zf - 1.0)) + @as(f32, @floatFromInt(gy_tbl[g101])) * yf;
                const c011 = (@as(f32, @floatFromInt(gx_tbl[g011])) * xf + @as(f32, @floatFromInt(gz_tbl[g011])) * (zf - 1.0)) + @as(f32, @floatFromInt(gy_tbl[g011])) * (yf - 1.0);
                const c111 = (@as(f32, @floatFromInt(gx_tbl[g111])) * (xf - 1.0) + @as(f32, @floatFromInt(gz_tbl[g111])) * (zf - 1.0)) + @as(f32, @floatFromInt(gy_tbl[g111])) * (yf - 1.0);

                const sample = pv.lerp3Scalar(sx, sy, sz, c000, c100, c010, c110, c001, c101, c011, c111);
                const cur: f32 = @bitCast(inout_bits[index]);
                inout_bits[index] = @bitCast(cur + amp * sample);
                index += 1;
            }
        }
    }
}

test "HALF_ROUND_OFF wrap asymmetry and mthFloor JVM d2i semantics" {
    try std.testing.expectEqual(@as(u64, 0x416fffff_ffffffff), @as(u64, @bitCast(pv.HALF_ROUND_OFF)));
    try std.testing.expectEqual(-pv.HALF_ROUND_OFF, pv.wrap(-pv.HALF_ROUND_OFF));
    try std.testing.expect(pv.wrap(pv.HALF_ROUND_OFF) < 0.0);
    try std.testing.expectEqual(@as(i32, 0), pv.mthFloor(std.math.nan(f64)));
    try std.testing.expectEqual(std.math.maxInt(i32), pv.mthFloor(std.math.inf(f64)));
    try std.testing.expectEqual(std.math.minInt(i32), pv.mthFloor(-std.math.inf(f64)));
    try std.testing.expectEqual(@as(i32, -3), pv.mthFloor(-2.1));
}

test "perlin addToVolume matches Vanilla Java bytecode reference at 0 ULP across negative coords, HALF_ROUND_OFF wrap, large Y/Z tiling, and SIMD tails" {
    var perms: [256]u8 = undefined;
    for (0..256) |i| {
        perms[i] = @intCast(i);
    }
    var lcg: u64 = 0x2604_A471_BEEF_CAFE;
    for (0..256) |i| {
        lcg = lcg *% 6364136223846793005 +% 1442695040888963407;
        const span: u64 = @intCast(256 - i);
        const j: usize = i + @as(usize, @intCast((lcg >> 33) % span));
        const tmp = perms[i];
        perms[i] = perms[j];
        perms[j] = tmp;
    }

    const cases = [_]pv.PerlinVolumeParams{
        .{
            .offset_x = 17.375,
            .offset_y = 142.8125,
            .offset_z = 211.0625,
            .xz_scale = 0.015625,
            .y_scale = 0.015625,
            .size_x = 5,
            .size_y = 49,
            .size_z = 5,
            .min_block_x = -64,
            .min_block_y = -64,
            .min_block_z = -32,
            .step_block_x = 4,
            .step_block_y = 8,
            .step_block_z = 4,
            .amplitude_f32_bits = @bitCast(@as(f32, 0.75)),
            .fault_mode = 0,
            .reserved = 0,
        },
        .{
            .offset_x = 255.9921875,
            .offset_y = 0.00390625,
            .offset_z = 128.5,
            .xz_scale = 1.375,
            .y_scale = 0.625,
            .size_x = 3,
            .size_y = 19,
            .size_z = 3,
            .min_block_x = 16777210,
            .min_block_y = -16777220,
            .min_block_z = 33554428,
            .step_block_x = 3,
            .step_block_y = 5,
            .step_block_z = 7,
            .amplitude_f32_bits = @bitCast(@as(f32, -1.25)),
            .fault_mode = 0,
            .reserved = 0,
        },
        .{
            .offset_x = 3.125,
            .offset_y = 99.875,
            .offset_z = 44.25,
            .xz_scale = 0.05,
            .y_scale = 0.09,
            .size_x = 1,
            .size_y = 519,
            .size_z = 260,
            .min_block_x = -12,
            .min_block_y = -128,
            .min_block_z = -512,
            .step_block_x = 1,
            .step_block_y = 1,
            .step_block_z = 2,
            .amplitude_f32_bits = @bitCast(@as(f32, 0.33333334)),
            .fault_mode = 0,
            .reserved = 0,
        },
    };

    for (cases) |prm| {
        const len: usize = @as(usize, @intCast(prm.size_x)) * @as(usize, @intCast(prm.size_y)) * @as(usize, @intCast(prm.size_z));
        const expected = try std.testing.allocator.alloc(u32, len);
        defer std.testing.allocator.free(expected);
        const actual = try std.testing.allocator.alloc(u32, len);
        defer std.testing.allocator.free(actual);

        for (0..len) |idx| {
            const seed_val: f32 = @as(f32, @floatFromInt(@as(i32, @intCast(idx % 97)) - 48)) * 0.03125;
            const bits: u32 = @bitCast(seed_val);
            expected[idx] = bits;
            actual[idx] = bits;
        }

        referenceScalarAddToVolume(&perms, prm, expected);

        var stats: pv.WorldgenStats = undefined;
        const rc = anvil_worldgen_perlin_add_to_volume(&perms, &prm, actual.ptr, @intCast(len), &stats);
        try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), rc);
        try std.testing.expectEqualSlices(u32, expected, actual);
        try std.testing.expectEqual(@as(u64, 1), stats.volumes_evaluated);
        try std.testing.expectEqual(@as(u64, @intCast(prm.size_x)) * @as(u64, @intCast(prm.size_z)), stats.columns_evaluated);
        try std.testing.expectEqual(@as(u64, len), stats.cells_accumulated);
    }
}

test "perlin addToVolume boundary guards and negative fault modes" {
    var perms: [256]u8 = undefined;
    for (0..256) |i| {
        perms[i] = @intCast((i * 73 + 19) & 255);
    }

    var base: pv.PerlinVolumeParams = .{
        .offset_x = 11.25,
        .offset_y = 22.5,
        .offset_z = 33.75,
        .xz_scale = 0.11,
        .y_scale = 0.17,
        .size_x = 2,
        .size_y = 7,
        .size_z = 2,
        .min_block_x = 0,
        .min_block_y = 0,
        .min_block_z = 0,
        .step_block_x = 4,
        .step_block_y = 4,
        .step_block_z = 4,
        .amplitude_f32_bits = @bitCast(@as(f32, 1.0)),
        .fault_mode = 0,
        .reserved = 0,
    };

    var clean = [_]u32{0} ** 28;
    var stats: pv.WorldgenStats = undefined;

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_worldgen_perlin_add_to_volume(null, &base, &clean, 28, &stats));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_worldgen_perlin_add_to_volume(&perms, null, &clean, 28, &stats));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_worldgen_perlin_add_to_volume(&perms, &base, null, 28, &stats));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.buffer_too_small), anvil_worldgen_perlin_add_to_volume(&perms, &base, &clean, 27, &stats));

    var bad = base;
    bad.size_y = 0;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_worldgen_perlin_add_to_volume(&perms, &bad, &clean, 28, &stats));

    bad = base;
    bad.step_block_z = 0;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_worldgen_perlin_add_to_volume(&perms, &bad, &clean, 28, &stats));

    bad = base;
    bad.size_x = 65536;
    bad.size_y = 65536;
    bad.size_z = 1024;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_worldgen_perlin_add_to_volume(&perms, &bad, &clean, 28, &stats));

    bad = base;
    bad.fault_mode = 99;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_worldgen_perlin_add_to_volume(&perms, &bad, &clean, 28, &stats));

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_worldgen_perlin_add_to_volume(&perms, &base, &clean, 28, &stats));
    try std.testing.expectEqual(@as(u64, 16), stats.simd_lanes_evaluated);
    try std.testing.expectEqual(@as(u64, 28), stats.cells_accumulated);

    var fault_smooth = [_]u32{0} ** 28;
    var p_smooth = base;
    p_smooth.fault_mode = @intFromEnum(pv.WorldgenFaultMode.skip_smoothstep);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_worldgen_perlin_add_to_volume(&perms, &p_smooth, &fault_smooth, 28, null));
    var smooth_diffs: usize = 0;
    for (0..28) |i| {
        if (clean[i] != fault_smooth[i]) smooth_diffs += 1;
    }
    try std.testing.expect(smooth_diffs > 0);

    var fault_tail = [_]u32{0x3f000000} ** 28;
    var clean_from_half = [_]u32{0x3f000000} ** 28;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_worldgen_perlin_add_to_volume(&perms, &base, &clean_from_half, 28, null));

    var p_tail = base;
    p_tail.fault_mode = @intFromEnum(pv.WorldgenFaultMode.drop_y_tail);
    var tail_stats: pv.WorldgenStats = undefined;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_worldgen_perlin_add_to_volume(&perms, &p_tail, &fault_tail, 28, &tail_stats));
    try std.testing.expectEqual(@as(u64, 16), tail_stats.cells_accumulated);
    var tail_diffs: usize = 0;
    for (0..4) |col| {
        try std.testing.expectEqualSlices(u32, clean_from_half[col * 7 .. col * 7 + 4], fault_tail[col * 7 .. col * 7 + 4]);
        for (4..7) |rem| {
            try std.testing.expectEqual(@as(u32, 0x3f000000), fault_tail[col * 7 + rem]);
            if (clean_from_half[col * 7 + rem] != fault_tail[col * 7 + rem]) tail_diffs += 1;
        }
    }
    try std.testing.expect(tail_diffs > 0);
}

pub export fn anvil_worldgen_smeared_perlin_add_to_volume(
    perms_256: ?[*]const u8,
    params: ?*const pv.SmearedPerlinVolumeParams,
    inout_values_f32_bits: ?[*]u32,
    values_len: u32,
    out_stats: ?*pv.WorldgenStats,
) callconv(.c) i32 {
    const p_raw = perms_256 orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const prm = params orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const vals_raw = inout_values_f32_bits orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const perms_arr: *const [256]u8 = p_raw[0..256];
    const vals_slice: []u32 = vals_raw[0..values_len];
    return @intFromEnum(pv.smearedAddToVolume(perms_arr, prm.*, vals_slice, out_stats));
}

fn referenceScalarSmearedAddToVolume(
    perms: *const [256]u8,
    params: pv.SmearedPerlinVolumeParams,
    inout_bits: []u32,
) void {
    @setFloatMode(.strict);
    const gx_tbl = [16]i32{ 1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0, 1, 0, -1, 0 };
    const gy_tbl = [16]i32{ 1, 1, -1, -1, 0, 0, 0, 0, 1, -1, 1, -1, 1, -1, 1, -1 };
    const gz_tbl = [16]i32{ 0, 0, 0, 0, 1, 1, -1, -1, 1, 1, -1, -1, 0, 1, 0, -1 };
    const amp: f32 = @bitCast(params.amplitude_f32_bits);

    var index: usize = 0;
    var ix: i32 = 0;
    while (ix < params.size_x) : (ix += 1) {
        const bx: i32 = params.min_block_x +% (ix *% params.step_block_x);
        const xw: f64 = pv.wrap(@as(f64, @floatFromInt(bx)) * params.xz_scale) + params.offset_x;
        const xi: i32 = pv.mthFloor(xw);
        const xf: f32 = @floatCast(xw - @as(f64, @floatFromInt(xi)));
        const px0: i32 = @as(i32, perms[@as(usize, @intCast(xi & 255))]);
        const px1: i32 = @as(i32, perms[@as(usize, @intCast((xi +% 1) & 255))]);
        const sx: f32 = pv.smoothstepScalar(xf);

        var iz: i32 = 0;
        while (iz < params.size_z) : (iz += 1) {
            const bz: i32 = params.min_block_z +% (iz *% params.step_block_z);
            const zw: f64 = pv.wrap(@as(f64, @floatFromInt(bz)) * params.xz_scale) + params.offset_z;
            const zi: i32 = pv.mthFloor(zw);
            const zf: f32 = @floatCast(zw - @as(f64, @floatFromInt(zi)));
            const sz: f32 = pv.smoothstepScalar(zf);

            var iy: i32 = 0;
            while (iy < params.size_y) : (iy += 1) {
                const by: i32 = params.min_block_y +% (iy *% params.step_block_y);
                const y_scaled: f64 = @as(f64, @floatFromInt(by)) * params.y_scale;
                const yw: f64 = pv.wrap(y_scaled) + params.offset_y;
                const yi: i32 = pv.mthFloor(yw);
                const yf_f64: f64 = yw - @as(f64, @floatFromInt(yi));
                const sy: f32 = pv.smoothstepScalar(@as(f32, @floatCast(yf_f64)));
                const yf_fudged: f32 = @floatCast(yf_f64 - pv.computeFudgeY(y_scaled, yf_f64, params.fudge_y_scale));

                const p00: i32 = @as(i32, perms[@as(usize, @intCast((px0 +% yi) & 255))]);
                const p01: i32 = @as(i32, perms[@as(usize, @intCast((px0 +% yi +% 1) & 255))]);
                const p10: i32 = @as(i32, perms[@as(usize, @intCast((px1 +% yi) & 255))]);
                const p11: i32 = @as(i32, perms[@as(usize, @intCast((px1 +% yi +% 1) & 255))]);

                const g000: usize = @intCast(perms[@as(usize, @intCast((p00 +% zi) & 255))] & 15);
                const g100: usize = @intCast(perms[@as(usize, @intCast((p10 +% zi) & 255))] & 15);
                const g010: usize = @intCast(perms[@as(usize, @intCast((p01 +% zi) & 255))] & 15);
                const g110: usize = @intCast(perms[@as(usize, @intCast((p11 +% zi) & 255))] & 15);
                const g001: usize = @intCast(perms[@as(usize, @intCast((p00 +% zi +% 1) & 255))] & 15);
                const g101: usize = @intCast(perms[@as(usize, @intCast((p10 +% zi +% 1) & 255))] & 15);
                const g011: usize = @intCast(perms[@as(usize, @intCast((p01 +% zi +% 1) & 255))] & 15);
                const g111: usize = @intCast(perms[@as(usize, @intCast((p11 +% zi +% 1) & 255))] & 15);

                const c000 = (@as(f32, @floatFromInt(gx_tbl[g000])) * xf + @as(f32, @floatFromInt(gz_tbl[g000])) * zf) + @as(f32, @floatFromInt(gy_tbl[g000])) * yf_fudged;
                const c100 = (@as(f32, @floatFromInt(gx_tbl[g100])) * (xf - 1.0) + @as(f32, @floatFromInt(gz_tbl[g100])) * zf) + @as(f32, @floatFromInt(gy_tbl[g100])) * yf_fudged;
                const c010 = (@as(f32, @floatFromInt(gx_tbl[g010])) * xf + @as(f32, @floatFromInt(gz_tbl[g010])) * zf) + @as(f32, @floatFromInt(gy_tbl[g010])) * (yf_fudged - 1.0);
                const c110 = (@as(f32, @floatFromInt(gx_tbl[g110])) * (xf - 1.0) + @as(f32, @floatFromInt(gz_tbl[g110])) * zf) + @as(f32, @floatFromInt(gy_tbl[g110])) * (yf_fudged - 1.0);
                const c001 = (@as(f32, @floatFromInt(gx_tbl[g001])) * xf + @as(f32, @floatFromInt(gz_tbl[g001])) * (zf - 1.0)) + @as(f32, @floatFromInt(gy_tbl[g001])) * yf_fudged;
                const c101 = (@as(f32, @floatFromInt(gx_tbl[g101])) * (xf - 1.0) + @as(f32, @floatFromInt(gz_tbl[g101])) * (zf - 1.0)) + @as(f32, @floatFromInt(gy_tbl[g101])) * yf_fudged;
                const c011 = (@as(f32, @floatFromInt(gx_tbl[g011])) * xf + @as(f32, @floatFromInt(gz_tbl[g011])) * (zf - 1.0)) + @as(f32, @floatFromInt(gy_tbl[g011])) * (yf_fudged - 1.0);
                const c111 = (@as(f32, @floatFromInt(gx_tbl[g111])) * (xf - 1.0) + @as(f32, @floatFromInt(gz_tbl[g111])) * (zf - 1.0)) + @as(f32, @floatFromInt(gy_tbl[g111])) * (yf_fudged - 1.0);

                const sample = pv.lerp3Scalar(sx, sy, sz, c000, c100, c010, c110, c001, c101, c011, c111);
                const cur: f32 = @bitCast(inout_bits[index]);
                inout_bits[index] = @bitCast(cur + amp * sample);
                index += 1;
            }
        }
    }
}

test "smeared perlin SHIFT_UP_EPSILON float-to-double promotion and 0-ULP volume parity across BlendedNoise scales, y>=0 smearing, wrapping, tiling, and fault modes" {
    try std.testing.expectEqual(@as(u64, 0x3E7AD7F2_A0000000), @as(u64, @bitCast(pv.SHIFT_UP_EPSILON_F64)));

    var perms: [256]u8 = undefined;
    for (0..256) |i| {
        perms[i] = @intCast(i);
    }
    var lcg: u64 = 0x2604_5EA1_CAFE_BEEF;
    for (0..256) |i| {
        lcg = lcg *% 6364136223846793005 +% 1442695040888963407;
        const span: u64 = @intCast(256 - i);
        const j: usize = i + @as(usize, @intCast((lcg >> 33) % span));
        const tmp = perms[i];
        perms[i] = perms[j];
        perms[j] = tmp;
    }

    const cases = [_]pv.SmearedPerlinVolumeParams{
        .{
            .offset_x = 17.375,
            .offset_y = 0.8125,
            .offset_z = 211.0625,
            .xz_scale = 0.0209110107421875,
            .y_scale = 0.041822021484375,
            .fudge_y_scale = 0.3341827392578125,
            .size_x = 5,
            .size_y = 49,
            .size_z = 5,
            .min_block_x = -64,
            .min_block_y = -64,
            .min_block_z = -32,
            .step_block_x = 4,
            .step_block_y = 8,
            .step_block_z = 4,
            .amplitude_f32_bits = @bitCast(@as(f32, 0.75)),
            .fault_mode = 0,
            .reserved = 0,
        },
        .{
            .offset_x = 255.9921875,
            .offset_y = 0.99609375,
            .offset_z = 128.5,
            .xz_scale = 1.375,
            .y_scale = 0.03125,
            .fudge_y_scale = 0.125,
            .size_x = 3,
            .size_y = 27,
            .size_z = 3,
            .min_block_x = 16777210,
            .min_block_y = -16,
            .min_block_z = 33554428,
            .step_block_x = 3,
            .step_block_y = 1,
            .step_block_z = 7,
            .amplitude_f32_bits = @bitCast(@as(f32, -1.25)),
            .fault_mode = 0,
            .reserved = 0,
        },
        .{
            .offset_x = 3.125,
            .offset_y = 99.875,
            .offset_z = 44.25,
            .xz_scale = 0.05,
            .y_scale = 0.09,
            .fudge_y_scale = 5475.296,
            .size_x = 1,
            .size_y = 519,
            .size_z = 260,
            .min_block_x = -12,
            .min_block_y = -128,
            .min_block_z = -512,
            .step_block_x = 1,
            .step_block_y = 1,
            .step_block_z = 2,
            .amplitude_f32_bits = @bitCast(@as(f32, 0.33333334)),
            .fault_mode = 0,
            .reserved = 0,
        },
    };

    for (cases) |prm| {
        const len: usize = @as(usize, @intCast(prm.size_x)) * @as(usize, @intCast(prm.size_y)) * @as(usize, @intCast(prm.size_z));
        const expected = try std.testing.allocator.alloc(u32, len);
        defer std.testing.allocator.free(expected);
        const actual = try std.testing.allocator.alloc(u32, len);
        defer std.testing.allocator.free(actual);

        for (0..len) |idx| {
            const seed_val: f32 = @as(f32, @floatFromInt(@as(i32, @intCast(idx % 97)) - 48)) * 0.03125;
            const bits: u32 = @bitCast(seed_val);
            expected[idx] = bits;
            actual[idx] = bits;
        }

        referenceScalarSmearedAddToVolume(&perms, prm, expected);

        var stats: pv.WorldgenStats = undefined;
        const rc = anvil_worldgen_smeared_perlin_add_to_volume(&perms, &prm, actual.ptr, @intCast(len), &stats);
        try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), rc);
        try std.testing.expectEqualSlices(u32, expected, actual);
        try std.testing.expectEqual(@as(u64, 1), stats.volumes_evaluated);
        try std.testing.expectEqual(@as(u64, @intCast(prm.size_x)) * @as(u64, @intCast(prm.size_z)), stats.columns_evaluated);
        try std.testing.expectEqual(@as(u64, len), stats.cells_accumulated);
    }

    var fault_prm = cases[0];
    fault_prm.size_x = 2;
    fault_prm.size_y = 7;
    fault_prm.size_z = 2;
    var clean = [_]u32{0x3f000000} ** 28;
    var smooth_fault = [_]u32{0x3f000000} ** 28;
    var tail_fault = [_]u32{0x3f000000} ** 28;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_worldgen_smeared_perlin_add_to_volume(&perms, &fault_prm, &clean, 28, null));

    fault_prm.fault_mode = @intFromEnum(pv.WorldgenFaultMode.skip_smoothstep);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_worldgen_smeared_perlin_add_to_volume(&perms, &fault_prm, &smooth_fault, 28, null));
    var s_diff: usize = 0;
    for (0..28) |i| {
        if (clean[i] != smooth_fault[i]) s_diff += 1;
    }
    try std.testing.expect(s_diff > 0);

    fault_prm.fault_mode = @intFromEnum(pv.WorldgenFaultMode.drop_y_tail);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_worldgen_smeared_perlin_add_to_volume(&perms, &fault_prm, &tail_fault, 28, null));
    var t_diff: usize = 0;
    for (0..28) |i| {
        if (clean[i] != tail_fault[i]) t_diff += 1;
    }
    try std.testing.expect(t_diff > 0);
}

pub export fn anvil_aquifer_find_nearest3_v4(
    grid: ?*const aq.AquiferGridParams,
    location_cache: ?[*]const i64,
    cache_len: u32,
    x: i32,
    y: i32,
    z: i32,
    out_result: ?*aq.AquiferNearest4,
    out_stats: ?*aq.AquiferStats,
) callconv(.c) i32 {
    const g = grid orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const c_raw = location_cache orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out = out_result orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const slice = c_raw[0..cache_len];
    return @intFromEnum(aq.findNearest4(g.*, slice, x, y, z, out, out_stats));
}

pub export fn anvil_aquifer_compute_batch_v4(
    grid: ?*const aq.AquiferGridParams,
    location_cache: ?[*]const i64,
    cache_len: u32,
    xs: ?[*]const i32,
    ys: ?[*]const i32,
    zs: ?[*]const i32,
    count: u32,
    out_results: ?[*]aq.AquiferNearest4,
    out_capacity: u32,
    out_stats: ?*aq.AquiferStats,
) callconv(.c) i32 {
    const g = grid orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const c_raw = location_cache orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const xs_raw = xs orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const ys_raw = ys orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const zs_raw = zs orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out_raw = out_results orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (out_capacity < count) {
        return @intFromEnum(abi.ErrorCode.buffer_too_small);
    }
    return @intFromEnum(aq.computeBatch(
        g.*,
        c_raw[0..cache_len],
        xs_raw[0..count],
        ys_raw[0..count],
        zs_raw[0..count],
        out_raw[0..out_capacity],
        out_stats,
    ));
}

test "aquifer BlockPos pack/unpack round-trip and negative coordinates" {
    const samples = [_][3]i32{
        .{ 0, 0, 0 },
        .{ -1, -1, -1 },
        .{ -30000000, -2048, 30000000 },
        .{ 30000000, 2047, -30000000 },
        .{ 123456, -64, -654321 },
    };
    for (samples) |s| {
        const packed_pos = aq.packPos(s[0], s[1], s[2]);
        try std.testing.expectEqual(s[0], aq.unpackPosX(packed_pos));
        try std.testing.expectEqual(s[1], aq.unpackPosY(packed_pos));
        try std.testing.expectEqual(s[2], aq.unpackPosZ(packed_pos));
    }
}

test "aquifer findNearest4 sorting, cache miss, batch, and swap fault mode" {
    const grid = aq.AquiferGridParams{
        .min_grid_x = -2,
        .min_grid_y = -6,
        .min_grid_z = -2,
        .grid_size_x = 4,
        .grid_size_y = 5,
        .grid_size_z = 4,
        .fault_mode = @intFromEnum(aq.AquiferFaultMode.none),
        .reserved = 0,
    };
    var cache: [80]i64 = undefined;
    var gy: i32 = 0;
    while (gy < grid.grid_size_y) : (gy += 1) {
        var gz: i32 = 0;
        while (gz < grid.grid_size_z) : (gz += 1) {
            var gx: i32 = 0;
            while (gx < grid.grid_size_x) : (gx += 1) {
                const wx = grid.min_grid_x + gx;
                const wy = grid.min_grid_y + gy;
                const wz = grid.min_grid_z + gz;
                const idx = @as(usize, @intCast(aq.getIndex(grid, wx, wy, wz)));
                cache[idx] = aq.packPos(wx * 16 + @mod(gx * 3, 10), wy * 12 + @mod(gy * 5, 9), wz * 16 + @mod(gz * 7, 10));
            }
        }
    }

    var out: aq.AquiferNearest4 = undefined;
    var stats = aq.AquiferStats{ .queries_evaluated = 0, .cells_scanned = 0, .cache_misses = 0 };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_aquifer_find_nearest3_v4(&grid, &cache, 80, -3, -42, 7, &out, &stats));
    try std.testing.expect(out.dist1 <= out.dist2);
    try std.testing.expect(out.dist2 <= out.dist3);
    try std.testing.expect(out.dist3 <= out.dist4);
    try std.testing.expectEqual(@as(u64, 1), stats.queries_evaluated);
    try std.testing.expectEqual(@as(u64, 12), stats.cells_scanned);
    try std.testing.expectEqual(@as(u64, 0), stats.cache_misses);

    var fault_grid = grid;
    fault_grid.fault_mode = @intFromEnum(aq.AquiferFaultMode.swap_nearest);
    var fault_out: aq.AquiferNearest4 = undefined;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_aquifer_find_nearest3_v4(&fault_grid, &cache, 80, -3, -42, 7, &fault_out, null));
    try std.testing.expectEqual(out.idx1, fault_out.idx2);
    try std.testing.expectEqual(out.idx2, fault_out.idx1);
    try std.testing.expectEqual(out.dist1, fault_out.dist2);
    try std.testing.expectEqual(out.dist2, fault_out.dist1);

    const xs = [_]i32{ -3, -2, 0 };
    const ys = [_]i32{ -42, -40, -36 };
    const zs = [_]i32{ 7, 8, -5 };
    var batch_out: [3]aq.AquiferNearest4 = undefined;
    var bstats = aq.AquiferStats{ .queries_evaluated = 0, .cells_scanned = 0, .cache_misses = 0 };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_aquifer_compute_batch_v4(&grid, &cache, 80, &xs, &ys, &zs, 3, &batch_out, 3, &bstats));
    try std.testing.expectEqual(@as(u64, 3), bstats.queries_evaluated);
    try std.testing.expectEqual(@as(u64, 36), bstats.cells_scanned);
    try std.testing.expectEqual(out.idx1, batch_out[0].idx1);
    try std.testing.expectEqual(out.dist1, batch_out[0].dist1);

    const saved = cache[@as(usize, @intCast(out.idx1))];
    cache[@as(usize, @intCast(out.idx1))] = aq.UNINITIALIZED_POS;
    var miss_stats = aq.AquiferStats{ .queries_evaluated = 0, .cells_scanned = 0, .cache_misses = 0 };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil_aquifer_find_nearest3_v4(&grid, &cache, 80, -3, -42, 7, &out, &miss_stats));
    try std.testing.expectEqual(@as(u64, 1), miss_stats.cache_misses);
    cache[@as(usize, @intCast(out.idx1))] = saved;
}
