const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");
const avx2_kernels = @import("avx2_kernels");
const cpu_features = @import("../spatial/phase1b_exports.zig").cpu_features;
const vg = @import("visgraph.zig");

pub const SORT_FLAG_USE_FMA: u32 = 1;

pub const QuadSortMode = enum(u32) {
    distance_sq = 0,
    orthographic_z = 1,

    pub fn fromRaw(raw: u32) ?QuadSortMode {
        return switch (raw) {
            0 => .distance_sq,
            1 => .orthographic_z,
            else => null,
        };
    }
};

pub const QuadSortConfig = extern struct {
    quad_count: u32,
    sort_mode: u32,
    origin_x_bits: u32,
    origin_y_bits: u32,
    origin_z_bits: u32,
    index_bytes: u32,
    fault_mode: u32,
    flags: u32,
};

const UNPACK_POS_LUT: [256]f32 = blk: {
    @setFloatMode(.strict);
    var lut: [256]f32 = undefined;
    for (0..256) |b| {
        const shifted: i32 = @as(i32, @intCast(b)) - 7;
        lut[b] = @as(f32, @floatFromInt(shifted)) / 15.0;
    }
    break :blk lut;
};

pub fn decodePulledQuadCentroids(
    section_buf: []const u8,
    quad_count: u32,
    face_stride_bytes: u32,
    baked_quad_stride_bytes: u32,
    out_centroids_f32_bits: []u32,
) abi.ErrorCode {
    @setFloatMode(.strict);
    if (quad_count == 0) {
        return .ok;
    }
    if (face_stride_bytes < 24) {
        return .fallback_required;
    }
    if (baked_quad_stride_bytes < 48 or (baked_quad_stride_bytes & 3) != 0) {
        return .invalid_arg;
    }

    const baked_base_u64: u64 = @as(u64, quad_count) * @as(u64, face_stride_bytes);
    if (baked_base_u64 > section_buf.len) {
        return .buffer_too_small;
    }
    const baked_base: usize = @intCast(baked_base_u64);
    const v2_rel_offset: usize = @as(usize, (baked_quad_stride_bytes / 4) * 2);

    var q: usize = 0;
    const count: usize = quad_count;
    const f_stride: usize = face_stride_bytes;
    const b_stride_u64: u64 = baked_quad_stride_bytes;

    while (q < count) : (q += 1) {
        const face_off = q * f_stride;
        const packed_pos = std.mem.readInt(u32, section_buf[face_off..][0..4], .little);
        const baked_idx_signed = std.mem.readInt(i32, section_buf[face_off + 20 ..][0..4], .little);
        if (baked_idx_signed < 0) {
            return .invalid_arg;
        }

        const baked_off_u64 = baked_base_u64 + @as(u64, @intCast(baked_idx_signed)) * b_stride_u64;
        const v2_end_u64 = baked_off_u64 + @as(u64, v2_rel_offset) + 12;
        if (v2_end_u64 > section_buf.len) {
            return .buffer_too_small;
        }

        const v0_off: usize = baked_base + @as(usize, @intCast(baked_idx_signed)) * @as(usize, baked_quad_stride_bytes);
        const v2_off: usize = v0_off + v2_rel_offset;

        const ox: f32 = UNPACK_POS_LUT[@as(u8, @truncate(packed_pos))];
        const oy: f32 = UNPACK_POS_LUT[@as(u8, @truncate(packed_pos >> 8))];
        const oz: f32 = UNPACK_POS_LUT[@as(u8, @truncate(packed_pos >> 16))];

        const v0x: f32 = @bitCast(std.mem.readInt(u32, section_buf[v0_off + 0 ..][0..4], .little));
        const v0y: f32 = @bitCast(std.mem.readInt(u32, section_buf[v0_off + 4 ..][0..4], .little));
        const v0z: f32 = @bitCast(std.mem.readInt(u32, section_buf[v0_off + 8 ..][0..4], .little));

        const v2x: f32 = @bitCast(std.mem.readInt(u32, section_buf[v2_off + 0 ..][0..4], .little));
        const v2y: f32 = @bitCast(std.mem.readInt(u32, section_buf[v2_off + 4 ..][0..4], .little));
        const v2z: f32 = @bitCast(std.mem.readInt(u32, section_buf[v2_off + 8 ..][0..4], .little));

        const cx: f32 = ((v0x + ox) + (v2x + ox)) / 2.0;
        const cy: f32 = ((v0y + oy) + (v2y + oy)) / 2.0;
        const cz: f32 = ((v0z + oz) + (v2z + oz)) / 2.0;

        const out_base = q * 3;
        out_centroids_f32_bits[out_base + 0] = @bitCast(cx);
        out_centroids_f32_bits[out_base + 1] = @bitCast(cy);
        out_centroids_f32_bits[out_base + 2] = @bitCast(cz);
    }

    return .ok;
}

