const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");
const anvil = @import("anvil");
const bp = anvil.broadphase;

comptime {
    _ = anvil.worldgen_exports;
    _ = anvil.lightredstone_exports;
    _ = anvil.asset_exports;
    _ = anvil.network_exports;
    _ = anvil.spatial_phase1b_exports;
    _ = anvil.chunkrender_exports;
    _ = anvil.culling_exports;
    _ = anvil.batch_exports;
    _ = anvil.shader_exports;
    _ = anvil.mesher_v4_exports;
    _ = anvil.occlusion_v4_exports;
    _ = anvil.shader_v4_exports;
    _ = anvil.explosion_exports;
}

fn baseAllocator() std.mem.Allocator {
    return if (builtin.is_test) std.testing.allocator else std.heap.smp_allocator;
}

fn mapError(err: bp.BroadphaseError) i32 {
    return @intFromEnum(switch (err) {
        error.InvalidArg => abi.ErrorCode.invalid_arg,
        error.AbiMismatch => abi.ErrorCode.abi_mismatch,
        error.OutOfMemory => abi.ErrorCode.out_of_memory,
        error.BufferTooSmall => abi.ErrorCode.buffer_too_small,
        error.FallbackRequired => abi.ErrorCode.fallback_required,
    });
}

pub export fn anvil_abi_version() callconv(.c) u32 {
    return abi.ANVIL_ABI_VERSION;
}

pub export fn anvil_target_info() callconv(.c) u32 {
    const os_id: u32 = switch (builtin.os.tag) {
        .linux => 1,
        .windows => 2,
        .macos => 3,
        else => 255,
    };
    const arch_id: u32 = switch (builtin.cpu.arch) {
        .x86_64 => 1,
        .aarch64 => 2,
        else => 255,
    };
    return (arch_id << 8) | os_id;
}

