const std = @import("std");
const abi = @import("abi");

pub const RAY_COUNT: u32 = 1352;
pub const FLAG_HAS_RESISTANCE: u8 = 1;
pub const FLAG_DESTRUCTIBLE: u8 = 2;
pub const FLAG_IN_BOUNDS: u8 = 4;

pub const FAULT_NONE: u32 = 0;
pub const FAULT_ZERO_ATTENUATION: u32 = 1;

pub const ExplosionConfig = extern struct {
    center_x: f64,
    center_y: f64,
    center_z: f64,
    origin_x: i32,
    origin_y: i32,
    origin_z: i32,
    size_x: u32,
    size_y: u32,
    size_z: u32,
    fault_mode: u32,
    reserved: u32,

    comptime {
        if (@sizeOf(ExplosionConfig) != 56) @compileError("ExplosionConfig size mismatch");
        if (@alignOf(ExplosionConfig) != 8) @compileError("ExplosionConfig align mismatch");
        if (@offsetOf(ExplosionConfig, "center_x") != 0) @compileError("center_x offset");
        if (@offsetOf(ExplosionConfig, "center_y") != 8) @compileError("center_y offset");
        if (@offsetOf(ExplosionConfig, "center_z") != 16) @compileError("center_z offset");
        if (@offsetOf(ExplosionConfig, "origin_x") != 24) @compileError("origin_x offset");
        if (@offsetOf(ExplosionConfig, "origin_y") != 28) @compileError("origin_y offset");
        if (@offsetOf(ExplosionConfig, "origin_z") != 32) @compileError("origin_z offset");
        if (@offsetOf(ExplosionConfig, "size_x") != 36) @compileError("size_x offset");
        if (@offsetOf(ExplosionConfig, "size_y") != 40) @compileError("size_y offset");
        if (@offsetOf(ExplosionConfig, "size_z") != 44) @compileError("size_z offset");
        if (@offsetOf(ExplosionConfig, "fault_mode") != 48) @compileError("fault_mode offset");
        if (@offsetOf(ExplosionConfig, "reserved") != 52) @compileError("reserved offset");
    }
};

pub const ExplosionStats = extern struct {
    batches_executed: u64,
    rays_traced: u64,
    steps_taken: u64,
    blocks_hit: u64,

    comptime {
        if (@sizeOf(ExplosionStats) != 32) @compileError("ExplosionStats size mismatch");
        if (@alignOf(ExplosionStats) != 8) @compileError("ExplosionStats align mismatch");
        if (@offsetOf(ExplosionStats, "batches_executed") != 0) @compileError("batches_executed offset");
        if (@offsetOf(ExplosionStats, "rays_traced") != 8) @compileError("rays_traced offset");
        if (@offsetOf(ExplosionStats, "steps_taken") != 16) @compileError("steps_taken offset");
        if (@offsetOf(ExplosionStats, "blocks_hit") != 24) @compileError("blocks_hit offset");
    }
};