pub inline fn f32BitsToSortRankScalar(raw_bits: u32, invert_order: bool) u32 {
    const abs_bits = raw_bits & 0x7FFF_FFFF;
    const canon: u32 = if (abs_bits > 0x7F80_0000) 0x7FC0_0000 else raw_bits;
    const asc_rank: u32 = if ((canon & 0x8000_0000) != 0) ~canon else (canon | 0x8000_0000);
    return if (invert_order) asc_rank else ~asc_rank;
}

fn computeKeysPortableFrom(
    centroids_f32_bits: []const u32,
    start_index: u32,
    quad_count: u32,
    mode: QuadSortMode,
    origin_x_bits: u32,
    origin_y_bits: u32,
    origin_z_bits: u32,
    invert_order: bool,
    use_fma: bool,
    out_keys: []u64,
) void {
    @setFloatMode(.strict);
    const ox: f32 = @bitCast(origin_x_bits);
    const oy: f32 = @bitCast(origin_y_bits);
    const oz: f32 = @bitCast(origin_z_bits);

    const Vec4f = @Vector(4, f32);
    const Vec4u = @Vector(4, u32);
    const ox_v: Vec4f = @splat(ox);
    const oy_v: Vec4f = @splat(oy);
    const oz_v: Vec4f = @splat(oz);
    const abs_mask: Vec4u = @splat(0x7FFF_FFFF);
    const inf_bits: Vec4u = @splat(0x7F80_0000);
    const canon_nan: Vec4u = @splat(0x7FC0_0000);
    const sign_bit: Vec4u = @splat(0x8000_0000);
    const zero_u: Vec4u = @splat(0);

    var i: u32 = start_index;
    while (i + 4 <= quad_count) : (i += 4) {
        const base: usize = @as(usize, i) * 3;
        const c = centroids_f32_bits[base..][0..12];
        const dist_bits: Vec4u = switch (mode) {
            .orthographic_z => blk: {
                const cz_u: Vec4u = .{ c[2], c[5], c[8], c[11] };
                break :blk cz_u ^ sign_bit;
            },
            .distance_sq => blk: {
                const cx: Vec4f = .{ @bitCast(c[0]), @bitCast(c[3]), @bitCast(c[6]), @bitCast(c[9]) };
                const cy: Vec4f = .{ @bitCast(c[1]), @bitCast(c[4]), @bitCast(c[7]), @bitCast(c[10]) };
                const cz: Vec4f = .{ @bitCast(c[2]), @bitCast(c[5]), @bitCast(c[8]), @bitCast(c[11]) };
                const dx = ox_v - cx;
                const dy = oy_v - cy;
                const dz = oz_v - cz;
                const dist_sq: Vec4f = if (use_fma)
                    @mulAdd(Vec4f, dx, dx, @mulAdd(Vec4f, dy, dy, dz * dz))
                else
                    (dx * dx) + ((dy * dy) + (dz * dz));
                break :blk @bitCast(dist_sq);
            },
        };

        const is_nan = (dist_bits & abs_mask) > inf_bits;
        const canon = @select(u32, is_nan, canon_nan, dist_bits);
        const is_neg = (canon & sign_bit) != zero_u;
        const asc_rank = @select(u32, is_neg, ~canon, canon | sign_bit);
        const sort_rank = if (invert_order) asc_rank else ~asc_rank;

        inline for (0..4) |lane| {
            const q: u64 = @as(u64, i) + @as(u64, lane);
            out_keys[@as(usize, i) + lane] = (@as(u64, sort_rank[lane]) << 32) | q;
        }
    }

    while (i < quad_count) : (i += 1) {
        const base: usize = @as(usize, i) * 3;
        const dist_bits: u32 = switch (mode) {
            .orthographic_z => centroids_f32_bits[base + 2] ^ 0x8000_0000,
            .distance_sq => blk: {
                const cx: f32 = @bitCast(centroids_f32_bits[base + 0]);
                const cy: f32 = @bitCast(centroids_f32_bits[base + 1]);
                const cz: f32 = @bitCast(centroids_f32_bits[base + 2]);
                const dx = ox - cx;
                const dy = oy - cy;
                const dz = oz - cz;
                const dist_sq: f32 = if (use_fma)
                    @mulAdd(f32, dx, dx, @mulAdd(f32, dy, dy, dz * dz))
                else
                    (dx * dx) + ((dy * dy) + (dz * dz));
                break :blk @bitCast(dist_sq);
            },
        };
        const rank = f32BitsToSortRankScalar(dist_bits, invert_order);
        out_keys[i] = (@as(u64, rank) << 32) | @as(u64, i);
    }
}

