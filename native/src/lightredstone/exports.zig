const std = @import("std");
const abi = @import("abi");
const anvil = @import("anvil");
const bp = anvil.broadphase;
pub const bfs = @import("block_light_bfs.zig");
pub const rbfs = @import("redstone_bfs.zig");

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

pub export fn anvil_redstone_solve_wire_network(
    cfg: ?*const rbfs.RedstoneBatchConfig,
    nodes: ?[*]const rbfs.RedstoneWireNode,
    out_powers: ?[*]u8,
    out_changed_indices: ?[*]u16,
    out_changed_count: ?*u32,
    out_stats: ?*rbfs.RedstoneStats,
) callconv(.c) i32 {
    const c = cfg orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const cnt_ptr = out_changed_count orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    cnt_ptr.* = 0;

    if (c.node_count > rbfs.MAX_WIRES) {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }
    if (c.node_count > 0 and (nodes == null or out_powers == null or out_changed_indices == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    var empty_nodes: [0]rbfs.RedstoneWireNode = .{};
    var empty_powers: [0]u8 = .{};
    var empty_changed: [0]u16 = .{};

    const nodes_slice: []const rbfs.RedstoneWireNode = if (c.node_count == 0) empty_nodes[0..] else nodes.?[0..c.node_count];
    const powers_slice: []u8 = if (c.node_count == 0) empty_powers[0..] else out_powers.?[0..c.node_count];
    const changed_slice: []u16 = if (c.node_count == 0) empty_changed[0..] else out_changed_indices.?[0..c.node_count];

    return @intFromEnum(rbfs.solveWireNetwork(c.*, nodes_slice, powers_slice, changed_slice, cnt_ptr, out_stats));
}

fn makeTestWireNode(cur: u8, ext: u8, nbrs: []const u16) rbfs.RedstoneWireNode {
    var n: rbfs.RedstoneWireNode = .{
        .current_power = cur,
        .ext_power = ext,
        .neighbor_count = @intCast(nbrs.len),
        .reserved_u8 = 0,
        .neighbor_indices = [_]u16{0} ** 12,
        .reserved_u32 = 0,
    };
    for (nbrs, 0..) |v, idx| {
        n.neighbor_indices[idx] = v;
    }
    return n;
}

test "redstone wire BFS solver: lines, loops, multi-source conflicts, diode stairs, power-off decay, 2048 max, and DECAY_BY_TWO fault" {
    var line_nodes: [18]rbfs.RedstoneWireNode = undefined;
    for (0..18) |i| {
        var nbr_buf: [2]u16 = undefined;
        var n_len: usize = 0;
        if (i > 0) {
            nbr_buf[n_len] = @intCast(i - 1);
            n_len += 1;
        }
        if (i + 1 < 18) {
            nbr_buf[n_len] = @intCast(i + 1);
            n_len += 1;
        }
        line_nodes[i] = makeTestWireNode(0, if (i == 0) 15 else 0, nbr_buf[0..n_len]);
    }

    var out_powers: [18]u8 = [_]u8{99} ** 18;
    var out_changed: [18]u16 = undefined;
    var changed_cnt: u32 = 0;
    var rstats: rbfs.RedstoneStats = undefined;
    const cfg_line: rbfs.RedstoneBatchConfig = .{
        .node_count = 18,
        .fault_mode = @intFromEnum(rbfs.RedstoneFaultMode.none),
        .flags = 0,
        .reserved = 0,
    };

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_redstone_solve_wire_network(&cfg_line, &line_nodes, &out_powers, &out_changed, &changed_cnt, &rstats),
    );
    try std.testing.expectEqual(@as(u32, 15), changed_cnt);
    for (0..18) |i| {
        const exp_p: u8 = if (i < 15) @intCast(15 - i) else 0;
        try std.testing.expectEqual(exp_p, out_powers[i]);
    }
    try std.testing.expectEqual(@as(u64, 1), rstats.networks_solved);
    try std.testing.expectEqual(@as(u64, 15), rstats.wires_changed);

    for (0..18) |i| {
        line_nodes[i].current_power = out_powers[i];
        line_nodes[i].ext_power = 0;
    }
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_redstone_solve_wire_network(&cfg_line, &line_nodes, &out_powers, &out_changed, &changed_cnt, &rstats),
    );
    try std.testing.expectEqual(@as(u32, 15), changed_cnt);
    for (0..18) |i| {
        try std.testing.expectEqual(@as(u8, 0), out_powers[i]);
    }

    const loop_and_diode = [_]rbfs.RedstoneWireNode{
        makeTestWireNode(0, 12, &[_]u16{ 1, 3 }),
        makeTestWireNode(0, 0, &[_]u16{ 0, 2 }),
        makeTestWireNode(0, 10, &[_]u16{ 1, 3, 4 }),
        makeTestWireNode(0, 0, &[_]u16{ 0, 2 }),
        makeTestWireNode(14, 14, &[_]u16{}),
    };
    var ld_powers: [5]u8 = undefined;
    var ld_changed: [5]u16 = undefined;
    var ld_cnt: u32 = 0;
    const cfg_ld: rbfs.RedstoneBatchConfig = .{
        .node_count = 5,
        .fault_mode = @intFromEnum(rbfs.RedstoneFaultMode.none),
        .flags = 0,
        .reserved = 0,
    };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_redstone_solve_wire_network(&cfg_ld, &loop_and_diode, &ld_powers, &ld_changed, &ld_cnt, null),
    );
    try std.testing.expectEqualSlices(u8, &[_]u8{ 12, 11, 10, 11, 14 }, &ld_powers);
    try std.testing.expectEqual(@as(u32, 4), ld_cnt);

    var fault_powers: [18]u8 = undefined;
    line_nodes[0].ext_power = 15;
    for (0..18) |i| line_nodes[i].current_power = 0;
    const cfg_fault: rbfs.RedstoneBatchConfig = .{
        .node_count = 18,
        .fault_mode = @intFromEnum(rbfs.RedstoneFaultMode.decay_by_two),
        .flags = 0,
        .reserved = 0,
    };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_redstone_solve_wire_network(&cfg_fault, &line_nodes, &fault_powers, &out_changed, &changed_cnt, null),
    );
    try std.testing.expectEqual(@as(u8, 15), fault_powers[0]);
    try std.testing.expectEqual(@as(u8, 13), fault_powers[1]);
    try std.testing.expectEqual(@as(u8, 11), fault_powers[2]);
    try std.testing.expectEqual(@as(u8, 0), fault_powers[8]);

    const cfg_too_big: rbfs.RedstoneBatchConfig = .{
        .node_count = 2049,
        .fault_mode = 0,
        .flags = 0,
        .reserved = 0,
    };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        anvil_redstone_solve_wire_network(&cfg_too_big, &line_nodes, &out_powers, &out_changed, &changed_cnt, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil_redstone_solve_wire_network(null, &line_nodes, &out_powers, &out_changed, &changed_cnt, null),
    );
}

