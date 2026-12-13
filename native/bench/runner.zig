const std = @import("std");
const Io = std.Io;
const abi = @import("abi");
const anvil = @import("anvil");
const c_api = @import("c_api");
const bp = anvil.broadphase;

const ENTITY_COUNT: u32 = 1024;
const QUERY_COUNT: usize = 1024;
const WARMUP_PAIRS: usize = 3;
const MEASURED_PAIRS: usize = 7;

const ScalarSection = struct {
    key: i64,
    slots: std.ArrayListUnmanaged(u32) = .empty,
};

fn findOrInsertScalarSection(gpa: std.mem.Allocator, list: *std.ArrayListUnmanaged(ScalarSection), key: i64) !*ScalarSection {
    var lo: usize = 0;
    var hi: usize = list.items.len;
    while (lo < hi) {
        const mid = lo + (hi - lo) / 2;
        if (list.items[mid].key < key) {
            lo = mid + 1;
        } else {
            hi = mid;
        }
    }
    if (lo < list.items.len and list.items[lo].key == key) {
        return &list.items[lo];
    }
    try list.insert(gpa, lo, .{ .key = key });
    return &list.items[lo];
}

fn runScalarReference(
    sections: []const ScalarSection,
    min_x: []const f64,
    min_y: []const f64,
    min_z: []const f64,
    max_x: []const f64,
    max_y: []const f64,
    max_z: []const f64,
    type_mask: []const u64,
    query: abi.Aabb,
    req_mask: u64,
    out: []u32,
) u32 {
    const bounds = switch (bp.classifyQueryBox(query)) {
        .valid => |r| r,
        else => return 0,
    };
    const lo_key = bp.packSectionPos(bounds.min_x, 0, 0);
    const hi_key = bp.packSectionPos(bounds.max_x, -1, -1);

    var count: u32 = 0;
    for (sections) |sec| {
        if (sec.key < lo_key) continue;
        if (sec.key > hi_key) break;
        const sy = bp.unpackSectionY(sec.key);
        const sz = bp.unpackSectionZ(sec.key);
        if (sy < bounds.min_y or sy > bounds.max_y or sz < bounds.min_z or sz > bounds.max_z) continue;

        for (sec.slots.items) |slot| {
            if (req_mask != 0 and (type_mask[slot] & req_mask) == 0) continue;
            if (min_x[slot] < query.max_x and max_x[slot] > query.min_x and
                min_y[slot] < query.max_y and max_y[slot] > query.min_y and
                min_z[slot] < query.max_z and max_z[slot] > query.min_z)
            {
                out[count] = slot;
                count += 1;
            }
        }
    }
    return count;
}

fn rollingSlotsHash(acc_in: u64, slots: []const u32) u64 {
    var acc = acc_in *% 31 +% @as(u64, slots.len);
    for (slots) |s| {
        acc = acc *% 31 +% @as(u64, s);
    }
    return acc;
}

