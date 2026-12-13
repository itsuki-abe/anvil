const std = @import("std");
const abi = @import("abi");
const anvil = @import("anvil");
const bp = anvil.broadphase;
pub const bfs = @import("block_light_bfs.zig");

fn mapError(err: bfs.LightError) i32 {
    return @intFromEnum(switch (err) {
        error.InvalidArg => abi.ErrorCode.invalid_arg,
        error.AbiMismatch => abi.ErrorCode.abi_mismatch,
        error.OutOfMemory => abi.ErrorCode.out_of_memory,
        error.BufferTooSmall => abi.ErrorCode.buffer_too_small,
        error.FallbackRequired => abi.ErrorCode.fallback_required,
    });
}

pub export fn anvil_light_create_context(
    engine: ?*bp.Engine,
    initial_queue_cap: u32,
    out_ctx: ?*?*anyopaque,
) callconv(.c) i32 {
    const e = engine orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out = out_ctx orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    out.* = null;

    const ctx = bfs.LightContext.create(e, initial_queue_cap) catch |err| return mapError(err);
    out.* = @ptrCast(ctx);
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_light_destroy_context(ctx: ?*anyopaque) callconv(.c) void {
    const raw = ctx orelse return;
    const typed: *bfs.LightContext = @ptrCast(@alignCast(raw));
    typed.destroy();
}

pub export fn anvil_light_propagate_block_batch(
    ctx: ?*anyopaque,
    cfg: ?*const bfs.LightBatchConfig,
    sections: ?[*]bfs.LightSectionView,
    check_block_positions: ?[*]const i64,
    out_work_count: ?*u32,
    out_stats: ?*bfs.LightStats,
) callconv(.c) i32 {
    const raw_ctx = ctx orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const c = cfg orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out_cnt = out_work_count orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    out_cnt.* = 0;

    if (c.section_count > 0 and sections == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (c.check_node_count > 0 and check_block_positions == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    var empty_sections: [0]bfs.LightSectionView = .{};
    const sec_slice: []bfs.LightSectionView = if (c.section_count == 0)
        empty_sections[0..]
    else
        sections.?[0..c.section_count];

    var empty_positions: [0]i64 = .{};
    const pos_slice: []const i64 = if (c.check_node_count == 0)
        empty_positions[0..]
    else
        check_block_positions.?[0..c.check_node_count];

    const typed_ctx: *bfs.LightContext = @ptrCast(@alignCast(raw_ctx));
    const count = typed_ctx.propagateBlockBatch(c.*, sec_slice, pos_slice, out_stats) catch |err| return mapError(err);
    out_cnt.* = count;
    return @intFromEnum(abi.ErrorCode.ok);
}

fn readSectionNibble(buf: *const [2048]u8, lx: u4, ly: u4, lz: u4) u8 {
    const idx: usize = (@as(usize, ly) << 8) | (@as(usize, lz) << 4) | @as(usize, lx);
    const b = buf[idx >> 1];
    const shift: u3 = @as(u3, @intCast(idx & 1)) << 2;
    return (b >> shift) & 0xF;
}

fn writeProp(buf: *[4096]u8, lx: u4, ly: u4, lz: u4, opacity: u4, emission: u4) void {
    const idx: usize = (@as(usize, ly) << 8) | (@as(usize, lz) << 4) | @as(usize, lx);
    buf[idx] = (@as(u8, emission) << 4) | @as(u8, opacity);
}

test "lightredstone engine ref-count, memory budget return, and null guards" {
    const ecfg: abi.EngineConfig = .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    var engine: ?*bp.Engine = null;
    engine = try bp.Engine.create(std.testing.allocator, ecfg);

    const base_bytes = engine.?.allocatedBytes();
    var ctx: ?*anyopaque = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_light_create_context(null, 64, &ctx));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_light_create_context(engine, 64, null));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_light_create_context(engine, 64, &ctx));
    try std.testing.expect(engine.?.allocatedBytes() > base_bytes);

    anvil_light_destroy_context(ctx);
    try std.testing.expectEqual(base_bytes, engine.?.allocatedBytes());

    var ctx2: ?*anyopaque = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_light_create_context(engine, 32, &ctx2));
    engine.?.destroy();

    var nibbles = [_]u8{0} ** 2048;
    var props = [_]u8{1} ** 4096;
    writeProp(&props, 8, 8, 8, 1, 15);
    var sec = [_]bfs.LightSectionView{.{
        .section_pos = bp.packSectionPos(0, 0, 0),
        .light_nibbles_2048 = &nibbles,
        .opacity_emission_4096 = &props,
        .light_on_in_section = 1,
        .dirty_out = 0,
    }};
    const pos = [_]i64{bfs.packBlockPos(8, 8, 8)};
    const bcfg: bfs.LightBatchConfig = .{
        .section_count = 1,
        .check_node_count = 1,
        .fault_mode = 0,
        .reserved = 0,
        .work_queue_cap = 0,
        .flags = 0,
    };
    var work_count: u32 = 0;
    var stats: bfs.LightStats = undefined;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_light_propagate_block_batch(ctx2, &bcfg, &sec, &pos, &work_count, &stats),
    );
    try std.testing.expectEqual(@as(u8, 15), readSectionNibble(&nibbles, 8, 8, 8));
    try std.testing.expectEqual(@as(u8, 12), readSectionNibble(&nibbles, 5, 8, 8));
    anvil_light_destroy_context(ctx2);
}

