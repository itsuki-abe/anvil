const std = @import("std");
const builtin = @import("builtin");
const Allocator = std.mem.Allocator;
const Alignment = std.mem.Alignment;
const abi = @import("abi");
const avx2_kernels = @import("avx2_kernels");
const cpu_features = @import("cpu_features.zig");

pub const BroadphaseError = error{
    InvalidArg,
    AbiMismatch,
    OutOfMemory,
    BufferTooSmall,
    FallbackRequired,
};

pub const MIN_SECTION_X: i32 = -2097152;
pub const MAX_SECTION_X: i32 = 2097150;
pub const MIN_SECTION_Z: i32 = -2097152;
pub const MAX_SECTION_Z: i32 = 2097151;
pub const MIN_SECTION_Y: i32 = -524288;
pub const MAX_SECTION_Y: i32 = 524287;

const MIN_BLOCK_X_F64: f64 = -33554432.0;
const MAX_BLOCK_X_F64: f64 = 33554415.0;
const MIN_BLOCK_Z_F64: f64 = -33554432.0;
const MAX_BLOCK_Z_F64: f64 = 33554431.0;
const MIN_BLOCK_Y_F64: f64 = -8388608.0;
const MAX_BLOCK_Y_F64: f64 = 8388607.0;

const SIMD_ALIGN: Alignment = .@"64";

pub inline fn packSectionPos(x: i32, y: i32, z: i32) i64 {
    const ux: u64 = (@as(u64, @bitCast(@as(i64, x))) & 0x3F_FFFF) << 42;
    const uz: u64 = (@as(u64, @bitCast(@as(i64, z))) & 0x3F_FFFF) << 20;
    const uy: u64 = (@as(u64, @bitCast(@as(i64, y))) & 0xF_FFFF);
    return @bitCast(ux | uz | uy);
}

pub inline fn unpackSectionX(key: i64) i32 {
    return @intCast(key >> 42);
}

pub inline fn unpackSectionZ(key: i64) i32 {
    const shifted: u64 = @as(u64, @bitCast(key)) << 22;
    return @intCast(@as(i64, @bitCast(shifted)) >> 42);
}

pub inline fn unpackSectionY(key: i64) i32 {
    const shifted: u64 = @as(u64, @bitCast(key)) << 44;
    return @intCast(@as(i64, @bitCast(shifted)) >> 44);
}

pub const SectionRange = struct {
    min_x: i32,
    min_y: i32,
    min_z: i32,
    max_x: i32,
    max_y: i32,
    max_z: i32,
};

pub const QueryClassification = union(enum) {
    nan_empty,
    out_of_range,
    valid: SectionRange,
};

pub fn classifyQueryBox(box: abi.Aabb) QueryClassification {
    if (std.math.isNan(box.min_x) or std.math.isNan(box.min_y) or std.math.isNan(box.min_z) or
        std.math.isNan(box.max_x) or std.math.isNan(box.max_y) or std.math.isNan(box.max_z))
    {
        return .nan_empty;
    }

    const fx0 = @floor(box.min_x - 2.0);
    const fy0 = @floor(box.min_y - 4.0);
    const fz0 = @floor(box.min_z - 2.0);
    const fx1 = @floor(box.max_x + 2.0);
    const fy1 = @floor(box.max_y);
    const fz1 = @floor(box.max_z + 2.0);

    if (!(fx0 >= MIN_BLOCK_X_F64 and fx0 <= MAX_BLOCK_X_F64) or
        !(fx1 >= MIN_BLOCK_X_F64 and fx1 <= MAX_BLOCK_X_F64) or
        !(fz0 >= MIN_BLOCK_Z_F64 and fz0 <= MAX_BLOCK_Z_F64) or
        !(fz1 >= MIN_BLOCK_Z_F64 and fz1 <= MAX_BLOCK_Z_F64) or
        !(fy0 >= MIN_BLOCK_Y_F64 and fy0 <= MAX_BLOCK_Y_F64) or
        !(fy1 >= MIN_BLOCK_Y_F64 and fy1 <= MAX_BLOCK_Y_F64))
    {
        return .out_of_range;
    }

    return .{
        .valid = .{
            .min_x = @as(i32, @intFromFloat(fx0)) >> 4,
            .min_y = @as(i32, @intFromFloat(fy0)) >> 4,
            .min_z = @as(i32, @intFromFloat(fz0)) >> 4,
            .max_x = @as(i32, @intFromFloat(fx1)) >> 4,
            .max_y = @as(i32, @intFromFloat(fy1)) >> 4,
            .max_z = @as(i32, @intFromFloat(fz1)) >> 4,
        },
    };
}