pub fn raycastBatch(
    cfg: *const ExplosionConfig,
    ray_strengths_f32_bits: [*]const u32,
    ray_count: u32,
    grid_resistance_f32_bits: [*]const u32,
    grid_flags: [*]const u8,
    grid_len: u32,
    out_hit_indices: [*]u32,
    out_cap: u32,
    out_hit_count: *u32,
    out_seen_bitset: [*]u8,
    seen_bitset_len: u32,
    out_stats: ?*ExplosionStats,
) i32 {
    if (ray_count != RAY_COUNT) return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (cfg.size_x == 0 or cfg.size_y == 0 or cfg.size_z == 0) return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (cfg.fault_mode > FAULT_ZERO_ATTENUATION) return @intFromEnum(abi.ErrorCode.invalid_arg);

    const sx_u64: u64 = cfg.size_x;
    const sy_u64: u64 = cfg.size_y;
    const sz_u64: u64 = cfg.size_z;
    const expected_u64: u64 = sx_u64 *% sy_u64 *% sz_u64;
    if (sy_u64 != 0 and sx_u64 > std.math.maxInt(u32) / sy_u64) return @intFromEnum(abi.ErrorCode.invalid_arg);
    const sxy_u64: u64 = sx_u64 * sy_u64;
    if (sz_u64 != 0 and sxy_u64 > std.math.maxInt(u32) / sz_u64) return @intFromEnum(abi.ErrorCode.invalid_arg);
    const expected_len: u32 = @intCast(expected_u64);
    if (grid_len < expected_len) return @intFromEnum(abi.ErrorCode.invalid_arg);

    const needed_bitset_len: u32 = (expected_len + 7) >> 3;
    if (seen_bitset_len < needed_bitset_len) return @intFromEnum(abi.ErrorCode.buffer_too_small);

    @memset(out_seen_bitset[0..needed_bitset_len], 0);

    const step_f32: f32 = 0.3;
    const step_scale: f64 = @floatCast(step_f32);
    const decay_f32: f32 = 0.22500001;
    const stride_y: u32 = cfg.size_z * cfg.size_x;
    const stride_z: u32 = cfg.size_x;
    const zero_atten: bool = cfg.fault_mode == FAULT_ZERO_ATTENUATION;

    var hit_count: u32 = 0;
    var rays_traced: u64 = 0;
    var steps_taken: u64 = 0;
    var ray_idx: u32 = 0;

    var j: u32 = 0;
    while (j < 16) : (j += 1) {
        var k: u32 = 0;
        while (k < 16) : (k += 1) {
            var l: u32 = 0;
            while (l < 16) : (l += 1) {
                if (j != 0 and j != 15 and k != 0 and k != 15 and l != 0 and l != 15) continue;

                var d: f64 = @floatCast(@as(f32, @floatFromInt(j)) / 15.0 * 2.0 - 1.0);
                var e: f64 = @floatCast(@as(f32, @floatFromInt(k)) / 15.0 * 2.0 - 1.0);
                var f: f64 = @floatCast(@as(f32, @floatFromInt(l)) / 15.0 * 2.0 - 1.0);
                const len: f64 = @sqrt(d * d + e * e + f * f);
                d /= len;
                e /= len;
                f /= len;

                const dx: f64 = d * step_scale;
                const dy: f64 = e * step_scale;
                const dz: f64 = f * step_scale;

                var strength: f32 = @bitCast(ray_strengths_f32_bits[ray_idx]);
                ray_idx += 1;
                rays_traced += 1;

                var x: f64 = cfg.center_x;
                var y: f64 = cfg.center_y;
                var z: f64 = cfg.center_z;

                while (strength > 0.0) {
                    const bx: i32 = @intFromFloat(@floor(x));
                    const by: i32 = @intFromFloat(@floor(y));
                    const bz: i32 = @intFromFloat(@floor(z));

                    const rx_i64: i64 = @as(i64, bx) - @as(i64, cfg.origin_x);
                    const ry_i64: i64 = @as(i64, by) - @as(i64, cfg.origin_y);
                    const rz_i64: i64 = @as(i64, bz) - @as(i64, cfg.origin_z);
                    if (rx_i64 < 0 or ry_i64 < 0 or rz_i64 < 0 or
                        rx_i64 >= @as(i64, cfg.size_x) or
                        ry_i64 >= @as(i64, cfg.size_y) or
                        rz_i64 >= @as(i64, cfg.size_z))
                    {
                        return @intFromEnum(abi.ErrorCode.fallback_required);
                    }

                    const rx: u32 = @intCast(rx_i64);
                    const ry: u32 = @intCast(ry_i64);
                    const rz: u32 = @intCast(rz_i64);
                    const idx: u32 = ry * stride_y + rz * stride_z + rx;
                    const flags: u8 = grid_flags[idx];
                    steps_taken += 1;

                    if ((flags & FLAG_IN_BOUNDS) == 0) break;

                    if (!zero_atten and (flags & FLAG_HAS_RESISTANCE) != 0) {
                        const res: f32 = @bitCast(grid_resistance_f32_bits[idx]);
                        strength -= (res + step_f32) * step_f32;
                    }

                    if (strength > 0.0 and (flags & FLAG_DESTRUCTIBLE) != 0) {
                        const byte_idx: u32 = idx >> 3;
                        const bit_mask: u8 = @as(u8, 1) << @intCast(idx & 7);
                        if ((out_seen_bitset[byte_idx] & bit_mask) == 0) {
                            out_seen_bitset[byte_idx] |= bit_mask;
                            if (hit_count >= out_cap) {
                                return @intFromEnum(abi.ErrorCode.buffer_too_small);
                            }
                            out_hit_indices[hit_count] = idx;
                            hit_count += 1;
                        }
                    }

                    x += dx;
                    y += dy;
                    z += dz;
                    strength -= decay_f32;
                }
            }
        }
    }

    out_hit_count.* = hit_count;
    if (out_stats) |st| {
        st.batches_executed = 1;
        st.rays_traced = rays_traced;
        st.steps_taken = steps_taken;
        st.blocks_hit = hit_count;
    }
    return @intFromEnum(abi.ErrorCode.ok);
}