pub export fn anvil_engine_create(
    cfg: ?*const abi.EngineConfig,
    out_engine: ?*?*bp.Engine,
) callconv(.c) i32 {
    const c = cfg orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out = out_engine orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    out.* = null;

    const engine = bp.Engine.create(baseAllocator(), c.*) catch |err| return mapError(err);
    out.* = engine;
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_engine_destroy(engine: ?*bp.Engine) callconv(.c) void {
    const e = engine orelse return;
    e.destroy();
}

pub export fn anvil_engine_allocated_bytes(engine: ?*const bp.Engine) callconv(.c) u64 {
    const e = engine orelse return 0;
    return e.allocatedBytes();
}

pub export fn anvil_world_create(
    engine: ?*bp.Engine,
    cfg: ?*const abi.WorldConfig,
    out_world: ?*?*bp.World,
) callconv(.c) i32 {
    const e = engine orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const c = cfg orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out = out_world orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    out.* = null;

    const world = bp.World.create(e, c.*) catch |err| return mapError(err);
    out.* = world;
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_world_destroy(world: ?*bp.World) callconv(.c) void {
    const w = world orelse return;
    w.destroy();
}

pub export fn anvil_world_clear(world: ?*bp.World) callconv(.c) i32 {
    const w = world orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    w.clear() catch |err| return mapError(err);
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_world_bind_soa(
    world: ?*bp.World,
    view: ?*const abi.SoaView,
) callconv(.c) i32 {
    const w = world orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const v = view orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    w.bindSoa(v.*) catch |err| return mapError(err);
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_world_section_set_status(
    world: ?*bp.World,
    section_key: i64,
    is_accessible: u32,
) callconv(.c) i32 {
    const w = world orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    w.setSectionStatus(section_key, is_accessible != 0) catch |err| return mapError(err);
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_world_section_remove_key(
    world: ?*bp.World,
    section_key: i64,
) callconv(.c) i32 {
    const w = world orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    w.removeSectionKey(section_key) catch |err| return mapError(err);
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_world_section_add_entity(
    world: ?*bp.World,
    section_key: i64,
    is_accessible: u32,
    slot_id: u32,
) callconv(.c) i32 {
    const w = world orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    w.addEntityToSection(section_key, is_accessible != 0, slot_id) catch |err| return mapError(err);
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_world_section_remove_entity(
    world: ?*bp.World,
    section_key: i64,
    slot_id: u32,
) callconv(.c) i32 {
    const w = world orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    w.removeEntityFromSection(section_key, slot_id) catch |err| return mapError(err);
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_world_query_aabb(
    world: ?*bp.World,
    query_box: ?*const abi.Aabb,
    required_type_mask: u64,
    out_slots: ?[*]u32,
    out_capacity: u32,
    out_count: ?*u32,
    out_stats: ?*abi.QueryStats,
) callconv(.c) i32 {
    const w = world orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const q = query_box orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const cnt = out_count orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    cnt.* = 0;

    if (out_capacity > 0 and out_slots == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    var empty_buf: [0]u32 = .{};
    const slice: []u32 = if (out_capacity == 0)
        empty_buf[0..]
    else
        out_slots.?[0..out_capacity];

    const hits = w.queryAabb(q.*, required_type_mask, slice, out_stats) catch |err| return mapError(err);
    cnt.* = hits;
    return @intFromEnum(abi.ErrorCode.ok);
}

const AlignedTestSlab = struct {
    control: abi.ControlHeader align(64) = .{
        .dirty_flag = 0,
        .fault_mode = 0,
        .reserved = .{ 0, 0, 0, 0, 0, 0, 0 },
    },
    dirty_words: [2]u64 align(64) = .{ 0, 0 },
    min_x: [128]f64 align(64) = [_]f64{0.0} ** 128,
    min_y: [128]f64 align(64) = [_]f64{0.0} ** 128,
    min_z: [128]f64 align(64) = [_]f64{0.0} ** 128,
    max_x: [128]f64 align(64) = [_]f64{0.0} ** 128,
    max_y: [128]f64 align(64) = [_]f64{0.0} ** 128,
    max_z: [128]f64 align(64) = [_]f64{0.0} ** 128,
    type_mask: [128]u64 align(64) = [_]u64{0} ** 128,

    fn view(self: *AlignedTestSlab) abi.SoaView {
        return .{
            .control = &self.control,
            .dirty_words = &self.dirty_words,
            .min_x = &self.min_x,
            .min_y = &self.min_y,
            .min_z = &self.min_z,
            .max_x = &self.max_x,
            .max_y = &self.max_y,
            .max_z = &self.max_z,
            .type_mask = &self.type_mask,
            .capacity = 128,
            .dirty_words_len = 2,
        };
    }

    fn setBox(self: *AlignedTestSlab, slot: u32, box: abi.Aabb, mask: u64, mark_dirty: bool) void {
        self.min_x[slot] = box.min_x;
        self.min_y[slot] = box.min_y;
        self.min_z[slot] = box.min_z;
        self.max_x[slot] = box.max_x;
        self.max_y[slot] = box.max_y;
        self.max_z[slot] = box.max_z;
        self.type_mask[slot] = mask;
        if (mark_dirty) {
            const w: usize = slot >> 6;
            const b: u6 = @intCast(slot & 63);
            self.dirty_words[w] |= (@as(u64, 1) << b);
            self.control.dirty_flag = 1;
        }
    }
};

const DenseTestSlab = struct {
    control: abi.ControlHeader align(64) = .{
        .dirty_flag = 0,
        .fault_mode = 0,
        .reserved = .{ 0, 0, 0, 0, 0, 0, 0 },
    },
    dirty_words: [8]u64 align(64) = [_]u64{0} ** 8,
    min_x: [512]f64 align(64) = [_]f64{0.0} ** 512,
    min_y: [512]f64 align(64) = [_]f64{0.0} ** 512,
    min_z: [512]f64 align(64) = [_]f64{0.0} ** 512,
    max_x: [512]f64 align(64) = [_]f64{0.0} ** 512,
    max_y: [512]f64 align(64) = [_]f64{0.0} ** 512,
    max_z: [512]f64 align(64) = [_]f64{0.0} ** 512,
    type_mask: [512]u64 align(64) = [_]u64{0} ** 512,

    fn view(self: *DenseTestSlab) abi.SoaView {
        return .{
            .control = &self.control,
            .dirty_words = &self.dirty_words,
            .min_x = &self.min_x,
            .min_y = &self.min_y,
            .min_z = &self.min_z,
            .max_x = &self.max_x,
            .max_y = &self.max_y,
            .max_z = &self.max_z,
            .type_mask = &self.type_mask,
            .capacity = 512,
            .dirty_words_len = 8,
        };
    }
};

test "c_api abi version, null pointer guards, and abi mismatch" {
    try std.testing.expectEqual(abi.ANVIL_ABI_VERSION, anvil_abi_version());
    try std.testing.expect(anvil_target_info() != 0);

    var engine: ?*bp.Engine = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_engine_create(null, &engine));

    const bad_cfg: abi.EngineConfig = .{ .abi_version = 999, .flags = 0, .mem_budget_bytes = 0 };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.abi_mismatch), anvil_engine_create(&bad_cfg, &engine));
    try std.testing.expectEqual(@as(?*bp.Engine, null), engine);

    const good_cfg: abi.EngineConfig = .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_engine_create(&good_cfg, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_engine_create(&good_cfg, &engine));
    defer anvil_engine_destroy(engine);

    const base_bytes = anvil_engine_allocated_bytes(engine);
    try std.testing.expectEqual(@as(u64, @sizeOf(bp.Engine)), base_bytes);

    var world: ?*bp.World = null;
    const wcfg: abi.WorldConfig = .{ .initial_entity_cap = 64, .initial_section_cap = 8 };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_world_create(null, &wcfg, &world));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_world_create(engine, null, &world));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_world_create(engine, &wcfg, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_world_clear(null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_create(engine, &wcfg, &world));
    try std.testing.expect(anvil_engine_allocated_bytes(engine) > base_bytes);

    var count: u32 = 99;
    const q: abi.Aabb = .{ .min_x = 0, .min_y = 0, .min_z = 0, .max_x = 1, .max_y = 1, .max_z = 1 };
    var out_buf: [8]u32 = undefined;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_world_query_aabb(null, &q, 0, &out_buf, 8, &count, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_world_query_aabb(world, null, 0, &out_buf, 8, &count, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_world_query_aabb(world, &q, 0, null, 8, &count, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_world_query_aabb(world, &q, 0, &out_buf, 8, null, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_world_query_aabb(world, &q, 0, &out_buf, 8, &count, null));

    anvil_world_destroy(world);
    try std.testing.expectEqual(base_bytes, anvil_engine_allocated_bytes(engine));
}

test "broadphase boundary cases: NaN, INFINITE fallback, buffer overflow, negative sections, tail, movement, and 3 fault modes" {
    const ecfg: abi.EngineConfig = .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    var engine: ?*bp.Engine = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_engine_create(&ecfg, &engine));
    defer anvil_engine_destroy(engine);

    const wcfg: abi.WorldConfig = .{ .initial_entity_cap = 128, .initial_section_cap = 16 };
    var world: ?*bp.World = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_create(engine, &wcfg, &world));
    defer anvil_world_destroy(world);

    var slab: AlignedTestSlab = .{};
    var view = slab.view();
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_bind_soa(world, &view));

    const sec_neg = bp.packSectionPos(-1, -1, -1);
    const sec_pos = bp.packSectionPos(0, 4, 0);

    for (0..7) |idx| {
        const s: u32 = @intCast(idx);
        const base = @as(f64, @floatFromInt(idx));
        slab.setBox(s, .{
            .min_x = -12.0 + base * 0.5,
            .min_y = -10.0,
            .min_z = -12.0,
            .max_x = -11.0 + base * 0.5,
            .max_y = -8.0,
            .max_z = -11.0,
        }, if (idx % 2 == 0) 0b01 else 0b10, false);
        try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_section_add_entity(world, sec_neg, 1, s));
    }

    slab.setBox(10, .{
        .min_x = 5.0,
        .min_y = 64.0,
        .min_z = 5.0,
        .max_x = 6.0,
        .max_y = 66.0,
        .max_z = 6.0,
    }, 0b01, false);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_section_add_entity(world, sec_pos, 1, 10));

    var out: [16]u32 = undefined;
    var count: u32 = 0;
    var stats: abi.QueryStats = undefined;

    const nan_q: abi.Aabb = .{
        .min_x = std.math.nan(f64),
        .min_y = -20.0,
        .min_z = -20.0,
        .max_x = 20.0,
        .max_y = 80.0,
        .max_z = 20.0,
    };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &nan_q, 0, &out, 16, &count, &stats));
    try std.testing.expectEqual(@as(u32, 0), count);

    const inf_q: abi.Aabb = .{
        .min_x = -std.math.inf(f64),
        .min_y = -64.0,
        .min_z = -64.0,
        .max_x = std.math.inf(f64),
        .max_y = 320.0,
        .max_z = 64.0,
    };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil_world_query_aabb(world, &inf_q, 0, &out, 16, &count, &stats));

    const huge_q: abi.Aabb = .{
        .min_x = -1.0e20,
        .min_y = 0.0,
        .min_z = 0.0,
        .max_x = 1.0e20,
        .max_y = 10.0,
        .max_z = 10.0,
    };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil_world_query_aabb(world, &huge_q, 0, &out, 16, &count, &stats));

    const span_q: abi.Aabb = .{
        .min_x = -15.0,
        .min_y = -15.0,
        .min_z = -15.0,
        .max_x = 10.0,
        .max_y = 70.0,
        .max_z = 10.0,
    };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.buffer_too_small), anvil_world_query_aabb(world, &span_q, 0, &out, 4, &count, &stats));

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &span_q, 0, &out, 16, &count, &stats));
    try std.testing.expectEqual(@as(u32, 8), count);
    try std.testing.expectEqualSlices(u32, &[_]u32{ 0, 1, 2, 3, 4, 5, 6, 10 }, out[0..count]);
    try std.testing.expectEqual(@as(u64, 2), stats.sections_visited);
    try std.testing.expectEqual(@as(u64, 1), stats.simd_vectors_evaluated);
    try std.testing.expectEqual(@as(u64, 8), stats.entities_tested);

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &span_q, 0b10, &out, 16, &count, &stats));
    try std.testing.expectEqualSlices(u32, &[_]u32{ 1, 3, 5 }, out[0..count]);

    const touch_q: abi.Aabb = .{
        .min_x = 0.0,
        .min_y = 60.0,
        .min_z = 0.0,
        .max_x = 5.0,
        .max_y = 70.0,
        .max_z = 10.0,
    };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &touch_q, 0, &out, 16, &count, null));
    try std.testing.expectEqual(@as(u32, 0), count);

    slab.control.fault_mode = @intFromEnum(abi.FaultMode.inclusive_max_x);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &touch_q, 0, &out, 16, &count, null));
    try std.testing.expectEqual(@as(u32, 1), count);
    try std.testing.expectEqual(@as(u32, 10), out[0]);

    slab.control.fault_mode = @intFromEnum(abi.FaultMode.reverse_section_order);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &span_q, 0, &out, 16, &count, null));
    try std.testing.expectEqualSlices(u32, &[_]u32{ 6, 5, 4, 3, 2, 1, 0, 10 }, out[0..count]);

    slab.control.fault_mode = @intFromEnum(abi.FaultMode.skip_scalar_tail);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &span_q, 0, &out, 16, &count, null));
    try std.testing.expectEqualSlices(u32, &[_]u32{ 0, 1, 2, 3 }, out[0..count]);

    slab.control.fault_mode = @intFromEnum(abi.FaultMode.none);

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_section_remove_entity(world, sec_neg, 2));
    slab.setBox(3, .{
        .min_x = 5.5,
        .min_y = 64.0,
        .min_z = 5.5,
        .max_x = 6.5,
        .max_y = 66.0,
        .max_z = 6.5,
    }, 0b10, true);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_section_remove_entity(world, sec_neg, 3));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_section_add_entity(world, sec_pos, 1, 3));

    slab.setBox(1, .{
        .min_x = -100.0,
        .min_y = -100.0,
        .min_z = -100.0,
        .max_x = -99.0,
        .max_y = -99.0,
        .max_z = -99.0,
    }, 0b10, true);

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &span_q, 0, &out, 16, &count, &stats));
    try std.testing.expectEqual(@as(u64, 2), stats.dirty_slots_flushed);
    try std.testing.expectEqualSlices(u32, &[_]u32{ 0, 4, 5, 6, 10, 3 }, out[0..count]);

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_section_set_status(world, sec_neg, 0));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &span_q, 0, &out, 16, &count, null));
    try std.testing.expectEqualSlices(u32, &[_]u32{ 10, 3 }, out[0..count]);

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_section_set_status(world, sec_neg, 1));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &span_q, 0, &out, 16, &count, null));
    try std.testing.expectEqualSlices(u32, &[_]u32{ 0, 4, 5, 6, 10, 3 }, out[0..count]);
}

