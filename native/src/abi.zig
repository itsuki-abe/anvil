const std = @import("std");

pub const ANVIL_ABI_VERSION: u32 = 1;

pub const ErrorCode = enum(i32) {
    ok = 0,
    invalid_arg = 1,
    abi_mismatch = 2,
    out_of_memory = 3,
    buffer_too_small = 4,
    fallback_required = 5,
    internal = 6,
};

pub const FaultMode = enum(u32) {
    none = 0,
    inclusive_max_x = 1,
    reverse_section_order = 2,
    skip_scalar_tail = 3,

    pub fn fromRaw(raw: u32) ?FaultMode {
        return switch (raw) {
            0 => .none,
            1 => .inclusive_max_x,
            2 => .reverse_section_order,
            3 => .skip_scalar_tail,
            else => null,
        };
    }
};

pub const EngineConfig = extern struct {
    abi_version: u32,
    flags: u32,
    mem_budget_bytes: u64,
};

pub const WorldConfig = extern struct {
    initial_entity_cap: u32,
    initial_section_cap: u32,
};

pub const ControlHeader = extern struct {
    dirty_flag: u32,
    fault_mode: u32,
    write_sequence: u64,
    reserved: [6]u64,
};

pub const SoaView = extern struct {
    control: ?*ControlHeader,
    dirty_words: ?[*]u64,
    min_x: ?[*]const f64,
    min_y: ?[*]const f64,
    min_z: ?[*]const f64,
    max_x: ?[*]const f64,
    max_y: ?[*]const f64,
    max_z: ?[*]const f64,
    type_mask: ?[*]const u64,
    capacity: u32,
    dirty_words_len: u32,
};

pub const Aabb = extern struct {
    min_x: f64,
    min_y: f64,
    min_z: f64,
    max_x: f64,
    max_y: f64,
    max_z: f64,
};

pub const QueryStats = extern struct {
    queries_executed: u64,
    dirty_slots_flushed: u64,
    sections_visited: u64,
    simd_vectors_evaluated: u64,
    entities_tested: u64,
    intersections_emitted: u64,
};

comptime {
    std.debug.assert(@sizeOf(EngineConfig) == 16);
    std.debug.assert(@alignOf(EngineConfig) == 8);
    std.debug.assert(@offsetOf(EngineConfig, "abi_version") == 0);
    std.debug.assert(@offsetOf(EngineConfig, "flags") == 4);
    std.debug.assert(@offsetOf(EngineConfig, "mem_budget_bytes") == 8);

    std.debug.assert(@sizeOf(WorldConfig) == 8);
    std.debug.assert(@alignOf(WorldConfig) == 4);
    std.debug.assert(@offsetOf(WorldConfig, "initial_entity_cap") == 0);
    std.debug.assert(@offsetOf(WorldConfig, "initial_section_cap") == 4);

    std.debug.assert(@sizeOf(ControlHeader) == 64);
    std.debug.assert(@alignOf(ControlHeader) == 8);
    std.debug.assert(@offsetOf(ControlHeader, "dirty_flag") == 0);
    std.debug.assert(@offsetOf(ControlHeader, "fault_mode") == 4);
    std.debug.assert(@offsetOf(ControlHeader, "write_sequence") == 8);
    std.debug.assert(@offsetOf(ControlHeader, "reserved") == 16);

    if (@sizeOf(usize) == 8) {
        std.debug.assert(@sizeOf(SoaView) == 80);
        std.debug.assert(@alignOf(SoaView) == 8);
        std.debug.assert(@offsetOf(SoaView, "control") == 0);
        std.debug.assert(@offsetOf(SoaView, "dirty_words") == 8);
        std.debug.assert(@offsetOf(SoaView, "min_x") == 16);
        std.debug.assert(@offsetOf(SoaView, "min_y") == 24);
        std.debug.assert(@offsetOf(SoaView, "min_z") == 32);
        std.debug.assert(@offsetOf(SoaView, "max_x") == 40);
        std.debug.assert(@offsetOf(SoaView, "max_y") == 48);
        std.debug.assert(@offsetOf(SoaView, "max_z") == 56);
        std.debug.assert(@offsetOf(SoaView, "type_mask") == 64);
        std.debug.assert(@offsetOf(SoaView, "capacity") == 72);
        std.debug.assert(@offsetOf(SoaView, "dirty_words_len") == 76);
    }

    std.debug.assert(@sizeOf(Aabb) == 48);
    std.debug.assert(@alignOf(Aabb) == 8);
    std.debug.assert(@offsetOf(Aabb, "min_x") == 0);
    std.debug.assert(@offsetOf(Aabb, "min_y") == 8);
    std.debug.assert(@offsetOf(Aabb, "min_z") == 16);
    std.debug.assert(@offsetOf(Aabb, "max_x") == 24);
    std.debug.assert(@offsetOf(Aabb, "max_y") == 32);
    std.debug.assert(@offsetOf(Aabb, "max_z") == 40);

    std.debug.assert(@sizeOf(QueryStats) == 48);
    std.debug.assert(@alignOf(QueryStats) == 8);
    std.debug.assert(@offsetOf(QueryStats, "queries_executed") == 0);
    std.debug.assert(@offsetOf(QueryStats, "dirty_slots_flushed") == 8);
    std.debug.assert(@offsetOf(QueryStats, "sections_visited") == 16);
    std.debug.assert(@offsetOf(QueryStats, "simd_vectors_evaluated") == 24);
    std.debug.assert(@offsetOf(QueryStats, "entities_tested") == 32);
    std.debug.assert(@offsetOf(QueryStats, "intersections_emitted") == 40);
}

test "abi struct layouts match frozen C ABI" {
    try std.testing.expectEqual(@as(usize, 16), @sizeOf(EngineConfig));
    try std.testing.expectEqual(@as(usize, 8), @sizeOf(WorldConfig));
    try std.testing.expectEqual(@as(usize, 64), @sizeOf(ControlHeader));
    try std.testing.expectEqual(@as(usize, 80), @sizeOf(SoaView));
    try std.testing.expectEqual(@as(usize, 48), @sizeOf(Aabb));
    try std.testing.expectEqual(@as(usize, 48), @sizeOf(QueryStats));
}