pub const Engine = struct {
    parent_allocator: Allocator,
    mem_budget_bytes: u64,
    allocated_bytes: std.atomic.Value(u64),
    ref_count: std.atomic.Value(usize),

    const vtable: Allocator.VTable = .{
        .alloc = countedAlloc,
        .resize = countedResize,
        .remap = countedRemap,
        .free = countedFree,
    };

    pub fn create(parent: Allocator, cfg: abi.EngineConfig) BroadphaseError!*Engine {
        if (cfg.abi_version != abi.ANVIL_ABI_VERSION) return error.AbiMismatch;
        if (cfg.flags != 0) return error.InvalidArg;
        if (cfg.mem_budget_bytes != 0 and cfg.mem_budget_bytes < @sizeOf(Engine)) {
            return error.OutOfMemory;
        }
        const self = parent.create(Engine) catch return error.OutOfMemory;
        self.* = .{
            .parent_allocator = parent,
            .mem_budget_bytes = cfg.mem_budget_bytes,
            .allocated_bytes = std.atomic.Value(u64).init(@sizeOf(Engine)),
            .ref_count = std.atomic.Value(usize).init(1),
        };
        return self;
    }

    pub fn retain(self: *Engine) void {
        const prev = self.ref_count.fetchAdd(1, .monotonic);
        std.debug.assert(prev > 0);
    }

    pub fn releaseRef(self: *Engine) void {
        if (self.ref_count.fetchSub(1, .acq_rel) == 1) {
            const parent = self.parent_allocator;
            parent.destroy(self);
        }
    }

    pub fn destroy(self: *Engine) void {
        self.releaseRef();
    }

    pub fn allocatedBytes(self: *const Engine) u64 {
        return self.allocated_bytes.load(.acquire);
    }

    pub fn allocator(self: *Engine) Allocator {
        return .{
            .ptr = self,
            .vtable = &vtable,
        };
    }

    fn tryReserve(self: *Engine, delta: u64) bool {
        if (delta == 0) return true;
        var cur = self.allocated_bytes.load(.monotonic);
        while (true) {
            const next = std.math.add(u64, cur, delta) catch return false;
            if (self.mem_budget_bytes != 0 and next > self.mem_budget_bytes) return false;
            cur = self.allocated_bytes.cmpxchgWeak(cur, next, .acq_rel, .monotonic) orelse return true;
        }
    }

    fn release(self: *Engine, delta: u64) void {
        if (delta == 0) return;
        _ = self.allocated_bytes.fetchSub(delta, .acq_rel);
    }

    fn countedAlloc(ctx: *anyopaque, len: usize, alignment: Alignment, ret_addr: usize) ?[*]u8 {
        const self: *Engine = @ptrCast(@alignCast(ctx));
        if (!self.tryReserve(@intCast(len))) return null;
        const ptr = self.parent_allocator.rawAlloc(len, alignment, ret_addr) orelse {
            self.release(@intCast(len));
            return null;
        };
        return ptr;
    }

    fn countedResize(ctx: *anyopaque, memory: []u8, alignment: Alignment, new_len: usize, ret_addr: usize) bool {
        const self: *Engine = @ptrCast(@alignCast(ctx));
        if (new_len > memory.len) {
            const delta: u64 = @intCast(new_len - memory.len);
            if (!self.tryReserve(delta)) return false;
            if (!self.parent_allocator.rawResize(memory, alignment, new_len, ret_addr)) {
                self.release(delta);
                return false;
            }
            return true;
        } else {
            if (!self.parent_allocator.rawResize(memory, alignment, new_len, ret_addr)) return false;
            self.release(@intCast(memory.len - new_len));
            return true;
        }
    }

    fn countedRemap(ctx: *anyopaque, memory: []u8, alignment: Alignment, new_len: usize, ret_addr: usize) ?[*]u8 {
        const self: *Engine = @ptrCast(@alignCast(ctx));
        if (new_len > memory.len) {
            const delta: u64 = @intCast(new_len - memory.len);
            if (!self.tryReserve(delta)) return null;
            const ptr = self.parent_allocator.rawRemap(memory, alignment, new_len, ret_addr) orelse {
                self.release(delta);
                return null;
            };
            return ptr;
        } else {
            const ptr = self.parent_allocator.rawRemap(memory, alignment, new_len, ret_addr) orelse return null;
            self.release(@intCast(memory.len - new_len));
            return ptr;
        }
    }

    fn countedFree(ctx: *anyopaque, memory: []u8, alignment: Alignment, ret_addr: usize) void {
        const self: *Engine = @ptrCast(@alignCast(ctx));
        self.parent_allocator.rawFree(memory, alignment, ret_addr);
        self.release(@intCast(memory.len));
    }
};