test "buffer_too_small retry preserves dirty_slots_flushed across >256 hits" {
    const ecfg: abi.EngineConfig = .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    var engine: ?*bp.Engine = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_engine_create(&ecfg, &engine));
    defer anvil_engine_destroy(engine);

    const wcfg: abi.WorldConfig = .{ .initial_entity_cap = 512, .initial_section_cap = 16 };
    var world: ?*bp.World = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_create(engine, &wcfg, &world));
    defer anvil_world_destroy(world);

    var slab: DenseTestSlab = .{};
    var view = slab.view();
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_bind_soa(world, &view));

    const sec = bp.packSectionPos(0, 4, 0);
    for (0..300) |idx| {
        const s: u32 = @intCast(idx);
        slab.min_x[s] = 1.0;
        slab.min_y[s] = 64.0;
        slab.min_z[s] = 1.0;
        slab.max_x[s] = 2.0;
        slab.max_y[s] = 66.0;
        slab.max_z[s] = 2.0;
        slab.type_mask[s] = 1;
        try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_section_add_entity(world, sec, 1, s));
    }

    for (0..64) |idx| {
        const s: u32 = @intCast(idx);
        slab.min_x[s] = 1.25;
        slab.max_x[s] = 2.25;
        const w: usize = s >> 6;
        const b: u6 = @intCast(s & 63);
        slab.dirty_words[w] |= (@as(u64, 1) << b);
    }
    slab.control.dirty_flag = 1;

    const q: abi.Aabb = .{ .min_x = 0.0, .min_y = 60.0, .min_z = 0.0, .max_x = 10.0, .max_y = 70.0, .max_z = 10.0 };
    var small_out: [256]u32 = undefined;
    var large_out: [512]u32 = undefined;
    var count: u32 = 0;
    var stats: abi.QueryStats = undefined;

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.buffer_too_small),
        anvil_world_query_aabb(world, &q, 0, &small_out, 256, &count, &stats),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_world_query_aabb(world, &q, 0, &large_out, 512, &count, &stats),
    );
    try std.testing.expectEqual(@as(u32, 300), count);
    try std.testing.expectEqual(@as(u64, 64), stats.dirty_slots_flushed);
}

