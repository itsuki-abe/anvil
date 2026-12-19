const abi = @import("abi");
const raycast = @import("raycast.zig");

pub const ExplosionConfig = raycast.ExplosionConfig;
pub const ExplosionStats = raycast.ExplosionStats;

pub export fn anvil_explosion_raycast_batch_v4(
    cfg: ?*const ExplosionConfig,
    ray_strengths_f32_bits: ?[*]const u32,
    ray_count: u32,
    grid_resistance_f32_bits: ?[*]const u32,
    grid_flags: ?[*]const u8,
    grid_len: u32,
    out_hit_indices: ?[*]u32,
    out_cap: u32,
    out_hit_count: ?*u32,
    out_seen_bitset: ?[*]u8,
    seen_bitset_len: u32,
    out_stats: ?*ExplosionStats,
) callconv(.c) i32 {
    const c = cfg orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const strengths = ray_strengths_f32_bits orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const res = grid_resistance_f32_bits orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const flags = grid_flags orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const hits = out_hit_indices orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const hit_count = out_hit_count orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const seen = out_seen_bitset orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    return raycast.raycastBatch(
        c,
        strengths,
        ray_count,
        res,
        flags,
        grid_len,
        hits,
        out_cap,
        hit_count,
        seen,
        seen_bitset_len,
        out_stats,
    );
}

test "explosion export rejects null pointers" {
    try @import("std").testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil_explosion_raycast_batch_v4(null, null, 0, null, null, 0, null, 0, null, null, 0, null),
    );
}