fn insertionSortU64(keys: []u64) void {
    var i: usize = 1;
    while (i < keys.len) : (i += 1) {
        const key = keys[i];
        var j = i;
        while (j > 0 and keys[j - 1] > key) : (j -= 1) {
            keys[j] = keys[j - 1];
        }
        keys[j] = key;
    }
}

fn radixSortUpper32(scratch: []u64, count: usize) []const u64 {
    var hist: [4][256]u32 = std.mem.zeroes([4][256]u32);
    const first = scratch[0..count];
    const second = scratch[count .. count * 2];

    for (first) |k| {
        const hi: u32 = @truncate(k >> 32);
        hist[0][@as(u8, @truncate(hi))] += 1;
        hist[1][@as(u8, @truncate(hi >> 8))] += 1;
        hist[2][@as(u8, @truncate(hi >> 16))] += 1;
        hist[3][@as(u8, @truncate(hi >> 24))] += 1;
    }

    const total_u32: u32 = @intCast(count);
    var in_first = true;

    inline for (0..4) |pass| {
        const shift: u6 = @intCast(32 + pass * 8);
        var trivial = false;
        var offsets: [256]u32 = undefined;
        var sum: u32 = 0;
        for (0..256) |b| {
            const c = hist[pass][b];
            if (c == total_u32) {
                trivial = true;
                break;
            }
            offsets[b] = sum;
            sum += c;
        }
        if (!trivial) {
            const src = if (in_first) first else second;
            const dst = if (in_first) second else first;
            for (src) |k| {
                const bucket: u8 = @truncate(k >> shift);
                const pos = offsets[bucket];
                offsets[bucket] = pos + 1;
                dst[pos] = k;
            }
            in_first = !in_first;
        }
    }

    return if (in_first) first else second;
}

pub fn sortTranslucentQuads(
    centroids_f32_bits: []const u32,
    cfg: QuadSortConfig,
    scratch_keys: []u64,
    out_index_bytes: []u8,
    out_stats: ?*vg.ChunkRenderStats,
) abi.ErrorCode {
    const mode = QuadSortMode.fromRaw(cfg.sort_mode) orelse return .invalid_arg;
    const fault = vg.ChunkRenderFaultMode.fromRaw(cfg.fault_mode) orelse return .invalid_arg;
    if (cfg.index_bytes != 2 and cfg.index_bytes != 4) {
        return .invalid_arg;
    }

    const count: usize = cfg.quad_count;
    if (count == 0) {
        if (out_stats) |st| {
            st.* = .{
                .visgraphs_resolved = 0,
                .bfs_voxels_visited = 0,
                .sort_batches_executed = 1,
                .quads_sorted = 0,
            };
        }
        return .ok;
    }

    if (@as(u64, cfg.quad_count) * 2 > scratch_keys.len) {
        return .buffer_too_small;
    }
    const req_out_bytes: u64 = @as(u64, cfg.quad_count) * 6 * @as(u64, cfg.index_bytes);
    if (req_out_bytes > out_index_bytes.len) {
        return .buffer_too_small;
    }

    const invert_order = (fault == .invert_sort_order);
    const use_fma = (cfg.flags & SORT_FLAG_USE_FMA) != 0;

    var start_idx: u32 = 0;
    if (builtin.cpu.arch == .x86_64 and cpu_features.activeSimdLevel() == .avx2) {
        start_idx = avx2_kernels.chunkrender.computeQuadSortKeysAvx2(
            centroids_f32_bits.ptr,
            cfg.quad_count,
            mode == .orthographic_z,
            cfg.origin_x_bits,
            cfg.origin_y_bits,
            cfg.origin_z_bits,
            invert_order,
            use_fma,
            scratch_keys.ptr,
        );
    }

    if (start_idx < cfg.quad_count) {
        computeKeysPortableFrom(
            centroids_f32_bits,
            start_idx,
            cfg.quad_count,
            mode,
            cfg.origin_x_bits,
            cfg.origin_y_bits,
            cfg.origin_z_bits,
            invert_order,
            use_fma,
            scratch_keys[0..count],
        );
    }

    const sorted: []const u64 = if (count <= 64) blk: {
        insertionSortU64(scratch_keys[0..count]);
        break :blk scratch_keys[0..count];
    } else radixSortUpper32(scratch_keys, count);

    if (cfg.index_bytes == 2) {
        for (sorted, 0..) |key, pos| {
            const q: u32 = @truncate(key);
            const b: u16 = @truncate(q *% 4);
            const off = pos * 12;
            std.mem.writeInt(u16, out_index_bytes[off + 0 ..][0..2], b, .little);
            std.mem.writeInt(u16, out_index_bytes[off + 2 ..][0..2], b +% 1, .little);
            std.mem.writeInt(u16, out_index_bytes[off + 4 ..][0..2], b +% 2, .little);
            std.mem.writeInt(u16, out_index_bytes[off + 6 ..][0..2], b +% 2, .little);
            std.mem.writeInt(u16, out_index_bytes[off + 8 ..][0..2], b +% 3, .little);
            std.mem.writeInt(u16, out_index_bytes[off + 10 ..][0..2], b, .little);
        }
    } else {
        for (sorted, 0..) |key, pos| {
            const q: u32 = @truncate(key);
            const b: u32 = q *% 4;
            const off = pos * 24;
            std.mem.writeInt(u32, out_index_bytes[off + 0 ..][0..4], b, .little);
            std.mem.writeInt(u32, out_index_bytes[off + 4 ..][0..4], b +% 1, .little);
            std.mem.writeInt(u32, out_index_bytes[off + 8 ..][0..4], b +% 2, .little);
            std.mem.writeInt(u32, out_index_bytes[off + 12 ..][0..4], b +% 2, .little);
            std.mem.writeInt(u32, out_index_bytes[off + 16 ..][0..4], b +% 3, .little);
            std.mem.writeInt(u32, out_index_bytes[off + 20 ..][0..4], b, .little);
        }
    }

    if (out_stats) |st| {
        st.* = .{
            .visgraphs_resolved = 0,
            .bfs_voxels_visited = 0,
            .sort_batches_executed = 1,
            .quads_sorted = count,
        };
    }
    return .ok;
}