test "destroying engine before world keeps ref-counted allocator alive until last world closes" {
    const ecfg: abi.EngineConfig = .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    var engine: ?*bp.Engine = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_engine_create(&ecfg, &engine));

    const wcfg: abi.WorldConfig = .{ .initial_entity_cap = 64, .initial_section_cap = 8 };
    var world: ?*bp.World = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_create(engine, &wcfg, &world));

    var slab: AlignedTestSlab = .{};
    var view = slab.view();
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_bind_soa(world, &view));

    const sec = bp.packSectionPos(0, 4, 0);
    slab.setBox(0, .{ .min_x = 1.0, .min_y = 64.0, .min_z = 1.0, .max_x = 2.0, .max_y = 66.0, .max_z = 2.0 }, 1, false);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_section_add_entity(world, sec, 1, 0));

    anvil_engine_destroy(engine);

    var out: [8]u32 = undefined;
    var count: u32 = 0;
    const q: abi.Aabb = .{ .min_x = 0.0, .min_y = 60.0, .min_z = 0.0, .max_x = 5.0, .max_y = 70.0, .max_z = 5.0 };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &q, 0, &out, 8, &count, null));
    try std.testing.expectEqual(@as(u32, 1), count);

    anvil_world_destroy(world);
}

test "anvil_world_clear frees all section buckets, resets dirty bits, and returns allocated bytes to post-bind baseline" {
    const ecfg: abi.EngineConfig = .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    var engine: ?*bp.Engine = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_engine_create(&ecfg, &engine));
    defer anvil_engine_destroy(engine);

    const wcfg: abi.WorldConfig = .{ .initial_entity_cap = 128, .initial_section_cap = 16 };
    var world: ?*bp.World = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_create(engine, &wcfg, &world));
    defer anvil_world_destroy(world);

    var slab: AlignedTestSlab = .{};
    var view = slab.view();
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_bind_soa(world, &view));

    const post_bind_bytes = anvil_engine_allocated_bytes(engine);

    const sec_ghost = bp.packSectionPos(4, 4, 4);
    for (0..5) |idx| {
        const s: u32 = @intCast(idx);
        slab.setBox(s, .{ .min_x = 65.0, .min_y = 64.0, .min_z = 65.0, .max_x = 66.0, .max_y = 66.0, .max_z = 66.0 }, 1, idx == 1);
        try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_section_add_entity(world, sec_ghost, 1, s));
    }
    try std.testing.expect(anvil_engine_allocated_bytes(engine) > post_bind_bytes);

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_clear(world));
    try std.testing.expectEqual(post_bind_bytes, anvil_engine_allocated_bytes(engine));
    try std.testing.expectEqual(@as(u32, 0), slab.control.dirty_flag);

    var out: [8]u32 = undefined;
    var count: u32 = 99;
    var stats: abi.QueryStats = undefined;
    const q: abi.Aabb = .{ .min_x = 60.0, .min_y = 60.0, .min_z = 60.0, .max_x = 75.0, .max_y = 75.0, .max_z = 75.0 };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_world_query_aabb(world, &q, 0, &out, 8, &count, &stats));
    try std.testing.expectEqual(@as(u32, 0), count);
    try std.testing.expectEqual(@as(u64, 0), stats.sections_visited);
    try std.testing.expectEqual(@as(u64, 0), stats.dirty_slots_flushed);
}