test "multi-section cross-boundary propagation, overlapping emitters, removal, walls, boundary fallback, and 2 fault modes" {
    const ecfg: abi.EngineConfig = .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    const engine = try bp.Engine.create(std.testing.allocator, ecfg);
    defer engine.destroy();

    var ctx: ?*anyopaque = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_light_create_context(engine, 16, &ctx));
    defer anvil_light_destroy_context(ctx);

    var light_neg = [_]u8{0} ** 2048;
    var light_pos = [_]u8{0} ** 2048;
    var props_neg = [_]u8{1} ** 4096;
    var props_pos = [_]u8{1} ** 4096;

    writeProp(&props_neg, 14, 4, 4, 15, 15);
    writeProp(&props_pos, 6, 4, 4, 1, 10);
    writeProp(&props_pos, 0, 5, 4, 15, 0);

    var sections = [_]bfs.LightSectionView{
        .{
            .section_pos = bp.packSectionPos(-1, -1, 0),
            .light_nibbles_2048 = &light_neg,
            .opacity_emission_4096 = &props_neg,
            .light_on_in_section = 1,
            .dirty_out = 0,
        },
        .{
            .section_pos = bp.packSectionPos(0, -1, 0),
            .light_nibbles_2048 = &light_pos,
            .opacity_emission_4096 = &props_pos,
            .light_on_in_section = 1,
            .dirty_out = 0,
        },
    };

    const place_positions = [_]i64{
        bfs.packBlockPos(-2, -12, 4),
        bfs.packBlockPos(6, -12, 4),
    };
    const cfg_ok: bfs.LightBatchConfig = .{
        .section_count = 2,
        .check_node_count = 2,
        .fault_mode = @intFromEnum(bfs.LightFaultMode.none),
        .reserved = 0,
        .work_queue_cap = 0,
        .flags = 0,
    };
    var work: u32 = 0;
    var stats: bfs.LightStats = undefined;

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_light_propagate_block_batch(ctx, &cfg_ok, &sections, &place_positions, &work, &stats),
    );
    try std.testing.expect(work > 0);
    try std.testing.expect(stats.nibbles_written > 0);
    try std.testing.expect(sections[0].dirty_out != 0);
    try std.testing.expect(sections[1].dirty_out != 0);

    try std.testing.expectEqual(@as(u8, 15), readSectionNibble(&light_neg, 14, 4, 4));
    try std.testing.expectEqual(@as(u8, 14), readSectionNibble(&light_neg, 15, 4, 4));
    try std.testing.expectEqual(@as(u8, 13), readSectionNibble(&light_pos, 0, 4, 4));
    try std.testing.expectEqual(@as(u8, 10), readSectionNibble(&light_pos, 6, 4, 4));
    try std.testing.expectEqual(@as(u8, 0), readSectionNibble(&light_pos, 0, 5, 4));

    const saved_neg = light_neg;
    const saved_pos = light_pos;

    writeProp(&props_neg, 14, 4, 4, 1, 0);
    const remove_main = [_]i64{bfs.packBlockPos(-2, -12, 4)};

    const cfg_skip_requeue: bfs.LightBatchConfig = .{
        .section_count = 2,
        .check_node_count = 1,
        .fault_mode = @intFromEnum(bfs.LightFaultMode.skip_decrease_requeue),
        .reserved = 0,
        .work_queue_cap = 0,
        .flags = 0,
    };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_light_propagate_block_batch(ctx, &cfg_skip_requeue, &sections, &remove_main, &work, &stats),
    );
    const faulty_at_four = readSectionNibble(&light_pos, 4, 4, 4);
    try std.testing.expectEqual(@as(u8, 0), faulty_at_four);

    light_neg = saved_neg;
    light_pos = saved_pos;
    const cfg_remove_ok: bfs.LightBatchConfig = .{
        .section_count = 2,
        .check_node_count = 1,
        .fault_mode = @intFromEnum(bfs.LightFaultMode.none),
        .reserved = 0,
        .work_queue_cap = 0,
        .flags = 0,
    };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_light_propagate_block_batch(ctx, &cfg_remove_ok, &sections, &remove_main, &work, &stats),
    );
    try std.testing.expectEqual(@as(u8, 10), readSectionNibble(&light_pos, 6, 4, 4));
    try std.testing.expectEqual(@as(u8, 8), readSectionNibble(&light_pos, 4, 4, 4));
    try std.testing.expectEqual(@as(u8, 4), readSectionNibble(&light_pos, 0, 4, 4));
    try std.testing.expectEqual(@as(u8, 3), readSectionNibble(&light_neg, 15, 4, 4));

    @memset(&light_pos, 0);
    const cfg_wrong_atten: bfs.LightBatchConfig = .{
        .section_count = 2,
        .check_node_count = 1,
        .fault_mode = @intFromEnum(bfs.LightFaultMode.wrong_attenuation),
        .reserved = 0,
        .work_queue_cap = 0,
        .flags = 0,
    };
    const recheck_secondary = [_]i64{bfs.packBlockPos(6, -12, 4)};
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_light_propagate_block_batch(ctx, &cfg_wrong_atten, &sections, &recheck_secondary, &work, &stats),
    );
    try std.testing.expectEqual(@as(u8, 10), readSectionNibble(&light_pos, 6, 4, 4));
    try std.testing.expectEqual(@as(u8, 8), readSectionNibble(&light_pos, 5, 4, 4));

    var boundary_light = [_]u8{0} ** 2048;
    var boundary_props = [_]u8{1} ** 4096;
    writeProp(&boundary_props, 0, 8, 8, 1, 15);
    var single_unstaged = [_]bfs.LightSectionView{.{
        .section_pos = bp.packSectionPos(0, 4, 0),
        .light_nibbles_2048 = &boundary_light,
        .opacity_emission_4096 = &boundary_props,
        .light_on_in_section = 1 | (@as(u32, 1) << (1 + 4)),
        .dirty_out = 0,
    }};
    const edge_pos = [_]i64{bfs.packBlockPos(0, 72, 8)};
    const single_cfg: bfs.LightBatchConfig = .{
        .section_count = 1,
        .check_node_count = 1,
        .fault_mode = 0,
        .reserved = 0,
        .work_queue_cap = 0,
        .flags = 0,
    };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        anvil_light_propagate_block_batch(ctx, &single_cfg, &single_unstaged, &edge_pos, &work, &stats),
    );
    try std.testing.expectEqual(@as(u32, 0), single_unstaged[0].dirty_out);
}

