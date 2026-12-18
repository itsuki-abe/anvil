const std = @import("std");
const Allocator = std.mem.Allocator;
const abi = @import("abi");
const anvil = @import("anvil");
const bp = anvil.broadphase;

pub const LightError = bp.BroadphaseError;

pub const LightFaultMode = enum(u32) {
    none = 0,
    wrong_attenuation = 1,
    skip_decrease_requeue = 2,

    pub fn fromRaw(raw: u32) ?LightFaultMode {
        return switch (raw) {
            0 => .none,
            1 => .wrong_attenuation,
            2 => .skip_decrease_requeue,
            else => null,
        };
    }
};

pub const LightSectionView = extern struct {
    section_pos: i64,
    light_nibbles_2048: ?[*]u8,
    opacity_emission_4096: ?[*]const u8,
    light_on_in_section: u32,
    dirty_out: u32,
};

pub const LightBatchConfig = extern struct {
    section_count: u32,
    check_node_count: u32,
    fault_mode: u32,
    reserved: u32,
    work_queue_cap: u64,
    flags: u64,
};

pub const SkyCheckNode = extern struct {
    block_pos: i64,
    lowest_source_y: i32,
    max_neighbor_lowest_y: i32,
    top_section_y: i32,
    bottom_section_y: i32,
};

pub const LightStats = extern struct {
    batches_executed: u64,
    nodes_checked: u64,
    decrease_steps: u64,
    increase_steps: u64,
    nibbles_written: u64,
};

comptime {
    if (@sizeOf(usize) == 8) {
        std.debug.assert(@sizeOf(LightSectionView) == 32);
        std.debug.assert(@alignOf(LightSectionView) == 8);
        std.debug.assert(@offsetOf(LightSectionView, "section_pos") == 0);
        std.debug.assert(@offsetOf(LightSectionView, "light_nibbles_2048") == 8);
        std.debug.assert(@offsetOf(LightSectionView, "opacity_emission_4096") == 16);
        std.debug.assert(@offsetOf(LightSectionView, "light_on_in_section") == 24);
        std.debug.assert(@offsetOf(LightSectionView, "dirty_out") == 28);
    }

    std.debug.assert(@sizeOf(LightBatchConfig) == 32);
    std.debug.assert(@alignOf(LightBatchConfig) == 8);
    std.debug.assert(@offsetOf(LightBatchConfig, "section_count") == 0);
    std.debug.assert(@offsetOf(LightBatchConfig, "check_node_count") == 4);
    std.debug.assert(@offsetOf(LightBatchConfig, "fault_mode") == 8);
    std.debug.assert(@offsetOf(LightBatchConfig, "reserved") == 12);
    std.debug.assert(@offsetOf(LightBatchConfig, "work_queue_cap") == 16);
    std.debug.assert(@offsetOf(LightBatchConfig, "flags") == 24);


    std.debug.assert(@sizeOf(SkyCheckNode) == 24);
    std.debug.assert(@alignOf(SkyCheckNode) == 8);
    std.debug.assert(@offsetOf(SkyCheckNode, "block_pos") == 0);
    std.debug.assert(@offsetOf(SkyCheckNode, "lowest_source_y") == 8);
    std.debug.assert(@offsetOf(SkyCheckNode, "max_neighbor_lowest_y") == 12);
    std.debug.assert(@offsetOf(SkyCheckNode, "top_section_y") == 16);
    std.debug.assert(@offsetOf(SkyCheckNode, "bottom_section_y") == 20);

    std.debug.assert(@sizeOf(LightStats) == 40);
    std.debug.assert(@alignOf(LightStats) == 8);
    std.debug.assert(@offsetOf(LightStats, "batches_executed") == 0);
    std.debug.assert(@offsetOf(LightStats, "nodes_checked") == 8);
    std.debug.assert(@offsetOf(LightStats, "decrease_steps") == 16);
    std.debug.assert(@offsetOf(LightStats, "increase_steps") == 24);
    std.debug.assert(@offsetOf(LightStats, "nibbles_written") == 32);
}

const MIN_SEC_COORD_XZ: i32 = -2097152;
const MAX_SEC_COORD_XZ: i32 = 2097151;
const MIN_SEC_COORD_Y: i32 = -524288;
const MAX_SEC_COORD_Y: i32 = 524287;

const MAX_SECTIONS_PER_BATCH: u32 = 0x000F_FFFC;
const NEIGHBOR_NOT_STORING: u32 = 0xFFFF_FFFF;
const NEIGHBOR_FALLBACK_REQUIRED: u32 = 0xFFFF_FFFE;
const HASH_EMPTY: u32 = 0xFFFF_FFFF;

const ALL_DIRS_MASK: u32 = 0x3F0;
const FLAG_FROM_EMPTY_SHAPE: u32 = 0x400;
const FLAG_INCREASE_FROM_EMISSION: u32 = 0x800;
const PULL_LIGHT_IN_ENTRY: u32 = ALL_DIRS_MASK | 1;

const DIR_DX = [6]i32{ 0, 0, 0, 0, -1, 1 };
const DIR_DY = [6]i32{ -1, 1, 0, 0, 0, 0 };
const DIR_DZ = [6]i32{ 0, 0, -1, 1, 0, 0 };

