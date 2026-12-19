const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");

pub const chunkrender = @import("avx2_chunkrender.zig");
pub const culling = @import("avx2_culling.zig");
pub const batch = @import("avx2_batch.zig");
pub const shader = @import("avx2_shader.zig");
pub const mesher_v4 = @import("avx2_mesher_v4.zig");
pub const occlusion_v4 = @import("avx2_occlusion_v4.zig");

const Vec4 = @Vector(4, f64);

pub const Avx2ScanOutcome = struct {
    next_index: usize,
    count: u32,
    buffer_too_small: bool,
};

pub const Avx2SingleRunStep = struct {
    next_index: u32,
    delta: f64,
    early_zero: bool,
};

pub const Avx2MultiOutcome = struct {
    delta: f64,
    seam_fallback: bool,
};

pub fn compiledWithAvx2Target() bool {
    if (builtin.cpu.arch != .x86_64) return false;
    return std.Target.x86.featureSetHas(builtin.cpu.features, .avx2);
}

pub noinline fn scanSectionBucketAvx2(
    min_x: [*]align(64) const f64,
    min_y: [*]align(64) const f64,
    min_z: [*]align(64) const f64,
    max_x: [*]align(64) const f64,
    max_y: [*]align(64) const f64,
    max_z: [*]align(64) const f64,
    slots: [*]const u32,
    type_masks: [*]const u64,
    bucket_len: usize,
    query: abi.Aabb,
    required_type_mask: u64,
    inclusive_max_x: bool,
    out_slots: []u32,
    start_count: u32,
    stats: *abi.QueryStats,
) Avx2ScanOutcome {
    const q_min_x: Vec4 = @splat(query.min_x);
    const q_min_y: Vec4 = @splat(query.min_y);
    const q_min_z: Vec4 = @splat(query.min_z);
    const q_max_x: Vec4 = @splat(query.max_x);
    const q_max_y: Vec4 = @splat(query.max_y);
    const q_max_z: Vec4 = @splat(query.max_z);

    var i: usize = 0;
    var count: u32 = start_count;

    while (i + 4 <= bucket_len) : (i += 4) {
        stats.simd_vectors_evaluated += 1;
        stats.entities_tested += 4;

        const e_min_x: Vec4 = min_x[i..][0..4].*;
        const e_max_x: Vec4 = max_x[i..][0..4].*;
        const e_min_y: Vec4 = min_y[i..][0..4].*;
        const e_max_y: Vec4 = max_y[i..][0..4].*;
        const e_min_z: Vec4 = min_z[i..][0..4].*;
        const e_max_z: Vec4 = max_z[i..][0..4].*;

        const cmp_x = if (inclusive_max_x)
            (e_min_x <= q_max_x)
        else
            (e_min_x < q_max_x);

        const hit_vec = cmp_x & (e_max_x > q_min_x) &
            (e_min_y < q_max_y) & (e_max_y > q_min_y) &
            (e_min_z < q_max_z) & (e_max_z > q_min_z);

        if (@reduce(.Or, hit_vec)) {
            inline for (0..4) |lane| {
                if (hit_vec[lane]) {
                    const idx = i + lane;
                    if (required_type_mask == 0 or (type_masks[idx] & required_type_mask) != 0) {
                        if (count >= out_slots.len) {
                            return .{
                                .next_index = i,
                                .count = count,
                                .buffer_too_small = true,
                            };
                        }
                        out_slots[count] = slots[idx];
                        count += 1;
                    }
                }
            }
        }
    }

    return .{
        .next_index = i,
        .count = count,
        .buffer_too_small = false,
    };
}