pub fn main(init: std.process.Init) !u8 {
    const gpa = init.gpa;
    const io = init.io;
    const SIMD_ALIGN: std.mem.Alignment = .@"64";

    const control_buf = try gpa.alignedAlloc(abi.ControlHeader, SIMD_ALIGN, 1);
    defer gpa.free(control_buf);
    control_buf[0] = .{
        .dirty_flag = 0,
        .fault_mode = 0,
        .reserved = .{ 0, 0, 0, 0, 0, 0, 0 },
    };

    const dirty_words = try gpa.alignedAlloc(u64, SIMD_ALIGN, ENTITY_COUNT / 64);
    defer gpa.free(dirty_words);
    @memset(dirty_words, 0);

    const min_x = try gpa.alignedAlloc(f64, SIMD_ALIGN, ENTITY_COUNT);
    defer gpa.free(min_x);
    const min_y = try gpa.alignedAlloc(f64, SIMD_ALIGN, ENTITY_COUNT);
    defer gpa.free(min_y);
    const min_z = try gpa.alignedAlloc(f64, SIMD_ALIGN, ENTITY_COUNT);
    defer gpa.free(min_z);
    const max_x = try gpa.alignedAlloc(f64, SIMD_ALIGN, ENTITY_COUNT);
    defer gpa.free(max_x);
    const max_y = try gpa.alignedAlloc(f64, SIMD_ALIGN, ENTITY_COUNT);
    defer gpa.free(max_y);
    const max_z = try gpa.alignedAlloc(f64, SIMD_ALIGN, ENTITY_COUNT);
    defer gpa.free(max_z);
    const type_mask = try gpa.alignedAlloc(u64, SIMD_ALIGN, ENTITY_COUNT);
    defer gpa.free(type_mask);

    var prng = std.Random.DefaultPrng.init(0xA471_2604_BEEF_CAFE);
    const rng = prng.random();

    const ecfg: abi.EngineConfig = .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    var engine: ?*bp.Engine = null;
    if (c_api.anvil_engine_create(&ecfg, &engine) != 0) return 1;
    defer c_api.anvil_engine_destroy(engine);

    const wcfg: abi.WorldConfig = .{ .initial_entity_cap = ENTITY_COUNT, .initial_section_cap = 128 };
    var world: ?*bp.World = null;
    if (c_api.anvil_world_create(engine, &wcfg, &world) != 0) return 1;
    defer c_api.anvil_world_destroy(world);

    const view: abi.SoaView = .{
        .control = &control_buf[0],
        .dirty_words = dirty_words.ptr,
        .min_x = min_x.ptr,
        .min_y = min_y.ptr,
        .min_z = min_z.ptr,
        .max_x = max_x.ptr,
        .max_y = max_y.ptr,
        .max_z = max_z.ptr,
        .type_mask = type_mask.ptr,
        .capacity = ENTITY_COUNT,
        .dirty_words_len = ENTITY_COUNT / 64,
    };
    if (c_api.anvil_world_bind_soa(world, &view) != 0) return 1;

    var scalar_sections: std.ArrayListUnmanaged(ScalarSection) = .empty;
    defer {
        for (scalar_sections.items) |*s| s.slots.deinit(gpa);
        scalar_sections.deinit(gpa);
    }

    for (0..ENTITY_COUNT) |i| {
        const cx = rng.float(f64) * 64.0 - 32.0;
        const cy = 64.0 + rng.float(f64) * 16.0;
        const cz = rng.float(f64) * 64.0 - 32.0;
        const hw = 0.3 + rng.float(f64) * 0.4;
        const hh = 0.9 + rng.float(f64) * 1.0;

        min_x[i] = cx - hw;
        max_x[i] = cx + hw;
        min_y[i] = cy;
        max_y[i] = cy + hh;
        min_z[i] = cz - hw;
        max_z[i] = cz + hw;
        type_mask[i] = @as(u64, 1) << @as(u6, @intCast(i % 4));

        const sx: i32 = @as(i32, @intFromFloat(@floor(cx))) >> 4;
        const sy: i32 = @as(i32, @intFromFloat(@floor(cy))) >> 4;
        const sz: i32 = @as(i32, @intFromFloat(@floor(cz))) >> 4;
        const key = bp.packSectionPos(sx, sy, sz);

        if (c_api.anvil_world_section_add_entity(world, key, 1, @intCast(i)) != 0) return 1;
        const ssec = try findOrInsertScalarSection(gpa, &scalar_sections, key);
        try ssec.slots.append(gpa, @intCast(i));
    }

    const queries = try gpa.alloc(abi.Aabb, QUERY_COUNT);
    defer gpa.free(queries);
    const masks = try gpa.alloc(u64, QUERY_COUNT);
    defer gpa.free(masks);

    for (0..QUERY_COUNT) |q| {
        const qx = rng.float(f64) * 64.0 - 32.0;
        const qy = 64.0 + rng.float(f64) * 16.0;
        const qz = rng.float(f64) * 64.0 - 32.0;
        const r = 2.0 + rng.float(f64) * 10.0;
        queries[q] = .{
            .min_x = qx - r,
            .min_y = qy - r,
            .min_z = qz - r,
            .max_x = qx + r,
            .max_y = qy + r,
            .max_z = qz + r,
        };
        masks[q] = if (q % 3 == 0) 0 else (@as(u64, 1) << @as(u6, @intCast(q % 4)));
    }

    const ref_out = try gpa.alloc(u32, ENTITY_COUNT);
    defer gpa.free(ref_out);
    const simd_out = try gpa.alloc(u32, ENTITY_COUNT);
    defer gpa.free(simd_out);

    for (0..QUERY_COUNT) |q| {
        const ref_cnt = runScalarReference(
            scalar_sections.items,
            min_x,
            min_y,
            min_z,
            max_x,
            max_y,
            max_z,
            type_mask,
            queries[q],
            masks[q],
            ref_out,
        );
        var simd_cnt: u32 = 0;
        const rc = c_api.anvil_world_query_aabb(world, &queries[q], masks[q], simd_out.ptr, ENTITY_COUNT, &simd_cnt, null);
        if (rc != 0 or ref_cnt != simd_cnt or !std.mem.eql(u32, ref_out[0..ref_cnt], simd_out[0..simd_cnt])) {
            return 2;
        }
    }

    var scalar_ns: [MEASURED_PAIRS]u64 = undefined;
    var simd_ns: [MEASURED_PAIRS]u64 = undefined;
    var total_stats: abi.QueryStats = .{
        .queries_executed = 0,
        .dirty_slots_flushed = 0,
        .sections_visited = 0,
        .simd_vectors_evaluated = 0,
        .entities_tested = 0,
        .intersections_emitted = 0,
    };
    var checksum_a: u64 = 0;
    var checksum_b: u64 = 0;
    var errors: usize = 0;

    const total_pairs = WARMUP_PAIRS + MEASURED_PAIRS;
    for (0..total_pairs) |pair| {
        var da: i96 = 0;
        var db: i96 = 0;
        var hash_a: u64 = 1;
        var hash_b: u64 = 1;
        var run_stats: abi.QueryStats = .{
            .queries_executed = 0,
            .dirty_slots_flushed = 0,
            .sections_visited = 0,
            .simd_vectors_evaluated = 0,
            .entities_tested = 0,
            .intersections_emitted = 0,
        };

        if (pair % 2 == 0) {
            const ta0 = Io.Clock.awake.now(io);
            for (0..QUERY_COUNT) |q| {
                const c = runScalarReference(
                    scalar_sections.items,
                    min_x,
                    min_y,
                    min_z,
                    max_x,
                    max_y,
                    max_z,
                    type_mask,
                    queries[q],
                    masks[q],
                    ref_out,
                );
                hash_a = rollingSlotsHash(hash_a, ref_out[0..c]);
            }
            const ta1 = Io.Clock.awake.now(io);
            da = ta0.durationTo(ta1).toNanoseconds();

            const tb0 = Io.Clock.awake.now(io);
            for (0..QUERY_COUNT) |q| {
                var c: u32 = 0;
                var q_stats: abi.QueryStats = undefined;
                const rc = c_api.anvil_world_query_aabb(world, &queries[q], masks[q], simd_out.ptr, ENTITY_COUNT, &c, &q_stats);
                if (rc != 0) errors += 1;
                hash_b = rollingSlotsHash(hash_b, simd_out[0..c]);
                run_stats.queries_executed += q_stats.queries_executed;
                run_stats.sections_visited += q_stats.sections_visited;
                run_stats.simd_vectors_evaluated += q_stats.simd_vectors_evaluated;
                run_stats.entities_tested += q_stats.entities_tested;
                run_stats.intersections_emitted += q_stats.intersections_emitted;
            }
            const tb1 = Io.Clock.awake.now(io);
            db = tb0.durationTo(tb1).toNanoseconds();
        } else {
            const tb0 = Io.Clock.awake.now(io);
            for (0..QUERY_COUNT) |q| {
                var c: u32 = 0;
                var q_stats: abi.QueryStats = undefined;
                const rc = c_api.anvil_world_query_aabb(world, &queries[q], masks[q], simd_out.ptr, ENTITY_COUNT, &c, &q_stats);
                if (rc != 0) errors += 1;
                hash_b = rollingSlotsHash(hash_b, simd_out[0..c]);
                run_stats.queries_executed += q_stats.queries_executed;
                run_stats.sections_visited += q_stats.sections_visited;
                run_stats.simd_vectors_evaluated += q_stats.simd_vectors_evaluated;
                run_stats.entities_tested += q_stats.entities_tested;
                run_stats.intersections_emitted += q_stats.intersections_emitted;
            }
            const tb1 = Io.Clock.awake.now(io);
            db = tb0.durationTo(tb1).toNanoseconds();

            const ta0 = Io.Clock.awake.now(io);
            for (0..QUERY_COUNT) |q| {
                const c = runScalarReference(
                    scalar_sections.items,
                    min_x,
                    min_y,
                    min_z,
                    max_x,
                    max_y,
                    max_z,
                    type_mask,
                    queries[q],
                    masks[q],
                    ref_out,
                );
                hash_a = rollingSlotsHash(hash_a, ref_out[0..c]);
            }
            const ta1 = Io.Clock.awake.now(io);
            da = ta0.durationTo(ta1).toNanoseconds();
        }

        if (hash_a != hash_b) errors += 1;
        checksum_a +%= hash_a;
        checksum_b +%= hash_b;

        if (pair >= WARMUP_PAIRS) {
            const idx = pair - WARMUP_PAIRS;
            scalar_ns[idx] = if (da > 0) @intCast(da) else 1;
            simd_ns[idx] = if (db > 0) @intCast(db) else 1;
            if (idx == MEASURED_PAIRS - 1) total_stats = run_stats;
        }
    }

    std.mem.sort(u64, &scalar_ns, {}, std.sort.asc(u64));
    std.mem.sort(u64, &simd_ns, {}, std.sort.asc(u64));

    const med_a_us = @as(f64, @floatFromInt(scalar_ns[MEASURED_PAIRS / 2])) / 1000.0;
    const min_a_us = @as(f64, @floatFromInt(scalar_ns[0])) / 1000.0;
    const max_a_us = @as(f64, @floatFromInt(scalar_ns[MEASURED_PAIRS - 1])) / 1000.0;

    const med_b_us = @as(f64, @floatFromInt(simd_ns[MEASURED_PAIRS / 2])) / 1000.0;
    const min_b_us = @as(f64, @floatFromInt(simd_ns[0])) / 1000.0;
    const max_b_us = @as(f64, @floatFromInt(simd_ns[MEASURED_PAIRS - 1])) / 1000.0;

    var out_buf: [1024]u8 = undefined;
    var stdout = Io.File.Writer.init(.stdout(), io, &out_buf);
    try stdout.interface.print(
        "anvil-bench entities={d} queries={d} pairs={d} errors={d} checksum_match={}\n" ++
            "scalar_us: median={d:.2} range=[{d:.2}, {d:.2}]\n" ++
            "simd_us:   median={d:.2} range=[{d:.2}, {d:.2}] speedup={d:.2}x\n" ++
            "stats: queries={d} sections={d} simd_vecs={d} entities_tested={d} hits={d}\n",
        .{
            ENTITY_COUNT,
            QUERY_COUNT,
            MEASURED_PAIRS,
            errors,
            checksum_a == checksum_b,
            med_a_us,
            min_a_us,
            max_a_us,
            med_b_us,
            min_b_us,
            max_b_us,
            med_a_us / med_b_us,
            total_stats.queries_executed,
            total_stats.sections_visited,
            total_stats.simd_vectors_evaluated,
            total_stats.entities_tested,
            total_stats.intersections_emitted,
        },
    );
    try stdout.interface.flush();

    return if (errors == 0 and checksum_a == checksum_b) 0 else 3;
}