const AXIS_MASK = [6]u12{ 0xF00, 0xF00, 0x0F0, 0x0F0, 0x00F, 0x00F };
const BOUNDARY_VAL = [6]u12{ 0x000, 0xF00, 0x000, 0x0F0, 0x000, 0x00F };
const INTERIOR_STEP = [6]i32{ -0x100, 0x100, -0x010, 0x010, -0x001, 0x001 };

fn buildAxisDirtyTable(comptime stride: u5) [16]u32 {
    var table: [16]u32 = undefined;
    for (0..16) |coord| {
        const lo: i32 = if (coord == 0) 0 else 1;
        const hi: i32 = if (coord == 15) 2 else 1;
        var mask: u32 = 0;
        var idx: u32 = 0;
        var ox: i32 = 0;
        while (ox < 3) : (ox += 1) {
            var oy: i32 = 0;
            while (oy < 3) : (oy += 1) {
                var oz: i32 = 0;
                while (oz < 3) : (oz += 1) {
                    const axis_val: i32 = switch (stride) {
                        9 => ox,
                        3 => oy,
                        1 => oz,
                        else => unreachable,
                    };
                    if (axis_val >= lo and axis_val <= hi) {
                        mask |= (@as(u32, 1) << @intCast(idx));
                    }
                    idx += 1;
                }
            }
        }
        table[coord] = mask;
    }
    return table;
}

const X_DIRTY_MASK: [16]u32 = buildAxisDirtyTable(9);
const Y_DIRTY_MASK: [16]u32 = buildAxisDirtyTable(3);
const Z_DIRTY_MASK: [16]u32 = buildAxisDirtyTable(1);

pub inline fn packBlockPos(x: i32, y: i32, z: i32) i64 {
    const ux: u64 = (@as(u64, @bitCast(@as(i64, x))) & 0x3FF_FFFF) << 38;
    const uz: u64 = (@as(u64, @bitCast(@as(i64, z))) & 0x3FF_FFFF) << 12;
    const uy: u64 = (@as(u64, @bitCast(@as(i64, y))) & 0xFFF);
    return @bitCast(ux | uz | uy);
}

pub inline fn unpackBlockX(pos: i64) i32 {
    return @intCast(pos >> 38);
}

pub inline fn unpackBlockZ(pos: i64) i32 {
    const shifted: u64 = @as(u64, @bitCast(pos)) << 26;
    return @intCast(@as(i64, @bitCast(shifted)) >> 38);
}

pub inline fn unpackBlockY(pos: i64) i32 {
    const shifted: u64 = @as(u64, @bitCast(pos)) << 52;
    return @intCast(@as(i64, @bitCast(shifted)) >> 52);
}

inline fn dirBit(dir: u3) u32 {
    return @as(u32, 1) << (@as(u5, dir) + 4);
}

inline fn decreaseAllDirections(level: u8) u32 {
    return ALL_DIRS_MASK | (@as(u32, level) & 0xF);
}

inline fn decreaseSkipOneDirection(level: u8, skip_dir: u3) u32 {
    return (ALL_DIRS_MASK & ~dirBit(skip_dir)) | (@as(u32, level) & 0xF);
}

inline fn increaseLightFromEmission(level: u8, from_empty_shape: bool) u32 {
    const shape_bit: u32 = if (from_empty_shape) FLAG_FROM_EMPTY_SHAPE else 0;
    return ALL_DIRS_MASK | FLAG_INCREASE_FROM_EMISSION | shape_bit | (@as(u32, level) & 0xF);
}

inline fn increaseSkipOneDirection(level: u8, from_empty_shape: bool, skip_dir: u3) u32 {
    const shape_bit: u32 = if (from_empty_shape) FLAG_FROM_EMPTY_SHAPE else 0;
    return (ALL_DIRS_MASK & ~dirBit(skip_dir)) | shape_bit | (@as(u32, level) & 0xF);
}

inline fn increaseOnlyOneDirection(level: u8, from_empty_shape: bool, only_dir: u3) u32 {
    const shape_bit: u32 = if (from_empty_shape) FLAG_FROM_EMPTY_SHAPE else 0;
    return dirBit(only_dir) | shape_bit | (@as(u32, level) & 0xF);
}

inline fn packQueueItem(sec_idx: u32, local_idx: u12, entry: u32) u64 {
    const low: u64 = (@as(u64, sec_idx) << 12) | @as(u64, local_idx);
    return (@as(u64, entry) << 32) | low;
}

inline fn getNibble(data: [*]const u8, local_idx: u12) u8 {
    const byte_idx: usize = @as(usize, local_idx) >> 1;
    const shift: u3 = @as(u3, @intCast(local_idx & 1)) << 2;
    return (data[byte_idx] >> shift) & 0xF;
}

inline fn setNibbleAndMarkDirty(sec: *LightSectionView, data: [*]u8, local_idx: u12, level: u8, stats: *LightStats) void {
    const byte_idx: usize = @as(usize, local_idx) >> 1;
    const shift: u3 = @as(u3, @intCast(local_idx & 1)) << 2;
    const clear_mask: u8 = ~(@as(u8, 0xF) << shift);
    data[byte_idx] = (data[byte_idx] & clear_mask) | ((level & 0xF) << shift);

    const lx: usize = @intCast(local_idx & 0xF);
    const lz: usize = @intCast((local_idx >> 4) & 0xF);
    const ly: usize = @intCast((local_idx >> 8) & 0xF);
    sec.dirty_out |= X_DIRTY_MASK[lx] & Y_DIRTY_MASK[ly] & Z_DIRTY_MASK[lz];
    stats.nibbles_written += 1;
}