test "large radix sort (>64 quads) matches baseline vs AVX2 with u32 indices and exact ties" {
    defer _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));

    const n: usize = 259;
    var centroids: [n * 3]u32 = undefined;
    var lcg: u64 = 0x2604_BEEF_1234_5678;
    for (0..n) |q| {
        if (q % 11 == 0 and q > 0) {
            centroids[q * 3 + 0] = centroids[(q - 1) * 3 + 0];
            centroids[q * 3 + 1] = centroids[(q - 1) * 3 + 1];
            centroids[q * 3 + 2] = centroids[(q - 1) * 3 + 2];
        } else {
            lcg = lcg *% 6364136223846793005 +% 1442695040888963407;
            const fx: f32 = @as(f32, @floatFromInt(@as(i32, @intCast((lcg >> 33) % 2000)) - 1000)) * 0.015625;
            lcg = lcg *% 6364136223846793005 +% 1442695040888963407;
            const fy: f32 = @as(f32, @floatFromInt(@as(i32, @intCast((lcg >> 33) % 2000)) - 1000)) * 0.015625;
            lcg = lcg *% 6364136223846793005 +% 1442695040888963407;
            const fz: f32 = @as(f32, @floatFromInt(@as(i32, @intCast((lcg >> 33) % 2000)) - 1000)) * 0.015625;
            centroids[q * 3 + 0] = @bitCast(fx);
            centroids[q * 3 + 1] = @bitCast(fy);
            centroids[q * 3 + 2] = @bitCast(fz);
        }
    }

    const cfg: QuadSortConfig = .{
        .quad_count = n,
        .sort_mode = @intFromEnum(QuadSortMode.distance_sq),
        .origin_x_bits = @bitCast(@as(f32, 3.25)),
        .origin_y_bits = @bitCast(@as(f32, -7.5)),
        .origin_z_bits = @bitCast(@as(f32, 11.125)),
        .index_bytes = 4,
        .fault_mode = 0,
        .flags = 0,
    };

    var scratch_base: [n * 2]u64 = undefined;
    var out_base: [n * 6 * 4]u8 = undefined;
    var stats_base: vg.ChunkRenderStats = undefined;

    try std.testing.expect(cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_baseline)));
    try std.testing.expectEqual(
        abi.ErrorCode.ok,
        sortTranslucentQuads(&centroids, cfg, &scratch_base, &out_base, &stats_base),
    );
    try std.testing.expectEqual(@as(u64, 1), stats_base.sort_batches_executed);
    try std.testing.expectEqual(@as(u64, n), stats_base.quads_sorted);

    if (builtin.cpu.arch == .x86_64 and cpu_features.hardwareSimdLevel() == .avx2) {
        var scratch_avx2: [n * 2]u64 = undefined;
        var out_avx2: [n * 6 * 4]u8 = undefined;
        try std.testing.expect(cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_avx2)));
        try std.testing.expectEqual(
            abi.ErrorCode.ok,
            sortTranslucentQuads(&centroids, cfg, &scratch_avx2, &out_avx2, null),
        );
        try std.testing.expectEqualSlices(u8, &out_base, &out_avx2);
    }
}