pub noinline fn sweepSingleRunAvx2(
    p1_min: [*]const f64,
    p1_max: [*]const f64,
    p2_min: [*]const f64,
    p2_max: [*]const f64,
    a_min: [*]const f64,
    a_max: [*]const f64,
    start_index: u32,
    end_index: u32,
    e_p1_lo: f64,
    e_p1_hi: f64,
    e_p2_lo: f64,
    e_p2_hi: f64,
    e_a_min: f64,
    e_a_max: f64,
    eps: f64,
    initial_delta: f64,
    shapes_visited: *u64,
    boxes_tested: *u64,
    simd_vectors_evaluated: *u64,
) Avx2SingleRunStep {
    var idx = start_index;
    var delta = initial_delta;
    const neg_eps = -eps;

    const v_p1_lo: Vec4 = @splat(e_p1_lo);
    const v_p1_hi: Vec4 = @splat(e_p1_hi);
    const v_p2_lo: Vec4 = @splat(e_p2_lo);
    const v_p2_hi: Vec4 = @splat(e_p2_hi);
    const v_a_max: Vec4 = @splat(e_a_max);
    const v_a_min: Vec4 = @splat(e_a_min);
    const v_a_max_eps: Vec4 = @splat(e_a_max - eps);
    const v_a_min_eps: Vec4 = @splat(e_a_min + eps);
    const v_neg_eps: Vec4 = @splat(neg_eps);
    const v_pos_eps: Vec4 = @splat(eps);

    outer: while (idx + 4 <= end_index) {
        if (@abs(delta) < eps) {
            shapes_visited.* += 1;
            return .{ .next_index = end_index, .delta = 0.0, .early_zero = true };
        }
        if (!(delta > 0.0) and !(delta < 0.0)) {
            const rem_shapes: u64 = end_index - idx;
            shapes_visited.* += rem_shapes;
            boxes_tested.* += rem_shapes;
            return .{ .next_index = end_index, .delta = delta, .early_zero = false };
        }

        simd_vectors_evaluated.* += 1;
        const base: usize = idx;
        const b_p1_min: Vec4 = p1_min[base..][0..4].*;
        const b_p1_max: Vec4 = p1_max[base..][0..4].*;
        const b_p2_min: Vec4 = p2_min[base..][0..4].*;
        const b_p2_max: Vec4 = p2_max[base..][0..4].*;
        const b_a_min: Vec4 = a_min[base..][0..4].*;
        const b_a_max: Vec4 = a_max[base..][0..4].*;

        const perp = (v_p1_lo < b_p1_max) & (b_p1_min <= v_p1_hi) &
            (v_p2_lo < b_p2_max) & (b_p2_min <= v_p2_hi);

        const was_pos = delta > 0.0;
        const d_vec: Vec4 = if (was_pos) (b_a_min - v_a_max) else (b_a_max - v_a_min);
        const hit: @Vector(4, bool) = if (was_pos)
            (perp & (v_a_max_eps < b_a_min) & (d_vec >= v_neg_eps))
        else
            (perp & (b_a_max <= v_a_min_eps) & (d_vec <= v_pos_eps));

        if (!@reduce(.Or, hit)) {
            shapes_visited.* += 4;
            boxes_tested.* += 4;
            idx += 4;
            continue;
        }

        inline for (0..4) |lane| {
            if (lane > 0) {
                if (@abs(delta) < eps) {
                    shapes_visited.* += 1;
                    return .{ .next_index = end_index, .delta = 0.0, .early_zero = true };
                }
                if ((was_pos and !(delta > 0.0)) or (!was_pos and !(delta < 0.0))) {
                    idx += @intCast(lane);
                    continue :outer;
                }
            }
            shapes_visited.* += 1;
            boxes_tested.* += 1;
            if (hit[lane]) {
                const d = d_vec[lane];
                if (was_pos) {
                    if (d < delta) delta = d;
                } else {
                    if (d > delta) delta = d;
                }
            }
        }
        idx += 4;
    }

    return .{ .next_index = idx, .delta = delta, .early_zero = false };
}