inline fn getEffectiveEmission(sec: *const LightSectionView, local_idx: u12) u8 {
    if ((sec.light_on_in_section & 1) == 0) return 0;
    const oe_ptr = sec.opacity_emission_4096 orelse return 0;
    return oe_ptr[local_idx] >> 4;
}

inline fn getOpacity(sec: *const LightSectionView, local_idx: u12) u8 {
    const oe_ptr = sec.opacity_emission_4096 orelse return 1;
    const raw = oe_ptr[local_idx] & 0xF;
    return if (raw == 0) 1 else raw;
}

inline fn hashSectionPos(key: i64) usize {
    var x: u64 = @bitCast(key);
    x = (x ^ (x >> 30)) *% 0xbf58476d1ce4e5b9;
    x = (x ^ (x >> 27)) *% 0x94d049bb133111eb;
    x = x ^ (x >> 31);
    return @truncate(x);
}

fn nextPow2AtLeast(min_val: usize, floor_pow2: usize) LightError!usize {
    var cap: usize = floor_pow2;
    while (cap < min_val) {
        cap = std.math.mul(usize, cap, 2) catch return error.OutOfMemory;
    }
    return cap;
}

const RingQueue = struct {
    buf: []u64 = &.{},
    head: usize = 0,
    tail: usize = 0,
    len: usize = 0,

    fn init(gpa: Allocator, initial_cap: usize) LightError!RingQueue {
        const cap = try nextPow2AtLeast(initial_cap, 64);
        const mem = gpa.alloc(u64, cap) catch return error.OutOfMemory;
        return .{
            .buf = mem,
            .head = 0,
            .tail = 0,
            .len = 0,
        };
    }

    fn deinit(self: *RingQueue, gpa: Allocator) void {
        if (self.buf.len > 0) {
            gpa.free(self.buf);
        }
        self.* = .{};
    }

    fn reset(self: *RingQueue) void {
        self.head = 0;
        self.tail = 0;
        self.len = 0;
    }

    fn push(self: *RingQueue, gpa: Allocator, max_cap: u64, item: u64) LightError!void {
        if (max_cap != 0 and @as(u64, self.len) >= max_cap) {
            return error.FallbackRequired;
        }
        if (self.len == self.buf.len) {
            const new_cap = std.math.mul(usize, self.buf.len, 2) catch return error.OutOfMemory;
            const new_buf = gpa.alloc(u64, new_cap) catch return error.OutOfMemory;
            const first_part = self.buf.len - self.head;
            @memcpy(new_buf[0..first_part], self.buf[self.head..self.buf.len]);
            if (self.head > 0) {
                @memcpy(new_buf[first_part..self.buf.len], self.buf[0..self.head]);
            }
            gpa.free(self.buf);
            self.buf = new_buf;
            self.head = 0;
            self.tail = self.len;
        }
        self.buf[self.tail] = item;
        self.tail = (self.tail + 1) & (self.buf.len - 1);
        self.len += 1;
    }

    inline fn pop(self: *RingQueue) ?u64 {
        if (self.len == 0) return null;
        const item = self.buf[self.head];
        self.head = (self.head + 1) & (self.buf.len - 1);
        self.len -= 1;
        return item;
    }
};