const SectionBucket = struct {
    key: i64 = 0,
    alive: bool = false,
    is_accessible: bool = false,
    union_type_mask: u64 = 0,
    len: u32 = 0,
    cap: u32 = 0,
    slots: [*]u32 = undefined,
    type_masks: [*]u64 = undefined,
    min_x: [*]align(64) f64 = undefined,
    min_y: [*]align(64) f64 = undefined,
    min_z: [*]align(64) f64 = undefined,
    max_x: [*]align(64) f64 = undefined,
    max_y: [*]align(64) f64 = undefined,
    max_z: [*]align(64) f64 = undefined,

    fn deinit(self: *SectionBucket, gpa: Allocator) void {
        if (self.cap > 0) {
            const c: usize = self.cap;
            gpa.free(self.slots[0..c]);
            gpa.free(self.type_masks[0..c]);
            gpa.free(self.min_x[0..c]);
            gpa.free(self.min_y[0..c]);
            gpa.free(self.min_z[0..c]);
            gpa.free(self.max_x[0..c]);
            gpa.free(self.max_y[0..c]);
            gpa.free(self.max_z[0..c]);
        }
        self.* = .{};
    }

    fn ensureCapacity(self: *SectionBucket, gpa: Allocator, needed: u32) !void {
        if (needed <= self.cap) return;
        var new_cap: u32 = if (self.cap == 0) 16 else self.cap * 2;
        while (new_cap < needed) new_cap *= 2;
        const nc: usize = new_cap;

        const new_slots = try gpa.alloc(u32, nc);
        errdefer gpa.free(new_slots);
        const new_masks = try gpa.alloc(u64, nc);
        errdefer gpa.free(new_masks);
        const new_min_x = try gpa.alignedAlloc(f64, SIMD_ALIGN, nc);
        errdefer gpa.free(new_min_x);
        const new_min_y = try gpa.alignedAlloc(f64, SIMD_ALIGN, nc);
        errdefer gpa.free(new_min_y);
        const new_min_z = try gpa.alignedAlloc(f64, SIMD_ALIGN, nc);
        errdefer gpa.free(new_min_z);
        const new_max_x = try gpa.alignedAlloc(f64, SIMD_ALIGN, nc);
        errdefer gpa.free(new_max_x);
        const new_max_y = try gpa.alignedAlloc(f64, SIMD_ALIGN, nc);
        errdefer gpa.free(new_max_y);
        const new_max_z = try gpa.alignedAlloc(f64, SIMD_ALIGN, nc);
        errdefer gpa.free(new_max_z);

        const cur_len: usize = self.len;
        if (cur_len > 0) {
            @memcpy(new_slots[0..cur_len], self.slots[0..cur_len]);
            @memcpy(new_masks[0..cur_len], self.type_masks[0..cur_len]);
            @memcpy(new_min_x[0..cur_len], self.min_x[0..cur_len]);
            @memcpy(new_min_y[0..cur_len], self.min_y[0..cur_len]);
            @memcpy(new_min_z[0..cur_len], self.min_z[0..cur_len]);
            @memcpy(new_max_x[0..cur_len], self.max_x[0..cur_len]);
            @memcpy(new_max_y[0..cur_len], self.max_y[0..cur_len]);
            @memcpy(new_max_z[0..cur_len], self.max_z[0..cur_len]);
        }

        if (self.cap > 0) {
            const oc: usize = self.cap;
            gpa.free(self.slots[0..oc]);
            gpa.free(self.type_masks[0..oc]);
            gpa.free(self.min_x[0..oc]);
            gpa.free(self.min_y[0..oc]);
            gpa.free(self.min_z[0..oc]);
            gpa.free(self.max_x[0..oc]);
            gpa.free(self.max_y[0..oc]);
            gpa.free(self.max_z[0..oc]);
        }

        self.slots = new_slots.ptr;
        self.type_masks = new_masks.ptr;
        self.min_x = new_min_x.ptr;
        self.min_y = new_min_y.ptr;
        self.min_z = new_min_z.ptr;
        self.max_x = new_max_x.ptr;
        self.max_y = new_max_y.ptr;
        self.max_z = new_max_z.ptr;
        self.cap = new_cap;
    }

    fn recomputeUnionMask(self: *SectionBucket) void {
        var mask: u64 = 0;
        const n: usize = self.len;
        for (0..n) |i| {
            mask |= self.type_masks[i];
        }
        self.union_type_mask = mask;
    }
};

const ActiveSection = struct {
    key: i64,
    sy: i32,
    sz: i32,
    bucket_idx: u32,
};

const BoundSoa = struct {
    control: *abi.ControlHeader,
    dirty_words: [*]u64,
    min_x: [*]const f64,
    min_y: [*]const f64,
    min_z: [*]const f64,
    max_x: [*]const f64,
    max_y: [*]const f64,
    max_z: [*]const f64,
    type_mask: [*]const u64,
    capacity: u32,
    dirty_words_len: u32,
};