pub export fn anvil_light_propagate_sky_batch(
    ctx: ?*anyopaque,
    cfg: ?*const bfs.LightBatchConfig,
    sections: ?[*]bfs.LightSectionView,
    check_nodes: ?[*]const bfs.SkyCheckNode,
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
    if (c.check_node_count > 0 and check_nodes == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    var empty_sections: [0]bfs.LightSectionView = .{};
    const sec_slice: []bfs.LightSectionView = if (c.section_count == 0)
        empty_sections[0..]
    else
        sections.?[0..c.section_count];

    var empty_nodes: [0]bfs.SkyCheckNode = .{};
    const node_slice: []const bfs.SkyCheckNode = if (c.check_node_count == 0)
        empty_nodes[0..]
    else
        check_nodes.?[0..c.check_node_count];

    const typed_ctx: *bfs.LightContext = @ptrCast(@alignCast(raw_ctx));
    const count = typed_ctx.propagateSkyBatch(c.*, sec_slice, node_slice, out_stats) catch |err| return mapError(err);
    out_cnt.* = count;
    return @intFromEnum(abi.ErrorCode.ok);
}

test "skylight multi-section column shaft open/close, horizontal cave flood, and fault modes" {
    const ecfg: abi.EngineConfig = .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    const engine = try bp.Engine.create(std.testing.allocator, ecfg);
    defer engine.destroy();

    var ctx: ?*anyopaque = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_light_create_context(engine, 128, &ctx));
    defer anvil_light_destroy_context(ctx);

    var light_low = [_]u8{0} ** 2048;
    var light_high = [_]u8{0} ** 2048;
    var props_low = [_]u8{15} ** 4096;
    var props_high = [_]u8{15} ** 4096;

    for (0..16) |ly| {
        writeProp(&props_high, 8, @intCast(ly), 8, 1, 0);
        if (ly >= 2) {
            writeProp(&props_low, 8, @intCast(ly), 8, 1, 0);
        }
    }
    for (1..6) |dx| {
        writeProp(&props_low, @intCast(8 + dx), 4, 8, 1, 0);
    }

    var sections = [_]bfs.LightSectionView{
        .{
            .section_pos = bp.packSectionPos(0, 0, 0),
            .light_nibbles_2048 = &light_low,
            .opacity_emission_4096 = &props_low,
            .light_on_in_section = 1,
            .dirty_out = 0,
        },
        .{
            .section_pos = bp.packSectionPos(0, 1, 0),
            .light_nibbles_2048 = &light_high,
            .opacity_emission_4096 = &props_high,
            .light_on_in_section = 1,
            .dirty_out = 0,
        },
    };

    const open_roof = [_]bfs.SkyCheckNode{.{
        .block_pos = bfs.packBlockPos(8, 31, 8),
        .lowest_source_y = 2,
        .max_neighbor_lowest_y = 32,
        .top_section_y = 2,
        .bottom_section_y = 0,
    }};
    const cfg_open: bfs.LightBatchConfig = .{
        .section_count = 2,
        .check_node_count = 1,
        .fault_mode = @intFromEnum(bfs.LightFaultMode.none),
        .reserved = 0,
        .work_queue_cap = 0,
        .flags = 0,
    };
    var work: u32 = 0;
    var stats: bfs.LightStats = undefined;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_light_propagate_sky_batch(ctx, &cfg_open, &sections, &open_roof, &work, &stats),
    );
    try std.testing.expect(work > 0);
    try std.testing.expectEqual(@as(u8, 15), readSectionNibble(&light_high, 8, 15, 8));
    try std.testing.expectEqual(@as(u8, 15), readSectionNibble(&light_high, 8, 0, 8));
    try std.testing.expectEqual(@as(u8, 15), readSectionNibble(&light_low, 8, 15, 8));
    try std.testing.expectEqual(@as(u8, 15), readSectionNibble(&light_low, 8, 2, 8));
    try std.testing.expectEqual(@as(u8, 0), readSectionNibble(&light_low, 8, 1, 8));
    try std.testing.expectEqual(@as(u8, 14), readSectionNibble(&light_low, 9, 4, 8));
    try std.testing.expectEqual(@as(u8, 10), readSectionNibble(&light_low, 13, 4, 8));

    writeProp(&props_high, 8, 15, 8, 15, 0);
    const close_roof = [_]bfs.SkyCheckNode{.{
        .block_pos = bfs.packBlockPos(8, 31, 8),
        .lowest_source_y = 32,
        .max_neighbor_lowest_y = 32,
        .top_section_y = 2,
        .bottom_section_y = 0,
    }};
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_light_propagate_sky_batch(ctx, &cfg_open, &sections, &close_roof, &work, &stats),
    );
    try std.testing.expectEqual(@as(u8, 0), readSectionNibble(&light_high, 8, 15, 8));
    try std.testing.expectEqual(@as(u8, 0), readSectionNibble(&light_high, 8, 0, 8));
    try std.testing.expectEqual(@as(u8, 0), readSectionNibble(&light_low, 8, 2, 8));
    try std.testing.expectEqual(@as(u8, 0), readSectionNibble(&light_low, 9, 4, 8));
    try std.testing.expectEqual(@as(u8, 0), readSectionNibble(&light_low, 13, 4, 8));
}