pub const LightContext = struct {
    engine: *bp.Engine,
    decrease_queue: RingQueue,
    increase_queue: RingQueue,
    neighbors: [][6]u32 = &.{},
    hash_keys: []i64 = &.{},
    hash_vals: []u32 = &.{},

    pub fn create(engine: *bp.Engine, initial_queue_cap: u32) LightError!*LightContext {
        const cap_req: usize = if (initial_queue_cap == 0) 4096 else @intCast(initial_queue_cap);
        engine.retain();
        errdefer engine.releaseRef();

        const gpa = engine.allocator();
        const self = gpa.create(LightContext) catch return error.OutOfMemory;
        errdefer gpa.destroy(self);

        var dec_q = try RingQueue.init(gpa, cap_req);
        errdefer dec_q.deinit(gpa);
        var inc_q = try RingQueue.init(gpa, cap_req);
        errdefer inc_q.deinit(gpa);

        self.* = .{
            .engine = engine,
            .decrease_queue = dec_q,
            .increase_queue = inc_q,
            .neighbors = &.{},
            .hash_keys = &.{},
            .hash_vals = &.{},
        };
        return self;
    }

    pub fn destroy(self: *LightContext) void {
        const engine = self.engine;
        const gpa = engine.allocator();
        self.decrease_queue.deinit(gpa);
        self.increase_queue.deinit(gpa);
        if (self.neighbors.len > 0) gpa.free(self.neighbors);
        if (self.hash_keys.len > 0) gpa.free(self.hash_keys);
        if (self.hash_vals.len > 0) gpa.free(self.hash_vals);
        gpa.destroy(self);
        engine.releaseRef();
    }

    fn ensureSectionTables(self: *LightContext, gpa: Allocator, section_count: usize) LightError!void {
        if (section_count > self.neighbors.len) {
            const next_n = try nextPow2AtLeast(section_count, 32);
            const new_neighbors = gpa.alloc([6]u32, next_n) catch return error.OutOfMemory;
            if (self.neighbors.len > 0) gpa.free(self.neighbors);
            self.neighbors = new_neighbors;
        }
        const needed_hash = std.math.mul(usize, section_count, 2) catch return error.OutOfMemory;
        const target_hash = try nextPow2AtLeast(needed_hash, 64);
        if (target_hash > self.hash_vals.len) {
            const new_keys = gpa.alloc(i64, target_hash) catch return error.OutOfMemory;
            errdefer gpa.free(new_keys);
            const new_vals = gpa.alloc(u32, target_hash) catch return error.OutOfMemory;
            if (self.hash_keys.len > 0) gpa.free(self.hash_keys);
            if (self.hash_vals.len > 0) gpa.free(self.hash_vals);
            self.hash_keys = new_keys;
            self.hash_vals = new_vals;
        }
    }

    inline fn findSectionIndex(self: *const LightContext, hash_mask: usize, key: i64) ?u32 {
        var slot: usize = hashSectionPos(key) & hash_mask;
        while (true) {
            const val = self.hash_vals[slot];
            if (val == HASH_EMPTY) return null;
            if (self.hash_keys[slot] == key) return val;
            slot = (slot + 1) & hash_mask;
        }
    }

    pub fn propagateBlockBatch(
        self: *LightContext,
        cfg: LightBatchConfig,
        sections: []LightSectionView,
        check_positions: []const i64,
        out_stats: ?*LightStats,
    ) LightError!u32 {
        const fault_mode = LightFaultMode.fromRaw(cfg.fault_mode) orelse return error.InvalidArg;
        if (cfg.reserved != 0 or cfg.flags != 0) return error.InvalidArg;
        if (sections.len > MAX_SECTIONS_PER_BATCH) return error.InvalidArg;

        for (sections) |*sec| {
            if (sec.light_nibbles_2048 == null) return error.InvalidArg;
            sec.dirty_out = 0;
        }

        var local_stats: LightStats = .{
            .batches_executed = 1,
            .nodes_checked = 0,
            .decrease_steps = 0,
            .increase_steps = 0,
            .nibbles_written = 0,
        };

        if (check_positions.len == 0) {
            if (out_stats) |st| st.* = local_stats;
            return 0;
        }

        if (sections.len == 0) {
            return error.FallbackRequired;
        }

        const gpa = self.engine.allocator();
        try self.ensureSectionTables(gpa, sections.len);

        const hash_cap = try nextPow2AtLeast(sections.len * 2, 64);
        const hash_mask = hash_cap - 1;
        @memset(self.hash_vals[0..hash_cap], HASH_EMPTY);

        for (sections, 0..) |sec, idx| {
            var slot: usize = hashSectionPos(sec.section_pos) & hash_mask;
            while (true) {
                const existing = self.hash_vals[slot];
                if (existing == HASH_EMPTY) {
                    self.hash_keys[slot] = sec.section_pos;
                    self.hash_vals[slot] = @intCast(idx);
                    break;
                }
                if (self.hash_keys[slot] == sec.section_pos) {
                    return error.InvalidArg;
                }
                slot = (slot + 1) & hash_mask;
            }
        }

        for (sections, 0..) |sec, idx| {
            const sx = bp.unpackSectionX(sec.section_pos);
            const sy = bp.unpackSectionY(sec.section_pos);
            const sz = bp.unpackSectionZ(sec.section_pos);
            const unstaged_mask: u32 = sec.light_on_in_section >> 1;

            inline for (0..6) |dir| {
                const nx_i64 = @as(i64, sx) + DIR_DX[dir];
                const ny_i64 = @as(i64, sy) + DIR_DY[dir];
                const nz_i64 = @as(i64, sz) + DIR_DZ[dir];
                const missing_code: u32 = if ((unstaged_mask & (@as(u32, 1) << dir)) != 0)
                    NEIGHBOR_FALLBACK_REQUIRED
                else
                    NEIGHBOR_NOT_STORING;

                if (nx_i64 < MIN_SEC_COORD_XZ or nx_i64 > MAX_SEC_COORD_XZ or
                    nz_i64 < MIN_SEC_COORD_XZ or nz_i64 > MAX_SEC_COORD_XZ or
                    ny_i64 < MIN_SEC_COORD_Y or ny_i64 > MAX_SEC_COORD_Y)
                {
                    self.neighbors[idx][dir] = missing_code;
                } else {
                    const adj_key = bp.packSectionPos(@intCast(nx_i64), @intCast(ny_i64), @intCast(nz_i64));
                    self.neighbors[idx][dir] = self.findSectionIndex(hash_mask, adj_key) orelse missing_code;
                }
            }
        }

        self.decrease_queue.reset();
        self.increase_queue.reset();

        errdefer {
            for (sections) |*sec| {
                sec.dirty_out = 0;
            }
        }

        for (check_positions) |bpos| {
            const bx = unpackBlockX(bpos);
            const by = unpackBlockY(bpos);
            const bz = unpackBlockZ(bpos);
            const sec_key = bp.packSectionPos(bx >> 4, by >> 4, bz >> 4);
            const sec_idx = self.findSectionIndex(hash_mask, sec_key) orelse return error.FallbackRequired;

            const lx: u12 = @intCast(bx & 0xF);
            const ly: u12 = @intCast(by & 0xF);
            const lz: u12 = @intCast(bz & 0xF);
            const local_idx: u12 = (ly << 8) | (lz << 4) | lx;

            local_stats.nodes_checked += 1;

            const sec = &sections[sec_idx];
            const data_ptr = sec.light_nibbles_2048.?;
            const emission = getEffectiveEmission(sec, local_idx);
            const stored_level = getNibble(data_ptr, local_idx);

            if (emission < stored_level) {
                setNibbleAndMarkDirty(sec, data_ptr, local_idx, 0, &local_stats);
                try self.decrease_queue.push(gpa, cfg.work_queue_cap, packQueueItem(sec_idx, local_idx, decreaseAllDirections(stored_level)));
            } else {
                try self.decrease_queue.push(gpa, cfg.work_queue_cap, packQueueItem(sec_idx, local_idx, PULL_LIGHT_IN_ENTRY));
            }

            if (emission > 0) {
                try self.increase_queue.push(gpa, cfg.work_queue_cap, packQueueItem(sec_idx, local_idx, increaseLightFromEmission(emission, true)));
            }
        }

        var work_count: u32 = 0;

        while (self.decrease_queue.pop()) |item| {
            work_count +%= 1;
            local_stats.decrease_steps += 1;

            const low: u32 = @truncate(item);
            const entry: u32 = @truncate(item >> 32);
            const sec_idx: u32 = low >> 12;
            const local_idx: u12 = @truncate(low);
            const from_level: u8 = @intCast(entry & 0xF);

            inline for (0..6) |dir_usize| {
                const dir: u3 = @intCast(dir_usize);
                if ((entry & dirBit(dir)) != 0) {
                    var n_sec: u32 = undefined;
                    var n_local: u12 = undefined;
                    if ((local_idx & AXIS_MASK[dir_usize]) == BOUNDARY_VAL[dir_usize]) {
                        n_sec = self.neighbors[sec_idx][dir_usize];
                        n_local = local_idx ^ AXIS_MASK[dir_usize];
                    } else {
                        n_sec = sec_idx;
                        n_local = @intCast(@as(i32, local_idx) + INTERIOR_STEP[dir_usize]);
                    }

                    if (n_sec == NEIGHBOR_FALLBACK_REQUIRED) {
                        return error.FallbackRequired;
                    }
                    if (n_sec != NEIGHBOR_NOT_STORING) {
                        const neighbor_sec = &sections[n_sec];
                        const neighbor_data = neighbor_sec.light_nibbles_2048.?;
                        const neighbor_level = getNibble(neighbor_data, n_local);
                        if (neighbor_level != 0) {
                            const opp_dir: u3 = dir ^ 1;
                            if (neighbor_level < from_level) {
                                const neighbor_emission = getEffectiveEmission(neighbor_sec, n_local);
                                setNibbleAndMarkDirty(neighbor_sec, neighbor_data, n_local, 0, &local_stats);
                                if (neighbor_emission < neighbor_level) {
                                    try self.decrease_queue.push(
                                        gpa,
                                        cfg.work_queue_cap,
                                        packQueueItem(n_sec, n_local, decreaseSkipOneDirection(neighbor_level, opp_dir)),
                                    );
                                }
                                if (neighbor_emission > 0) {
                                    try self.increase_queue.push(
                                        gpa,
                                        cfg.work_queue_cap,
                                        packQueueItem(n_sec, n_local, increaseLightFromEmission(neighbor_emission, true)),
                                    );
                                }
                            } else if (fault_mode != .skip_decrease_requeue) {
                                try self.increase_queue.push(
                                    gpa,
                                    cfg.work_queue_cap,
                                    packQueueItem(n_sec, n_local, increaseOnlyOneDirection(neighbor_level, false, opp_dir)),
                                );
                            }
                        }
                    }
                }
            }
        }

        while (self.increase_queue.pop()) |item| {
            work_count +%= 1;
            local_stats.increase_steps += 1;

            const low: u32 = @truncate(item);
            const entry: u32 = @truncate(item >> 32);
            const sec_idx: u32 = low >> 12;
            const local_idx: u12 = @truncate(low);
            const from_level: u8 = @intCast(entry & 0xF);

            const sec = &sections[sec_idx];
            const data_ptr = sec.light_nibbles_2048.?;
            var stored_level = getNibble(data_ptr, local_idx);

            if ((entry & FLAG_INCREASE_FROM_EMISSION) != 0 and stored_level < from_level) {
                setNibbleAndMarkDirty(sec, data_ptr, local_idx, from_level, &local_stats);
                stored_level = from_level;
            }

            if (stored_level == from_level) {
                inline for (0..6) |dir_usize| {
                    const dir: u3 = @intCast(dir_usize);
                    if ((entry & dirBit(dir)) != 0) {
                        var n_sec: u32 = undefined;
                        var n_local: u12 = undefined;
                        if ((local_idx & AXIS_MASK[dir_usize]) == BOUNDARY_VAL[dir_usize]) {
                            n_sec = self.neighbors[sec_idx][dir_usize];
                            n_local = local_idx ^ AXIS_MASK[dir_usize];
                        } else {
                            n_sec = sec_idx;
                            n_local = @intCast(@as(i32, local_idx) + INTERIOR_STEP[dir_usize]);
                        }

                        if (n_sec == NEIGHBOR_FALLBACK_REQUIRED) {
                            return error.FallbackRequired;
                        }
                        if (n_sec != NEIGHBOR_NOT_STORING) {
                            const neighbor_sec = &sections[n_sec];
                            const neighbor_data = neighbor_sec.light_nibbles_2048.?;
                            const neighbor_stored = getNibble(neighbor_data, n_local);

                            if (@as(i32, from_level) - 1 > @as(i32, neighbor_stored)) {
                                const opacity = getOpacity(neighbor_sec, n_local);
                                const attenuation: i32 = if (fault_mode == .wrong_attenuation) 2 else @intCast(opacity);
                                const new_level_i32: i32 = @as(i32, from_level) - attenuation;
                                if (new_level_i32 > @as(i32, neighbor_stored)) {
                                    const new_level: u8 = @intCast(new_level_i32);
                                    setNibbleAndMarkDirty(neighbor_sec, neighbor_data, n_local, new_level, &local_stats);
                                    if (new_level > 1) {
                                        const opp_dir: u3 = dir ^ 1;
                                        try self.increase_queue.push(
                                            gpa,
                                            cfg.work_queue_cap,
                                            packQueueItem(n_sec, n_local, increaseSkipOneDirection(new_level, true, opp_dir)),
                                        );
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (out_stats) |st| st.* = local_stats;
        return work_count;
    }

    pub fn propagateSkyBatch(
        self: *LightContext,
        cfg: LightBatchConfig,
        sections: []LightSectionView,
        check_nodes: []const SkyCheckNode,
        out_stats: ?*LightStats,
    ) LightError!u32 {
        const fault_mode = LightFaultMode.fromRaw(cfg.fault_mode) orelse return error.InvalidArg;
        if (cfg.reserved != 0 or cfg.flags != 0) return error.InvalidArg;
        if (sections.len > MAX_SECTIONS_PER_BATCH) return error.InvalidArg;

        for (sections) |*sec| {
            if (sec.light_nibbles_2048 == null) return error.InvalidArg;
            sec.dirty_out = 0;
        }

        var local_stats: LightStats = .{
            .batches_executed = 1,
            .nodes_checked = 0,
            .decrease_steps = 0,
            .increase_steps = 0,
            .nibbles_written = 0,
        };

        if (check_nodes.len == 0) {
            if (out_stats) |st| st.* = local_stats;
            return 0;
        }

        if (sections.len == 0) {
            return error.FallbackRequired;
        }

        const gpa = self.engine.allocator();
        try self.ensureSectionTables(gpa, sections.len);

        const hash_cap = try nextPow2AtLeast(sections.len * 2, 64);
        const hash_mask = hash_cap - 1;
        @memset(self.hash_vals[0..hash_cap], HASH_EMPTY);

        for (sections, 0..) |sec, idx| {
            var slot: usize = hashSectionPos(sec.section_pos) & hash_mask;
            while (true) {
                const existing = self.hash_vals[slot];
                if (existing == HASH_EMPTY) {
                    self.hash_keys[slot] = sec.section_pos;
                    self.hash_vals[slot] = @intCast(idx);
                    break;
                }
                if (self.hash_keys[slot] == sec.section_pos) {
                    return error.InvalidArg;
                }
                slot = (slot + 1) & hash_mask;
            }
        }

        for (sections, 0..) |sec, idx| {
            const sx = bp.unpackSectionX(sec.section_pos);
            const sy = bp.unpackSectionY(sec.section_pos);
            const sz = bp.unpackSectionZ(sec.section_pos);
            const unstaged_mask: u32 = sec.light_on_in_section >> 1;

            inline for (0..6) |dir| {
                const nx_i64 = @as(i64, sx) + DIR_DX[dir];
                const ny_i64 = @as(i64, sy) + DIR_DY[dir];
                const nz_i64 = @as(i64, sz) + DIR_DZ[dir];
                const missing_code: u32 = if ((unstaged_mask & (@as(u32, 1) << dir)) != 0)
                    NEIGHBOR_FALLBACK_REQUIRED
                else
                    NEIGHBOR_NOT_STORING;

                if (nx_i64 < MIN_SEC_COORD_XZ or nx_i64 > MAX_SEC_COORD_XZ or
                    nz_i64 < MIN_SEC_COORD_XZ or nz_i64 > MAX_SEC_COORD_XZ or
                    ny_i64 < MIN_SEC_COORD_Y or ny_i64 > MAX_SEC_COORD_Y)
                {
                    self.neighbors[idx][dir] = missing_code;
                } else {
                    const adj_key = bp.packSectionPos(@intCast(nx_i64), @intCast(ny_i64), @intCast(nz_i64));
                    self.neighbors[idx][dir] = self.findSectionIndex(hash_mask, adj_key) orelse missing_code;
                }
            }
        }

        self.decrease_queue.reset();
        self.increase_queue.reset();

        errdefer {
            for (sections) |*sec| {
                sec.dirty_out = 0;
            }
        }

        const dir_up: u3 = 1;
        const remove_top_sky_source_entry: u32 = decreaseAllDirections(15);
        const remove_sky_source_entry: u32 = decreaseSkipOneDirection(15, dir_up);
        const add_sky_source_entry: u32 = increaseSkipOneDirection(15, false, dir_up);

        for (check_nodes) |node| {
            const bx = unpackBlockX(node.block_pos);
            const by = unpackBlockY(node.block_pos);
            const bz = unpackBlockZ(node.block_pos);
            const cx = bx >> 4;
            const sy_seed = by >> 4;
            const cz = bz >> 4;
            if (cx < MIN_SEC_COORD_XZ or cx > MAX_SEC_COORD_XZ or
                cz < MIN_SEC_COORD_XZ or cz > MAX_SEC_COORD_XZ or
                sy_seed < MIN_SEC_COORD_Y or sy_seed > MAX_SEC_COORD_Y)
            {
                return error.FallbackRequired;
            }
            if (node.bottom_section_y < MIN_SEC_COORD_Y or node.top_section_y > MAX_SEC_COORD_Y + 1) {
                return error.FallbackRequired;
            }

            const seed_sec_key = bp.packSectionPos(cx, sy_seed, cz);
            const seed_sec_idx = self.findSectionIndex(hash_mask, seed_sec_key) orelse return error.FallbackRequired;

            const lx: u12 = @intCast(bx & 0xF);
            const ly: u12 = @intCast(by & 0xF);
            const lz: u12 = @intCast(bz & 0xF);
            const local_idx: u12 = (ly << 8) | (lz << 4) | lx;

            local_stats.nodes_checked += 1;

            const seed_sec = &sections[seed_sec_idx];
            const lowest_source_y: i32 = if ((seed_sec.light_on_in_section & 1) != 0)
                node.lowest_source_y
            else
                std.math.maxInt(i32);

            if (lowest_source_y != std.math.maxInt(i32)) {
                const bottom_block_y: i64 = @as(i64, node.bottom_section_y) * 16;

                if (@as(i64, lowest_source_y) > bottom_block_y) {
                    const top_remove_y: i32 = lowest_source_y - 1;
                    var sy: i32 = top_remove_y >> 4;
                    if (sy > MAX_SEC_COORD_Y) {
                        return error.FallbackRequired;
                    }
                    remove_loop: while (sy >= node.bottom_section_y) : (sy -= 1) {
                        const col_sec_key = bp.packSectionPos(cx, sy, cz);
                        const col_sec_idx = self.findSectionIndex(hash_mask, col_sec_key) orelse return error.FallbackRequired;
                        const col_sec = &sections[col_sec_idx];
                        const col_data = col_sec.light_nibbles_2048.?;
                        const sec_base_y: i32 = sy * 16;
                        var cy: i32 = @min(sec_base_y + 15, top_remove_y);
                        while (cy >= sec_base_y) : (cy -= 1) {
                            const c_ly: u12 = @intCast(cy & 0xF);
                            const c_local: u12 = (c_ly << 8) | (lz << 4) | lx;
                            if (getNibble(col_data, c_local) != 15) {
                                break :remove_loop;
                            }
                            setNibbleAndMarkDirty(col_sec, col_data, c_local, 0, &local_stats);
                            const entry: u32 = if (cy == top_remove_y)
                                remove_top_sky_source_entry
                            else
                                remove_sky_source_entry;
                            try self.decrease_queue.push(
                                gpa,
                                cfg.work_queue_cap,
                                packQueueItem(col_sec_idx, c_local, entry),
                            );
                        }
                    }
                }

                const start_y_i64: i64 = @max(@as(i64, lowest_source_y), bottom_block_y);
                if (start_y_i64 > std.math.maxInt(i32) or start_y_i64 < std.math.minInt(i32)) {
                    return error.FallbackRequired;
                }
                const start_y: i32 = @intCast(start_y_i64);
                var add_sy: i32 = start_y >> 4;
                if (add_sy < MIN_SEC_COORD_Y) {
                    return error.FallbackRequired;
                }
                add_loop: while (add_sy < node.top_section_y) : (add_sy += 1) {
                    const col_sec_key = bp.packSectionPos(cx, add_sy, cz);
                    const col_sec_idx = self.findSectionIndex(hash_mask, col_sec_key) orelse return error.FallbackRequired;
                    const col_sec = &sections[col_sec_idx];
                    const col_data = col_sec.light_nibbles_2048.?;
                    const sec_base_y: i32 = add_sy * 16;
                    const sec_max_y: i32 = sec_base_y + 15;
                    var cy: i32 = @max(sec_base_y, start_y);
                    while (cy <= sec_max_y) : (cy += 1) {
                        const c_ly: u12 = @intCast(cy & 0xF);
                        const c_local: u12 = (c_ly << 8) | (lz << 4) | lx;
                        if (getNibble(col_data, c_local) == 15) {
                            break :add_loop;
                        }
                        setNibbleAndMarkDirty(col_sec, col_data, c_local, 15, &local_stats);
                        if (cy < node.max_neighbor_lowest_y or cy == lowest_source_y) {
                            try self.increase_queue.push(
                                gpa,
                                cfg.work_queue_cap,
                                packQueueItem(col_sec_idx, c_local, add_sky_source_entry),
                            );
                        }
                    }
                }
            }

            if (by >= lowest_source_y) {
                try self.decrease_queue.push(
                    gpa,
                    cfg.work_queue_cap,
                    packQueueItem(seed_sec_idx, local_idx, remove_sky_source_entry),
                );
                try self.increase_queue.push(
                    gpa,
                    cfg.work_queue_cap,
                    packQueueItem(seed_sec_idx, local_idx, add_sky_source_entry),
                );
            } else {
                const seed_data = seed_sec.light_nibbles_2048.?;
                const stored_level = getNibble(seed_data, local_idx);
                if (stored_level > 0) {
                    setNibbleAndMarkDirty(seed_sec, seed_data, local_idx, 0, &local_stats);
                    try self.decrease_queue.push(
                        gpa,
                        cfg.work_queue_cap,
                        packQueueItem(seed_sec_idx, local_idx, decreaseAllDirections(stored_level)),
                    );
                } else {
                    try self.decrease_queue.push(
                        gpa,
                        cfg.work_queue_cap,
                        packQueueItem(seed_sec_idx, local_idx, PULL_LIGHT_IN_ENTRY),
                    );
                }
            }
        }

        var work_count: u32 = 0;

        while (self.decrease_queue.pop()) |item| {
            work_count +%= 1;
            local_stats.decrease_steps += 1;

            const low: u32 = @truncate(item);
            const entry: u32 = @truncate(item >> 32);
            const sec_idx: u32 = low >> 12;
            const local_idx: u12 = @truncate(low);
            const from_level: u8 = @intCast(entry & 0xF);

            inline for (0..6) |dir_usize| {
                const dir: u3 = @intCast(dir_usize);
                if ((entry & dirBit(dir)) != 0) {
                    var n_sec: u32 = undefined;
                    var n_local: u12 = undefined;
                    if ((local_idx & AXIS_MASK[dir_usize]) == BOUNDARY_VAL[dir_usize]) {
                        n_sec = self.neighbors[sec_idx][dir_usize];
                        n_local = local_idx ^ AXIS_MASK[dir_usize];
                    } else {
                        n_sec = sec_idx;
                        n_local = @intCast(@as(i32, local_idx) + INTERIOR_STEP[dir_usize]);
                    }

                    if (n_sec == NEIGHBOR_FALLBACK_REQUIRED) {
                        return error.FallbackRequired;
                    }
                    if (n_sec != NEIGHBOR_NOT_STORING) {
                        const neighbor_sec = &sections[n_sec];
                        const neighbor_data = neighbor_sec.light_nibbles_2048.?;
                        const neighbor_level = getNibble(neighbor_data, n_local);
                        if (neighbor_level != 0) {
                            const opp_dir: u3 = dir ^ 1;
                            if (neighbor_level < from_level) {
                                setNibbleAndMarkDirty(neighbor_sec, neighbor_data, n_local, 0, &local_stats);
                                try self.decrease_queue.push(
                                    gpa,
                                    cfg.work_queue_cap,
                                    packQueueItem(n_sec, n_local, decreaseSkipOneDirection(neighbor_level, opp_dir)),
                                );
                            } else if (fault_mode != .skip_decrease_requeue) {
                                try self.increase_queue.push(
                                    gpa,
                                    cfg.work_queue_cap,
                                    packQueueItem(n_sec, n_local, increaseOnlyOneDirection(neighbor_level, false, opp_dir)),
                                );
                            }
                        }
                    }
                }
            }
        }

        while (self.increase_queue.pop()) |item| {
            work_count +%= 1;
            local_stats.increase_steps += 1;

            const low: u32 = @truncate(item);
            const entry: u32 = @truncate(item >> 32);
            const sec_idx: u32 = low >> 12;
            const local_idx: u12 = @truncate(low);
            const from_level: u8 = @intCast(entry & 0xF);

            const sec = &sections[sec_idx];
            const data_ptr = sec.light_nibbles_2048.?;
            var stored_level = getNibble(data_ptr, local_idx);

            if ((entry & FLAG_INCREASE_FROM_EMISSION) != 0 and stored_level < from_level) {
                setNibbleAndMarkDirty(sec, data_ptr, local_idx, from_level, &local_stats);
                stored_level = from_level;
            }

            if (stored_level == from_level) {
                inline for (0..6) |dir_usize| {
                    const dir: u3 = @intCast(dir_usize);
                    if ((entry & dirBit(dir)) != 0) {
                        var n_sec: u32 = undefined;
                        var n_local: u12 = undefined;
                        if ((local_idx & AXIS_MASK[dir_usize]) == BOUNDARY_VAL[dir_usize]) {
                            n_sec = self.neighbors[sec_idx][dir_usize];
                            n_local = local_idx ^ AXIS_MASK[dir_usize];
                        } else {
                            n_sec = sec_idx;
                            n_local = @intCast(@as(i32, local_idx) + INTERIOR_STEP[dir_usize]);
                        }

                        if (n_sec == NEIGHBOR_FALLBACK_REQUIRED) {
                            return error.FallbackRequired;
                        }
                        if (n_sec != NEIGHBOR_NOT_STORING) {
                            const neighbor_sec = &sections[n_sec];
                            const neighbor_data = neighbor_sec.light_nibbles_2048.?;
                            const neighbor_stored = getNibble(neighbor_data, n_local);

                            if (@as(i32, from_level) - 1 > @as(i32, neighbor_stored)) {
                                const opacity = getOpacity(neighbor_sec, n_local);
                                const attenuation: i32 = if (fault_mode == .wrong_attenuation) 2 else @intCast(opacity);
                                const new_level_i32: i32 = @as(i32, from_level) - attenuation;
                                if (new_level_i32 > @as(i32, neighbor_stored)) {
                                    const new_level: u8 = @intCast(new_level_i32);
                                    setNibbleAndMarkDirty(neighbor_sec, neighbor_data, n_local, new_level, &local_stats);
                                    if (new_level > 1) {
                                        const opp_dir: u3 = dir ^ 1;
                                        try self.increase_queue.push(
                                            gpa,
                                            cfg.work_queue_cap,
                                            packQueueItem(n_sec, n_local, increaseSkipOneDirection(new_level, true, opp_dir)),
                                        );
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (out_stats) |st| st.* = local_stats;
        return work_count;
    }
};