pub noinline fn sweepMultiSoaAvx2(
    p1_min: [*]const f64,
    p1_max: [*]const f64,
    p2_min: [*]const f64,
    p2_max: [*]const f64,
    a_min: [*]const f64,
    a_max: [*]const f64,
    box_count: u32,
    has_offset: bool,
    off_p1: f64,
    off_p2: f64,
    off_a: f64,
    check_seam: bool,
    e_p1_lo: f64,
    e_p1_hi: f64,
    e_p2_lo: f64,
    e_p2_hi: f64,
    e_a_min: f64,
    e_a_max: f64,
    eps: f64,
    initial_delta: f64,
    boxes_tested: *u64,
    simd_vectors_evaluated: *u64,
) Avx2MultiOutcome {
    if (box_count == 0 or (!(initial_delta > 0.0) and !(initial_delta < 0.0))) {
        boxes_tested.* += box_count;
        return .{ .delta = initial_delta, .seam_fallback = false };
    }

    var cur_delta = initial_delta;
    const is_pos = initial_delta > 0.0;
    const neg_eps = -eps;

    const v_p1_lo: Vec4 = @splat(e_p1_lo);
    const v_p1_hi: Vec4 = @splat(e_p1_hi);
    const v_p2_lo: Vec4 = @splat(e_p2_lo);
    const v_p2_hi: Vec4 = @splat(e_p2_hi);
    const v_a_max: Vec4 = @splat(e_a_max);
    const v_a_min: Vec4 = @splat(e_a_min);
    const v_a_max_eps: Vec4 = @splat(e_a_max - eps);
    const v_a_min_eps: Vec4 = @splat(e_a_min + eps);
    const v_neg_eps: Vec4 = @splat(neg_eps);
    const v_pos_eps: Vec4 = @splat(eps);

    const v_off_p1: Vec4 = @splat(off_p1);
    const v_off_p2: Vec4 = @splat(off_p2);
    const v_off_a: Vec4 = @splat(off_a);

    var i: u32 = 0;
    while (i < box_count) : (i += 4) {
        const rem = box_count - i;
        const valid: @Vector(4, bool) = if (rem >= 4)
            @splat(true)
        else
            .{ true, rem > 1, rem > 2, false };

        simd_vectors_evaluated.* += 1;
        boxes_tested.* += @min(@as(u64, 4), @as(u64, rem));

        const base: usize = i;
        const raw_p1_min: Vec4 = p1_min[base..][0..4].*;
        const raw_p1_max: Vec4 = p1_max[base..][0..4].*;
        const raw_p2_min: Vec4 = p2_min[base..][0..4].*;
        const raw_p2_max: Vec4 = p2_max[base..][0..4].*;
        const raw_a_min: Vec4 = a_min[base..][0..4].*;
        const raw_a_max: Vec4 = a_max[base..][0..4].*;

        const b_p1_min = if (has_offset) (raw_p1_min + v_off_p1) else raw_p1_min;
        const b_p1_max = if (has_offset) (raw_p1_max + v_off_p1) else raw_p1_max;
        const b_p2_min = if (has_offset) (raw_p2_min + v_off_p2) else raw_p2_min;
        const b_p2_max = if (has_offset) (raw_p2_max + v_off_p2) else raw_p2_max;
        const b_a_min = if (has_offset) (raw_a_min + v_off_a) else raw_a_min;
        const b_a_max = if (has_offset) (raw_a_max + v_off_a) else raw_a_max;

        const perp = valid &
            (v_p1_lo < b_p1_max) & (b_p1_min <= v_p1_hi) &
            (v_p2_lo < b_p2_max) & (b_p2_min <= v_p2_hi);

        if (is_pos) {
            if (check_seam) {
                const pen = perp & (b_a_min <= v_a_max_eps) & (v_a_max_eps < b_a_max);
                if (@reduce(.Or, pen)) {
                    return .{ .delta = cur_delta, .seam_fallback = true };
                }
            }
            const d_vec = b_a_min - v_a_max;
            const hit = perp & (v_a_max_eps < b_a_min) & (d_vec >= v_neg_eps);
            if (@reduce(.Or, hit)) {
                inline for (0..4) |lane| {
                    if (hit[lane]) {
                        const d = d_vec[lane];
                        if (d < cur_delta) cur_delta = d;
                    }
                }
            }
        } else {
            if (check_seam) {
                const pen = perp & (b_a_min < v_a_min_eps) & (v_a_min_eps <= b_a_max);
                if (@reduce(.Or, pen)) {
                    return .{ .delta = cur_delta, .seam_fallback = true };
                }
            }
            const d_vec = b_a_max - v_a_min;
            const hit = perp & (b_a_max <= v_a_min_eps) & (d_vec <= v_pos_eps);
            if (@reduce(.Or, hit)) {
                inline for (0..4) |lane| {
                    if (hit[lane]) {
                        const d = d_vec[lane];
                        if (d > cur_delta) cur_delta = d;
                    }
                }
            }
        }
    }

    return .{ .delta = cur_delta, .seam_fallback = false };
}