test "8-section negative-to-positive cube incremental batches match exact mathematical fixed point" {
    const alloc = std.testing.allocator;
    const ecfg: abi.EngineConfig = .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    const engine = try bp.Engine.create(alloc, ecfg);
    defer engine.destroy();

    var ctx: ?*anyopaque = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_light_create_context(engine, 64, &ctx));
    defer anvil_light_destroy_context(ctx);

    const lights = try alloc.alloc([2048]u8, 8);
    defer alloc.free(lights);
    const props = try alloc.alloc([4096]u8, 8);
    defer alloc.free(props);
    const oracle = try alloc.alloc(u8, 32 * 32 * 32);
    defer alloc.free(oracle);

    for (0..8) |i| {
        @memset(&lights[i], 0);
        @memset(&props[i], 1);
    }

    var views: [8]bfs.LightSectionView = undefined;
    var idx: usize = 0;
    for (0..2) |sx_u| {
        for (0..2) |sy_u| {
            for (0..2) |sz_u| {
                const sx: i32 = @as(i32, @intCast(sx_u)) - 1;
                const sy: i32 = @as(i32, @intCast(sy_u)) - 1;
                const sz: i32 = @as(i32, @intCast(sz_u)) - 1;
                views[idx] = .{
                    .section_pos = bp.packSectionPos(sx, sy, sz),
                    .light_nibbles_2048 = &lights[idx],
                    .opacity_emission_4096 = &props[idx],
                    .light_on_in_section = 1,
                    .dirty_out = 0,
                };
                idx += 1;
            }
        }
    }

    var prng = std.Random.DefaultPrng.init(0x2604_A471_B17E);
    const rng = prng.random();
    var check_buf: [24]i64 = undefined;

    for (0..8) |_| {
        const batch_len: usize = 16;
        for (0..batch_len) |b| {
            const gx: i32 = rng.intRangeAtMost(i32, -14, 13);
            const gy: i32 = rng.intRangeAtMost(i32, -14, 13);
            const gz: i32 = rng.intRangeAtMost(i32, -14, 13);

            const sx_u: usize = @intCast((gx >> 4) + 1);
            const sy_u: usize = @intCast((gy >> 4) + 1);
            const sz_u: usize = @intCast((gz >> 4) + 1);
            const sec_i = sx_u * 4 + sy_u * 2 + sz_u;

            const roll = rng.intRangeAtMost(u8, 0, 9);
            var op: u4 = 1;
            var em: u4 = 0;
            if (roll <= 2) {
                op = 1;
                em = 0;
            } else if (roll <= 5) {
                op = 15;
                em = 0;
            } else if (roll <= 7) {
                op = @intCast(rng.intRangeAtMost(u8, 2, 6));
                em = 0;
            } else {
                op = if (roll == 8) 1 else 15;
                em = @intCast(rng.intRangeAtMost(u8, 1, 15));
            }

            writeProp(&props[sec_i], @intCast(gx & 15), @intCast(gy & 15), @intCast(gz & 15), op, em);
            check_buf[b] = bfs.packBlockPos(gx, gy, gz);
        }

        var unique_len: usize = 0;
        for (0..batch_len) |b| {
            const candidate = check_buf[b];
            var dup = false;
            for (0..unique_len) |u| {
                if (check_buf[u] == candidate) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                check_buf[unique_len] = candidate;
                unique_len += 1;
            }
        }

        const cfg: bfs.LightBatchConfig = .{
            .section_count = 8,
            .check_node_count = @intCast(unique_len),
            .fault_mode = 0,
            .reserved = 0,
            .work_queue_cap = 0,
            .flags = 0,
        };
        var work: u32 = 0;
        var stats: bfs.LightStats = undefined;
        try std.testing.expectEqual(
            @intFromEnum(abi.ErrorCode.ok),
            anvil_light_propagate_block_batch(ctx, &cfg, &views, &check_buf, &work, &stats),
        );

        @memset(oracle, 0);
        for (0..32) |ux| {
            for (0..32) |uy| {
                for (0..32) |uz| {
                    const sec_i = (ux >> 4) * 4 + (uy >> 4) * 2 + (uz >> 4);
                    const p_idx = ((uy & 15) << 8) | ((uz & 15) << 4) | (ux & 15);
                    oracle[(ux * 32 + uy) * 32 + uz] = props[sec_i][p_idx] >> 4;
                }
            }
        }

        var changed = true;
        while (changed) {
            changed = false;
            for (0..32) |ux| {
                for (0..32) |uy| {
                    for (0..32) |uz| {
                        const sec_i = (ux >> 4) * 4 + (uy >> 4) * 2 + (uz >> 4);
                        const p_idx = ((uy & 15) << 8) | ((uz & 15) << 4) | (ux & 15);
                        const raw_op = props[sec_i][p_idx] & 0xF;
                        const op: i32 = if (raw_op == 0) 1 else @intCast(raw_op);
                        var best: i32 = @intCast(props[sec_i][p_idx] >> 4);

                        const dirs = [_][3]i32{
                            .{ -1, 0, 0 },
                            .{ 1, 0, 0 },
                            .{ 0, -1, 0 },
                            .{ 0, 1, 0 },
                            .{ 0, 0, -1 },
                            .{ 0, 0, 1 },
                        };
                        for (dirs) |d| {
                            const nx = @as(i32, @intCast(ux)) + d[0];
                            const ny = @as(i32, @intCast(uy)) + d[1];
                            const nz = @as(i32, @intCast(uz)) + d[2];
                            if (nx >= 0 and nx < 32 and ny >= 0 and ny < 32 and nz >= 0 and nz < 32) {
                                const n_val: i32 = @intCast(oracle[(@as(usize, @intCast(nx)) * 32 + @as(usize, @intCast(ny))) * 32 + @as(usize, @intCast(nz))]);
                                const cand = n_val - op;
                                if (cand > best) best = cand;
                            }
                        }

                        const cur_slot = (ux * 32 + uy) * 32 + uz;
                        const target: u8 = @intCast(@max(0, best));
                        if (oracle[cur_slot] != target) {
                            oracle[cur_slot] = target;
                            changed = true;
                        }
                    }
                }
            }
        }

        for (0..32) |ux| {
            for (0..32) |uy| {
                for (0..32) |uz| {
                    const sec_i = (ux >> 4) * 4 + (uy >> 4) * 2 + (uz >> 4);
                    const actual = readSectionNibble(&lights[sec_i], @intCast(ux & 15), @intCast(uy & 15), @intCast(uz & 15));
                    const expected = oracle[(ux * 32 + uy) * 32 + uz];
                    try std.testing.expectEqual(expected, actual);
                }
            }
        }
    }
}