test "explosion raycast traces 1352 rays and blocks behind obsidian" {
    const dim: u32 = 25;
    const total: usize = dim * dim * dim;
    const allocator = std.testing.allocator;

    const resistance = try allocator.alloc(u32, total);
    defer allocator.free(resistance);
    const flags = try allocator.alloc(u8, total);
    defer allocator.free(flags);
    const out_hits = try allocator.alloc(u32, total);
    defer allocator.free(out_hits);
    const seen = try allocator.alloc(u8, (total + 7) / 8);
    defer allocator.free(seen);

    @memset(resistance, @as(u32, @bitCast(@as(f32, 0.0))));
    @memset(flags, FLAG_IN_BOUNDS | FLAG_DESTRUCTIBLE);

    var y: u32 = 0;
    while (y < dim) : (y += 1) {
        var z: u32 = 0;
        while (z < dim) : (z += 1) {
            const idx: usize = y * dim * dim + z * dim + 14;
            resistance[idx] = @bitCast(@as(f32, 1200.0));
            flags[idx] = FLAG_IN_BOUNDS | FLAG_HAS_RESISTANCE | FLAG_DESTRUCTIBLE;
        }
    }

    var strengths: [RAY_COUNT]u32 = undefined;
    var i: usize = 0;
    while (i < RAY_COUNT) : (i += 1) {
        const s: f32 = 4.0 * (0.7 + @as(f32, @floatFromInt(i % 100)) / 100.0 * 0.6);
        strengths[i] = @bitCast(s);
    }

    const cfg: ExplosionConfig = .{
        .center_x = 12.5,
        .center_y = 12.5,
        .center_z = 12.5,
        .origin_x = 0,
        .origin_y = 0,
        .origin_z = 0,
        .size_x = dim,
        .size_y = dim,
        .size_z = dim,
        .fault_mode = FAULT_NONE,
        .reserved = 0,
    };

    var hit_count: u32 = 0;
    var stats: ExplosionStats = std.mem.zeroes(ExplosionStats);
    const rc = raycastBatch(
        &cfg,
        &strengths,
        RAY_COUNT,
        resistance.ptr,
        flags.ptr,
        @intCast(total),
        out_hits.ptr,
        @intCast(total),
        &hit_count,
        seen.ptr,
        @intCast(seen.len),
        &stats,
    );
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), rc);
    try std.testing.expectEqual(@as(u64, RAY_COUNT), stats.rays_traced);
    try std.testing.expect(hit_count > 0);
    for (out_hits[0..hit_count]) |idx| {
        const x_coord = idx % dim;
        try std.testing.expect(x_coord < 14);
    }

    var fault_hits: u32 = 0;
    var fault_cfg = cfg;
    fault_cfg.fault_mode = FAULT_ZERO_ATTENUATION;
    const fault_rc = raycastBatch(
        &fault_cfg,
        &strengths,
        RAY_COUNT,
        resistance.ptr,
        flags.ptr,
        @intCast(total),
        out_hits.ptr,
        @intCast(total),
        &fault_hits,
        seen.ptr,
        @intCast(seen.len),
        null,
    );
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), fault_rc);
    try std.testing.expect(fault_hits > hit_count);
}