test "phase2 c_api exports all 11 client slice v3 entrypoints" {
    try std.testing.expectEqual(@as(u32, 4), anvil_abi_version());

    var words: [64]u64 = [_]u64{0} ** 64;
    var vis_out: [64]u64 = [_]u64{0} ** 64;
    const vis_cfg: anvil.chunkrender_exports.VisGraphConfig = .{ .fault_mode = 0, .flags = 0 };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil.chunkrender_exports.anvil_visgraph_resolve(null, &vis_cfg, &vis_out, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil.chunkrender_exports.anvil_visgraph_resolve(&words, &vis_cfg, &vis_out, null));

    var raw_bytes: [16]u8 = [_]u8{0} ** 16;
    var raw_u32: [16]u32 = [_]u32{0} ** 16;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil.chunkrender_exports.anvil_decode_pulled_quad_centroids(&raw_bytes, 16, 1, 16, 128, &raw_u32));

    const sort_cfg: anvil.chunkrender_exports.QuadSortConfig = .{
        .quad_count = 1,
        .sort_mode = 0,
        .origin_x_bits = 0,
        .origin_y_bits = 0,
        .origin_z_bits = 0,
        .index_bytes = 2,
        .fault_mode = 0,
        .flags = 0,
    };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil.chunkrender_exports.anvil_sort_translucent_quads(&raw_u32, &sort_cfg, &words, 64, &raw_bytes, 16, null));

    const cull_params: anvil.culling_exports.CullParams = std.mem.zeroes(anvil.culling_exports.CullParams);
    var coords: [1]f64 = .{0.0};
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil.culling_exports.anvil_cull_aabbs_frustum_occlusion(&cull_params, &coords, &coords, &coords, &coords, &coords, &coords, 1, null, 0, &raw_bytes, null));

    const pose_hdr: anvil.batch_exports.BatchPoseHeader = std.mem.zeroes(anvil.batch_exports.BatchPoseHeader);
    const quad_in: [1]anvil.batch_exports.BakedQuadInput = .{std.mem.zeroes(anvil.batch_exports.BakedQuadInput)};
    const img_cfg: anvil.batch_exports.ImageOpConfig = std.mem.zeroes(anvil.batch_exports.ImageOpConfig);
    var mask_out: u32 = 0;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil.batch_exports.anvil_batch_pack_baked_quads(&pose_hdr, &quad_in, 1, &raw_bytes, 16, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil.batch_exports.anvil_image_compute_transparency_rgba(&raw_bytes, 16, &img_cfg, &mask_out, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil.batch_exports.anvil_image_abgr_to_argb_copy(&raw_bytes, &raw_u32, 4, 0, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil.batch_exports.anvil_image_fill_rect_rgba(&raw_bytes, 16, &img_cfg, null));

    var spans: [2]anvil.shader_exports.ShaderPropertySpan = .{ std.mem.zeroes(anvil.shader_exports.ShaderPropertySpan), std.mem.zeroes(anvil.shader_exports.ShaderPropertySpan) };
    var out_len: u32 = 0;
    var out_cnt: u32 = 0;
    const files: [1]anvil.shader_exports.ShaderFileEntry = .{std.mem.zeroes(anvil.shader_exports.ShaderFileEntry)};
    const pp_cfg: anvil.shader_exports.ShaderPreprocessConfig = std.mem.zeroes(anvil.shader_exports.ShaderPreprocessConfig);
    var directives: anvil.shader_exports.ShaderDirectives = std.mem.zeroes(anvil.shader_exports.ShaderDirectives);
    const shadow_params: anvil.shader_exports.ShadowCascadeParams = std.mem.zeroes(anvil.shader_exports.ShadowCascadeParams);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil.shader_exports.anvil_shader_parse_properties(&raw_bytes, 16, &raw_bytes, 16, &out_len, &spans, 2, &out_cnt));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil.shader_exports.anvil_shader_preprocess_glsl(&raw_bytes, 16, &files, 1, &pp_cfg, &raw_bytes, 16, &out_len, &directives, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil.shader_exports.anvil_cull_shadow_cascade(&shadow_params, &coords, &coords, &coords, &coords, &coords, &coords, 1, &raw_bytes, null));
}