pub noinline fn avx2_adler32(data_ptr: [*]const u8, data_len: usize) u32 {
    const base_mod: u32 = 65521;
    const nmax: usize = 5552;

    var s1: u32 = 1;
    var s2: u32 = 0;
    var pos: usize = 0;

    const w_lo: @Vector(16, u16) = .{ 32, 31, 30, 29, 28, 27, 26, 25, 24, 23, 22, 21, 20, 19, 18, 17 };
    const w_hi: @Vector(16, u16) = .{ 16, 15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1 };
    const idx_lo8 = [8]i32{ 0, 1, 2, 3, 4, 5, 6, 7 };
    const idx_hi8 = [8]i32{ 8, 9, 10, 11, 12, 13, 14, 15 };

    while (pos < data_len) {
        const chunk_len: usize = @min(data_len - pos, nmax);
        const chunk = data_ptr + pos;
        var i: usize = 0;

        if (chunk_len >= 32) {
            var v_s1: @Vector(8, u32) = .{ s1, 0, 0, 0, 0, 0, 0, 0 };
            var v_s2_ps: @Vector(8, u32) = @splat(0);
            var v_wsum: @Vector(8, u32) = @splat(0);

            while (i + 32 <= chunk_len) : (i += 32) {
                v_s2_ps += v_s1;

                const raw_lo: @Vector(16, u8) = chunk[i..][0..16].*;
                const raw_hi: @Vector(16, u8) = chunk[i + 16 ..][0..16].*;
                const lo16: @Vector(16, u16) = @intCast(raw_lo);
                const hi16: @Vector(16, u16) = @intCast(raw_hi);

                const sum16: @Vector(16, u16) = lo16 + hi16;
                const sum_a: @Vector(8, u32) = @intCast(@shuffle(u16, sum16, undefined, idx_lo8));
                const sum_b: @Vector(8, u32) = @intCast(@shuffle(u16, sum16, undefined, idx_hi8));
                v_s1 += sum_a + sum_b;

                const prod16: @Vector(16, u16) = lo16 * w_lo + hi16 * w_hi;
                const prod_a: @Vector(8, u32) = @intCast(@shuffle(u16, prod16, undefined, idx_lo8));
                const prod_b: @Vector(8, u32) = @intCast(@shuffle(u16, prod16, undefined, idx_hi8));
                v_wsum += prod_a + prod_b;
            }

            s1 = @reduce(.Add, v_s1);
            const s2_acc: u64 = @as(u64, s2) + (@as(u64, @reduce(.Add, v_s2_ps)) << 5) + @as(u64, @reduce(.Add, v_wsum));
            s2 = @intCast(s2_acc % base_mod);
        }

        while (i < chunk_len) : (i += 1) {
            s1 += chunk[i];
            s2 += s1;
        }

        s1 %= base_mod;
        s2 %= base_mod;
        pos += chunk_len;
    }

    return (s2 << 16) | s1;
}

test "avx2_adler32 bit-exact parity across 0..200000, NMAX=5552 boundaries, and 0xFF overflow stress" {
    const gpa = std.testing.allocator;
    const max_len: usize = 200_000;
    const pattern_buf = try gpa.alloc(u8, max_len);
    defer gpa.free(pattern_buf);
    const ff_buf = try gpa.alloc(u8, max_len);
    defer gpa.free(ff_buf);
    @memset(ff_buf, 0xFF);

    var prng: u64 = 0xD1B5_4A32_D192_ED03;
    for (pattern_buf, 0..) |*b, idx| {
        prng ^= prng << 13;
        prng ^= prng >> 7;
        prng ^= prng << 17;
        b.* = @truncate(prng +% idx);
    }

    for (0..258) |sz| {
        try std.testing.expectEqual(std.hash.Adler32.hash(pattern_buf[0..sz]), avx2_adler32(pattern_buf.ptr, sz));
        try std.testing.expectEqual(std.hash.Adler32.hash(ff_buf[0..sz]), avx2_adler32(ff_buf.ptr, sz));
    }

    const anchors = [_]usize{ 5536, 5552, 11072, 11104, 16656, 32768, 65535, 65536, 131072 };
    for (anchors) |center| {
        const lo = center - 18;
        const hi = center + 18;
        var sz = lo;
        while (sz <= hi) : (sz += 1) {
            try std.testing.expectEqual(std.hash.Adler32.hash(pattern_buf[0..sz]), avx2_adler32(pattern_buf.ptr, sz));
            try std.testing.expectEqual(std.hash.Adler32.hash(ff_buf[0..sz]), avx2_adler32(ff_buf.ptr, sz));
        }
    }

    var step_sz: usize = 259;
    while (step_sz <= max_len) : (step_sz += 733) {
        try std.testing.expectEqual(std.hash.Adler32.hash(pattern_buf[0..step_sz]), avx2_adler32(pattern_buf.ptr, step_sz));
    }
    try std.testing.expectEqual(std.hash.Adler32.hash(pattern_buf[0..max_len]), avx2_adler32(pattern_buf.ptr, max_len));
    try std.testing.expectEqual(std.hash.Adler32.hash(ff_buf[0..max_len]), avx2_adler32(ff_buf.ptr, max_len));
}

test "avx2_kernels target enables avx2 only on x86_64" {
    if (builtin.cpu.arch == .x86_64) {
        try std.testing.expect(compiledWithAvx2Target());
    } else {
        try std.testing.expect(!compiledWithAvx2Target());
    }
}

test {
    _ = chunkrender;
    _ = culling;
    _ = batch;
    _ = shader;
    _ = mesher_v4;
    _ = occlusion_v4;
}