pub const World = struct {
    engine: *Engine,
    initial_section_cap: u32 = 0,
    section_map: std.AutoHashMapUnmanaged(i64, u32) = .empty,
    buckets: std.ArrayListUnmanaged(SectionBucket) = .empty,
    free_bucket_ids: std.ArrayListUnmanaged(u32) = .empty,
    active_entries: std.ArrayListUnmanaged(ActiveSection) = .empty,
    soa: ?BoundSoa = null,
    slot_cap: u32 = 0,
    slot_in_section: []bool = &.{},
    slot_bucket_idx: []u32 = &.{},
    slot_local_idx: []u32 = &.{},
    pending_flushed_dirty_slots: u64 = 0,

    pub fn create(engine: *Engine, cfg: abi.WorldConfig) BroadphaseError!*World {
        engine.retain();
        errdefer engine.releaseRef();

        const gpa = engine.allocator();
        const self = gpa.create(World) catch return error.OutOfMemory;
        errdefer {
            self.buckets.deinit(gpa);
            self.free_bucket_ids.deinit(gpa);
            self.section_map.deinit(gpa);
            self.active_entries.deinit(gpa);
            if (self.slot_cap > 0) {
                gpa.free(self.slot_in_section);
                gpa.free(self.slot_bucket_idx);
                gpa.free(self.slot_local_idx);
            }
            gpa.destroy(self);
        }
        self.* = .{
            .engine = engine,
            .initial_section_cap = cfg.initial_section_cap,
        };

        if (cfg.initial_section_cap > 0) {
            self.section_map.ensureTotalCapacity(gpa, cfg.initial_section_cap) catch return error.OutOfMemory;
            self.buckets.ensureTotalCapacity(gpa, cfg.initial_section_cap) catch return error.OutOfMemory;
            self.free_bucket_ids.ensureTotalCapacity(gpa, cfg.initial_section_cap) catch return error.OutOfMemory;
            self.active_entries.ensureTotalCapacity(gpa, cfg.initial_section_cap) catch return error.OutOfMemory;
        }
        if (cfg.initial_entity_cap > 0) {
            self.ensureSlotTrackingCapacity(cfg.initial_entity_cap) catch return error.OutOfMemory;
        }
        return self;
    }

    pub fn destroy(self: *World) void {
        const engine = self.engine;
        const gpa = engine.allocator();
        for (self.buckets.items) |*bucket| {
            bucket.deinit(gpa);
        }
        self.buckets.deinit(gpa);
        self.free_bucket_ids.deinit(gpa);
        self.section_map.deinit(gpa);
        self.active_entries.deinit(gpa);
        if (self.slot_cap > 0) {
            gpa.free(self.slot_in_section);
            gpa.free(self.slot_bucket_idx);
            gpa.free(self.slot_local_idx);
        }
        gpa.destroy(self);
        engine.releaseRef();
    }

    pub fn clear(self: *World) BroadphaseError!void {
        const gpa = self.engine.allocator();
        for (self.buckets.items) |*bucket| {
            bucket.deinit(gpa);
        }
        self.buckets.clearAndFree(gpa);
        self.free_bucket_ids.clearAndFree(gpa);
        self.section_map.clearAndFree(gpa);
        self.active_entries.clearAndFree(gpa);

        if (self.initial_section_cap > 0) {
            self.section_map.ensureTotalCapacity(gpa, self.initial_section_cap) catch return error.OutOfMemory;
            self.buckets.ensureTotalCapacity(gpa, self.initial_section_cap) catch return error.OutOfMemory;
            self.free_bucket_ids.ensureTotalCapacity(gpa, self.initial_section_cap) catch return error.OutOfMemory;
            self.active_entries.ensureTotalCapacity(gpa, self.initial_section_cap) catch return error.OutOfMemory;
        }

        if (self.slot_cap > 0) {
            @memset(self.slot_in_section, false);
            @memset(self.slot_bucket_idx, 0);
            @memset(self.slot_local_idx, 0);
        }
        self.pending_flushed_dirty_slots = 0;

        if (self.soa) |bound| {
            bound.control.dirty_flag = 0;
            @memset(bound.dirty_words[0..bound.dirty_words_len], 0);
        }
    }

    fn ensureSlotTrackingCapacity(self: *World, required: u32) !void {
        if (required <= self.slot_cap) return;
        const gpa = self.engine.allocator();
        var next_cap: u32 = if (self.slot_cap == 0) 64 else self.slot_cap * 2;
        while (next_cap < required) next_cap *= 2;
        const nc: usize = next_cap;

        const new_in = try gpa.alloc(bool, nc);
        errdefer gpa.free(new_in);
        const new_bidx = try gpa.alloc(u32, nc);
        errdefer gpa.free(new_bidx);
        const new_idx = try gpa.alloc(u32, nc);
        errdefer gpa.free(new_idx);

        @memset(new_in, false);
        @memset(new_bidx, 0);
        @memset(new_idx, 0);

        const old_cap: usize = self.slot_cap;
        if (old_cap > 0) {
            @memcpy(new_in[0..old_cap], self.slot_in_section);
            @memcpy(new_bidx[0..old_cap], self.slot_bucket_idx);
            @memcpy(new_idx[0..old_cap], self.slot_local_idx);
            gpa.free(self.slot_in_section);
            gpa.free(self.slot_bucket_idx);
            gpa.free(self.slot_local_idx);
        }

        self.slot_in_section = new_in;
        self.slot_bucket_idx = new_bidx;
        self.slot_local_idx = new_idx;
        self.slot_cap = next_cap;
    }

    pub fn bindSoa(self: *World, view: abi.SoaView) BroadphaseError!void {
        if (view.capacity == 0 or (view.capacity % 64) != 0) return error.InvalidArg;
        if (view.dirty_words_len != view.capacity / 64) return error.InvalidArg;

        const control = view.control orelse return error.InvalidArg;
        const dirty_words = view.dirty_words orelse return error.InvalidArg;
        const min_x = view.min_x orelse return error.InvalidArg;
        const min_y = view.min_y orelse return error.InvalidArg;
        const min_z = view.min_z orelse return error.InvalidArg;
        const max_x = view.max_x orelse return error.InvalidArg;
        const max_y = view.max_y orelse return error.InvalidArg;
        const max_z = view.max_z orelse return error.InvalidArg;
        const type_mask = view.type_mask orelse return error.InvalidArg;

        if ((@intFromPtr(min_x) & 63) != 0 or
            (@intFromPtr(min_y) & 63) != 0 or
            (@intFromPtr(min_z) & 63) != 0 or
            (@intFromPtr(max_x) & 63) != 0 or
            (@intFromPtr(max_y) & 63) != 0 or
            (@intFromPtr(max_z) & 63) != 0 or
            (@intFromPtr(type_mask) & 63) != 0 or
            (@intFromPtr(dirty_words) & 63) != 0 or
            (@intFromPtr(control) & 63) != 0)
        {
            return error.InvalidArg;
        }

        self.ensureSlotTrackingCapacity(view.capacity) catch return error.OutOfMemory;

        const bound: BoundSoa = .{
            .control = control,
            .dirty_words = dirty_words,
            .min_x = min_x,
            .min_y = min_y,
            .min_z = min_z,
            .max_x = max_x,
            .max_y = max_y,
            .max_z = max_z,
            .type_mask = type_mask,
            .capacity = view.capacity,
            .dirty_words_len = view.dirty_words_len,
        };
        self.soa = bound;

        for (self.buckets.items) |*bucket| {
            if (!bucket.alive) continue;
            var mask_acc: u64 = 0;
            const n: usize = bucket.len;
            for (0..n) |i| {
                const slot = bucket.slots[i];
                if (slot < bound.capacity) {
                    bucket.min_x[i] = bound.min_x[slot];
                    bucket.min_y[i] = bound.min_y[slot];
                    bucket.min_z[i] = bound.min_z[slot];
                    bucket.max_x[i] = bound.max_x[slot];
                    bucket.max_y[i] = bound.max_y[slot];
                    bucket.max_z[i] = bound.max_z[slot];
                    const tm = bound.type_mask[slot];
                    bucket.type_masks[i] = tm;
                    mask_acc |= tm;
                }
            }
            bucket.union_type_mask = mask_acc;
        }
    }

    fn lowerBoundActive(items: []const ActiveSection, target_key: i64) usize {
        var lo: usize = 0;
        var hi: usize = items.len;
        while (lo < hi) {
            const mid = lo + (hi - lo) / 2;
            if (items[mid].key < target_key) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    fn syncActiveEntry(self: *World, key: i64, bucket_idx: u32, should_be_active: bool) !void {
        const items = self.active_entries.items;
        const idx = lowerBoundActive(items, key);
        const present = idx < items.len and items[idx].key == key;
        if (should_be_active and !present) {
            try self.active_entries.insert(self.engine.allocator(), idx, .{
                .key = key,
                .sy = unpackSectionY(key),
                .sz = unpackSectionZ(key),
                .bucket_idx = bucket_idx,
            });
        } else if (!should_be_active and present) {
            _ = self.active_entries.orderedRemove(idx);
        }
    }

    fn getOrCreateBucket(self: *World, section_key: i64) !u32 {
        const gpa = self.engine.allocator();
        if (self.section_map.get(section_key)) |idx| {
            return idx;
        }
        const bidx: u32 = if (self.free_bucket_ids.items.len > 0)
            self.free_bucket_ids.pop().?
        else blk: {
            const next_id: u32 = @intCast(self.buckets.items.len);
            try self.buckets.append(gpa, .{});
            break :blk next_id;
        };
        self.buckets.items[bidx] = .{
            .key = section_key,
            .alive = true,
        };
        errdefer {
            self.buckets.items[bidx].alive = false;
            self.free_bucket_ids.append(gpa, bidx) catch {};
        }
        try self.section_map.put(gpa, section_key, bidx);
        return bidx;
    }

    pub fn setSectionStatus(self: *World, section_key: i64, is_accessible: bool) BroadphaseError!void {
        const bidx = self.getOrCreateBucket(section_key) catch return error.OutOfMemory;
        const bucket = &self.buckets.items[bidx];
        bucket.is_accessible = is_accessible;
        const active = is_accessible and bucket.len > 0;
        self.syncActiveEntry(section_key, bidx, active) catch return error.OutOfMemory;
    }

    pub fn removeSectionKey(self: *World, section_key: i64) BroadphaseError!void {
        if (self.section_map.fetchRemove(section_key)) |kv| {
            const bidx = kv.value;
            var bucket = &self.buckets.items[bidx];
            const n: usize = bucket.len;
            for (0..n) |i| {
                const slot = bucket.slots[i];
                if (slot < self.slot_cap and self.slot_in_section[slot] and self.slot_bucket_idx[slot] == bidx) {
                    self.slot_in_section[slot] = false;
                }
            }
            const gpa = self.engine.allocator();
            bucket.deinit(gpa);
            self.free_bucket_ids.append(gpa, bidx) catch return error.OutOfMemory;
            self.syncActiveEntry(section_key, bidx, false) catch return error.OutOfMemory;
        }
    }

    pub fn addEntityToSection(self: *World, section_key: i64, is_accessible: bool, slot_id: u32) BroadphaseError!void {
        const bound = self.soa orelse return error.InvalidArg;
        if (slot_id >= bound.capacity) return error.InvalidArg;

        if (self.slot_in_section[slot_id]) {
            const prev_bidx = self.slot_bucket_idx[slot_id];
            if (prev_bidx < self.buckets.items.len and self.buckets.items[prev_bidx].alive) {
                try self.removeEntityFromSection(self.buckets.items[prev_bidx].key, slot_id);
            }
        }

        const bidx = self.getOrCreateBucket(section_key) catch return error.OutOfMemory;
        const gpa = self.engine.allocator();
        const bucket = &self.buckets.items[bidx];
        bucket.is_accessible = is_accessible;
        bucket.ensureCapacity(gpa, bucket.len + 1) catch return error.OutOfMemory;

        const idx: usize = bucket.len;
        const tm = bound.type_mask[slot_id];
        bucket.slots[idx] = slot_id;
        bucket.type_masks[idx] = tm;
        bucket.min_x[idx] = bound.min_x[slot_id];
        bucket.min_y[idx] = bound.min_y[slot_id];
        bucket.min_z[idx] = bound.min_z[slot_id];
        bucket.max_x[idx] = bound.max_x[slot_id];
        bucket.max_y[idx] = bound.max_y[slot_id];
        bucket.max_z[idx] = bound.max_z[slot_id];
        bucket.union_type_mask |= tm;
        bucket.len += 1;

        self.slot_in_section[slot_id] = true;
        self.slot_bucket_idx[slot_id] = bidx;
        self.slot_local_idx[slot_id] = @intCast(idx);

        self.syncActiveEntry(section_key, bidx, bucket.is_accessible and bucket.len > 0) catch return error.OutOfMemory;
    }

    pub fn removeEntityFromSection(self: *World, section_key: i64, slot_id: u32) BroadphaseError!void {
        if (slot_id >= self.slot_cap) return error.InvalidArg;
        const bidx = self.section_map.get(section_key) orelse return;
        if (!self.slot_in_section[slot_id] or self.slot_bucket_idx[slot_id] != bidx) return;

        const bucket = &self.buckets.items[bidx];
        const idx: usize = self.slot_local_idx[slot_id];
        const cur_len: usize = bucket.len;
        if (idx >= cur_len or bucket.slots[idx] != slot_id) return;

        var k: usize = idx;
        while (k + 1 < cur_len) : (k += 1) {
            const moved_slot = bucket.slots[k + 1];
            bucket.slots[k] = moved_slot;
            bucket.type_masks[k] = bucket.type_masks[k + 1];
            bucket.min_x[k] = bucket.min_x[k + 1];
            bucket.min_y[k] = bucket.min_y[k + 1];
            bucket.min_z[k] = bucket.min_z[k + 1];
            bucket.max_x[k] = bucket.max_x[k + 1];
            bucket.max_y[k] = bucket.max_y[k + 1];
            bucket.max_z[k] = bucket.max_z[k + 1];
            self.slot_local_idx[moved_slot] = @intCast(k);
        }
        bucket.len -= 1;
        bucket.recomputeUnionMask();
        self.slot_in_section[slot_id] = false;

        self.syncActiveEntry(section_key, bidx, bucket.is_accessible and bucket.len > 0) catch return error.OutOfMemory;
    }

    fn flushDirtySlots(self: *World, bound: BoundSoa) u64 {
        if (bound.control.dirty_flag == 0) return 0;

        var flushed: u64 = 0;
        const words_len: usize = bound.dirty_words_len;
        for (0..words_len) |w| {
            var word = bound.dirty_words[w];
            if (word == 0) continue;
            bound.dirty_words[w] = 0;
            while (word != 0) {
                const bit: u32 = @intCast(@ctz(word));
                word &= word - 1;
                const slot: u32 = @as(u32, @intCast(w)) * 64 + bit;
                if (slot < self.slot_cap and self.slot_in_section[slot]) {
                    const bidx = self.slot_bucket_idx[slot];
                    if (bidx < self.buckets.items.len) {
                        const bucket = &self.buckets.items[bidx];
                        const idx: usize = self.slot_local_idx[slot];
                        if (bucket.alive and idx < bucket.len and bucket.slots[idx] == slot) {
                            const old_tm = bucket.type_masks[idx];
                            const new_tm = bound.type_mask[slot];
                            bucket.min_x[idx] = bound.min_x[slot];
                            bucket.min_y[idx] = bound.min_y[slot];
                            bucket.min_z[idx] = bound.min_z[slot];
                            bucket.max_x[idx] = bound.max_x[slot];
                            bucket.max_y[idx] = bound.max_y[slot];
                            bucket.max_z[idx] = bound.max_z[slot];
                            if (new_tm != old_tm) {
                                bucket.type_masks[idx] = new_tm;
                                bucket.recomputeUnionMask();
                            }
                            flushed += 1;
                        }
                    }
                }
            }
        }
        bound.control.dirty_flag = 0;
        return flushed;
    }

    fn querySingleValidated(
        self: *World,
        query: abi.Aabb,
        required_type_mask: u64,
        fault_mode: abi.FaultMode,
        out_slots: []u32,
        start_offset: u32,
        stats: *abi.QueryStats,
    ) BroadphaseError!u32 {
        stats.queries_executed += 1;

        const bounds = switch (classifyQueryBox(query)) {
            .nan_empty => return start_offset,
            .out_of_range => return error.FallbackRequired,
            .valid => |r| r,
        };

        if (bounds.min_x > bounds.max_x or bounds.min_y > bounds.max_y or bounds.min_z > bounds.max_z) {
            return start_offset;
        }

        const active = self.active_entries.items;
        if (active.len == 0) return start_offset;

        const lower_key = packSectionPos(bounds.min_x, 0, 0);
        const upper_key = packSectionPos(bounds.max_x, -1, -1);

        var key_idx = lowerBoundActive(active, lower_key);
        var count: u32 = start_offset;

        const Vec4 = @Vector(4, f64);
        const q_min_x: Vec4 = @splat(query.min_x);
        const q_min_y: Vec4 = @splat(query.min_y);
        const q_min_z: Vec4 = @splat(query.min_z);
        const q_max_x: Vec4 = @splat(query.max_x);
        const q_max_y: Vec4 = @splat(query.max_y);
        const q_max_z: Vec4 = @splat(query.max_z);

        const buckets_slice = self.buckets.items;
        const use_avx2 = (builtin.cpu.arch == .x86_64) and (cpu_features.activeSimdLevel() == .avx2);

        while (key_idx < active.len) : (key_idx += 1) {
            const entry = active[key_idx];
            if (entry.key > upper_key) break;
            if (entry.sy < bounds.min_y or entry.sy > bounds.max_y) continue;
            if (entry.sz < bounds.min_z or entry.sz > bounds.max_z) continue;

            const bucket = &buckets_slice[entry.bucket_idx];
            stats.sections_visited += 1;
            if (required_type_mask != 0 and (bucket.union_type_mask & required_type_mask) == 0) {
                continue;
            }

            const section_hit_start: usize = count;
            const n: usize = bucket.len;
            var i: usize = 0;

            if (use_avx2 and n >= 4) {
                const avx_res = avx2_kernels.scanSectionBucketAvx2(
                    bucket.min_x,
                    bucket.min_y,
                    bucket.min_z,
                    bucket.max_x,
                    bucket.max_y,
                    bucket.max_z,
                    bucket.slots,
                    bucket.type_masks,
                    n,
                    query,
                    required_type_mask,
                    fault_mode == .inclusive_max_x,
                    out_slots,
                    count,
                    stats,
                );
                if (avx_res.buffer_too_small) return error.BufferTooSmall;
                i = avx_res.next_index;
                count = avx_res.count;
            } else while (i + 4 <= n) : (i += 4) {
                stats.simd_vectors_evaluated += 1;
                stats.entities_tested += 4;

                const e_min_x: Vec4 = bucket.min_x[i..][0..4].*;
                const e_max_x: Vec4 = bucket.max_x[i..][0..4].*;
                const e_min_y: Vec4 = bucket.min_y[i..][0..4].*;
                const e_max_y: Vec4 = bucket.max_y[i..][0..4].*;
                const e_min_z: Vec4 = bucket.min_z[i..][0..4].*;
                const e_max_z: Vec4 = bucket.max_z[i..][0..4].*;

                const cmp_x = if (fault_mode == .inclusive_max_x)
                    (e_min_x <= q_max_x)
                else
                    (e_min_x < q_max_x);

                const hit_vec = cmp_x & (e_max_x > q_min_x) &
                    (e_min_y < q_max_y) & (e_max_y > q_min_y) &
                    (e_min_z < q_max_z) & (e_max_z > q_min_z);

                inline for (0..4) |lane| {
                    if (hit_vec[lane]) {
                        const idx = i + lane;
                        if (required_type_mask == 0 or (bucket.type_masks[idx] & required_type_mask) != 0) {
                            if (count >= out_slots.len) return error.BufferTooSmall;
                            out_slots[count] = bucket.slots[idx];
                            count += 1;
                        }
                    }
                }
            }

            if (fault_mode != .skip_scalar_tail) {
                while (i < n) : (i += 1) {
                    stats.entities_tested += 1;
                    const x_ok = if (fault_mode == .inclusive_max_x)
                        (bucket.min_x[i] <= query.max_x and bucket.max_x[i] > query.min_x)
                    else
                        (bucket.min_x[i] < query.max_x and bucket.max_x[i] > query.min_x);

                    if (x_ok and
                        bucket.min_y[i] < query.max_y and bucket.max_y[i] > query.min_y and
                        bucket.min_z[i] < query.max_z and bucket.max_z[i] > query.min_z)
                    {
                        if (required_type_mask == 0 or (bucket.type_masks[i] & required_type_mask) != 0) {
                            if (count >= out_slots.len) return error.BufferTooSmall;
                            out_slots[count] = bucket.slots[i];
                            count += 1;
                        }
                    }
                }
            }

            if (fault_mode == .reverse_section_order) {
                const section_hit_end: usize = count;
                if (section_hit_end - section_hit_start > 1) {
                    std.mem.reverse(u32, out_slots[section_hit_start..section_hit_end]);
                }
            }
        }

        stats.intersections_emitted += (count - start_offset);
        return count;
    }

    pub fn queryAabb(
        self: *World,
        query: abi.Aabb,
        required_type_mask: u64,
        out_slots: []u32,
        out_stats: ?*abi.QueryStats,
    ) BroadphaseError!u32 {
        const bound = self.soa orelse return error.InvalidArg;
        const fault_mode = abi.FaultMode.fromRaw(bound.control.fault_mode) orelse return error.InvalidArg;

        self.pending_flushed_dirty_slots += self.flushDirtySlots(bound);
        errdefer |err| {
            if (err != error.BufferTooSmall) {
                self.pending_flushed_dirty_slots = 0;
            }
        }

        var local_stats: abi.QueryStats = .{
            .queries_executed = 0,
            .dirty_slots_flushed = self.pending_flushed_dirty_slots,
            .sections_visited = 0,
            .simd_vectors_evaluated = 0,
            .entities_tested = 0,
            .intersections_emitted = 0,
        };

        const total = try self.querySingleValidated(
            query,
            required_type_mask,
            fault_mode,
            out_slots,
            0,
            &local_stats,
        );
        self.pending_flushed_dirty_slots = 0;
        if (out_stats) |dst| dst.* = local_stats;
        return total;
    }
};

test "SectionPos bit packing roundtrips across positive and negative coordinates" {
    const coords = [_][3]i32{
        .{ 0, 0, 0 },
        .{ -1, -1, -1 },
        .{ -1, -4, -1 },
        .{ 12345, -64, -54321 },
        .{ MIN_SECTION_X, MIN_SECTION_Y, MIN_SECTION_Z },
        .{ MAX_SECTION_X, MAX_SECTION_Y, MAX_SECTION_Z },
    };
    for (coords) |c| {
        const key = packSectionPos(c[0], c[1], c[2]);
        try std.testing.expectEqual(c[0], unpackSectionX(key));
        try std.testing.expectEqual(c[1], unpackSectionY(key));
        try std.testing.expectEqual(c[2], unpackSectionZ(key));
    }
}

test "single signed i64 range scan matches Vanilla per-X subSet section order" {
    var keys: std.ArrayListUnmanaged(i64) = .empty;
    defer keys.deinit(std.testing.allocator);

    const xs = [_]i32{ -3, -2, -1, 0, 1, 2 };
    const ys = [_]i32{ -4, -1, 0, 1, 5 };
    const zs = [_]i32{ -3, -1, 0, 2 };
    for (xs) |x| {
        for (ys) |y| {
            for (zs) |z| {
                try keys.append(std.testing.allocator, packSectionPos(x, y, z));
            }
        }
    }
    std.mem.sort(i64, keys.items, {}, std.sort.asc(i64));

    const min_x: i32 = -2;
    const max_x: i32 = 1;
    const min_y: i32 = -2;
    const max_y: i32 = 3;
    const min_z: i32 = -2;
    const max_z: i32 = 2;

    var vanilla_order: std.ArrayListUnmanaged(i64) = .empty;
    defer vanilla_order.deinit(std.testing.allocator);

    var x: i32 = min_x;
    while (x <= max_x) : (x += 1) {
        const lo = packSectionPos(x, 0, 0);
        const hi = packSectionPos(x, -1, -1);
        for (keys.items) |k| {
            if (k >= lo and k <= hi) {
                const y = unpackSectionY(k);
                const z = unpackSectionZ(k);
                if (y >= min_y and y <= max_y and z >= min_z and z <= max_z) {
                    try vanilla_order.append(std.testing.allocator, k);
                }
            }
        }
    }

    var contiguous_order: std.ArrayListUnmanaged(i64) = .empty;
    defer contiguous_order.deinit(std.testing.allocator);

    const range_lo = packSectionPos(min_x, 0, 0);
    const range_hi = packSectionPos(max_x, -1, -1);
    for (keys.items) |k| {
        if (k >= range_lo and k <= range_hi) {
            const y = unpackSectionY(k);
            const z = unpackSectionZ(k);
            if (y >= min_y and y <= max_y and z >= min_z and z <= max_z) {
                try contiguous_order.append(std.testing.allocator, k);
            }
        }
    }

    try std.testing.expectEqualSlices(i64, vanilla_order.items, contiguous_order.items);
}