test "anvil_image_abgr_to_argb_copy accepts zero pixel_count with null buffers and rejects positive pixel_count with null buffers" {
    var raw_bytes: [4]u8 = [_]u8{0} ** 4;
    var raw_u32: [1]u32 = .{0};
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        anvil.batch_exports.anvil_image_abgr_to_argb_copy(null, null, 0, 0, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil.batch_exports.anvil_image_abgr_to_argb_copy(null, &raw_u32, 1, 0, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil.batch_exports.anvil_image_abgr_to_argb_copy(&raw_bytes, null, 1, 0, null),
    );
}


test "phase3 c_api reports ABI v4 and exports all 4 client v4 entrypoints" {
    try std.testing.expectEqual(@as(u32, 4), anvil_abi_version());
    try std.testing.expectEqual(@as(u32, 8192), anvil.occlusion_v4_exports.anvil_section_graph_scratch_bytes(0));
    try std.testing.expectEqual(@as(u32, 16384), anvil.occlusion_v4_exports.anvil_section_graph_scratch_bytes(64));

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil.mesher_v4_exports.anvil_mesh_compile_section_quads(null, null, null, null, null, null, null, null, null, null, null, null, 0, null, null, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil.occlusion_v4_exports.anvil_traverse_section_graph(null, null, 0, null, 0, null, null, null, null, 0, null, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil.shader_v4_exports.anvil_shader_preprocess_glsl_v4(null, 0, null, 0, null, null, 0, null, null, null, null, 0, null, 0, null),
    );

    var vflags: [8000]u16 = [_]u16{0} ** 8000;
    var vshade: [8000]u32 = [_]u32{0} ** 8000;
    var vlight: [8000]u32 = [_]u32{0} ** 8000;
    const mcfg: anvil.mesher_v4_exports.MeshSectionConfig = std.mem.zeroes(anvil.mesher_v4_exports.MeshSectionConfig);
    var emitted3: [3]u32 = .{ 0, 0, 0 };
    var unique3: [3]u32 = .{ 0, 0, 0 };
    const m_rc = anvil.mesher_v4_exports.anvil_mesh_compile_section_quads(&vflags, &vshade, &vlight, null, &mcfg, null, null, null, null, null, null, null, 0, &emitted3, &unique3, null);
    try std.testing.expect(m_rc == @intFromEnum(abi.ErrorCode.fallback_required) or m_rc == @intFromEnum(abi.ErrorCode.ok));

    const gcfg: anvil.occlusion_v4_exports.SectionGraphConfig = std.mem.zeroes(anvil.occlusion_v4_exports.SectionGraphConfig);
    var scratch: [8192]u8 = [_]u8{0} ** 8192;
    var counts4: [4]u32 = .{ 0, 0, 0, 0 };
    const g_rc = anvil.occlusion_v4_exports.anvil_traverse_section_graph(&gcfg, null, 0, &scratch, 8192, null, null, null, null, 0, &counts4, null);
    try std.testing.expect(g_rc == @intFromEnum(abi.ErrorCode.fallback_required) or g_rc == @intFromEnum(abi.ErrorCode.ok));

    const glsl_src = "#version 450\nvoid main() {}\n";
    var out_glsl: [128]u8 = [_]u8{0} ** 128;
    const files: [1]anvil.shader_exports.ShaderFileEntry = .{.{
        .path_offset = 0,
        .path_len = 0,
        .data_offset = 0,
        .data_len = @intCast(glsl_src.len),
    }};
    const scfg: anvil.shader_exports.ShaderPreprocessConfig = .{
        .entry_file_index = 0,
        .stage_kind = 0,
        .max_include_depth = 8,
        .target_glsl_version = 450,
        .flags = 0,
        .fault_mode = 0,
    };
    var out_len: u32 = 0;
    var directives: anvil.shader_exports.ShaderDirectives = std.mem.zeroes(anvil.shader_exports.ShaderDirectives);
    var layout_v4: anvil.shader_v4_exports.ShaderProgramLayoutV4 = std.mem.zeroes(anvil.shader_v4_exports.ShaderProgramLayoutV4);
    const s_rc = anvil.shader_v4_exports.anvil_shader_preprocess_glsl_v4(glsl_src.ptr, @intCast(glsl_src.len), &files, 1, &scfg, &out_glsl, 128, &out_len, &directives, &layout_v4, null, 0, null, 0, null);
    try std.testing.expect(s_rc == @intFromEnum(abi.ErrorCode.fallback_required) or s_rc == @intFromEnum(abi.ErrorCode.ok));
}
