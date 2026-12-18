const std = @import("std");
const abi = @import("abi");

pub const MAX_WIRES: usize = 2048;
pub const MAX_NEIGHBORS: usize = 12;
const BUCKET_EMPTY: u16 = 0xFFFF;

pub const RedstoneFaultMode = enum(u32) {
    none = 0,
    decay_by_two = 1,

    pub fn fromRaw(raw: u32) ?RedstoneFaultMode {
        return switch (raw) {
            0 => .none,
            1 => .decay_by_two,
            else => null,
        };
    }
};

pub const RedstoneWireNode = extern struct {
    current_power: u8,
    ext_power: u8,
    neighbor_count: u8,
    reserved_u8: u8,
    neighbor_indices: [12]u16,
    reserved_u32: u32,
};

pub const RedstoneBatchConfig = extern struct {
    node_count: u32,
    fault_mode: u32,
    flags: u32,
    reserved: u32,
};

pub const RedstoneStats = extern struct {
    networks_solved: u64,
    wires_evaluated: u64,
    edges_relaxed: u64,
    wires_changed: u64,
};

comptime {
    std.debug.assert(@sizeOf(RedstoneWireNode) == 32);
    std.debug.assert(@alignOf(RedstoneWireNode) == 4);
    std.debug.assert(@offsetOf(RedstoneWireNode, "current_power") == 0);
    std.debug.assert(@offsetOf(RedstoneWireNode, "ext_power") == 1);
    std.debug.assert(@offsetOf(RedstoneWireNode, "neighbor_count") == 2);
    std.debug.assert(@offsetOf(RedstoneWireNode, "reserved_u8") == 3);
    std.debug.assert(@offsetOf(RedstoneWireNode, "neighbor_indices") == 4);
    std.debug.assert(@offsetOf(RedstoneWireNode, "reserved_u32") == 28);

    std.debug.assert(@sizeOf(RedstoneBatchConfig) == 16);
    std.debug.assert(@alignOf(RedstoneBatchConfig) == 4);
    std.debug.assert(@offsetOf(RedstoneBatchConfig, "node_count") == 0);
    std.debug.assert(@offsetOf(RedstoneBatchConfig, "fault_mode") == 4);
    std.debug.assert(@offsetOf(RedstoneBatchConfig, "flags") == 8);
    std.debug.assert(@offsetOf(RedstoneBatchConfig, "reserved") == 12);

    std.debug.assert(@sizeOf(RedstoneStats) == 32);
    std.debug.assert(@alignOf(RedstoneStats) == 8);
    std.debug.assert(@offsetOf(RedstoneStats, "networks_solved") == 0);
    std.debug.assert(@offsetOf(RedstoneStats, "wires_evaluated") == 8);
    std.debug.assert(@offsetOf(RedstoneStats, "edges_relaxed") == 16);
    std.debug.assert(@offsetOf(RedstoneStats, "wires_changed") == 24);
}

inline fn appendToList(
    head: *[16]u16,
    tail: *[16]u16,
    next: *[MAX_WIRES]u16,
    level: u8,
    idx: u16,
) void {
    next[idx] = BUCKET_EMPTY;
    const prev = tail[level];
    if (prev == BUCKET_EMPTY) {
        head[level] = idx;
    } else {
        next[prev] = idx;
    }
    tail[level] = idx;
}

inline fn relaxFromNode(
    nodes: []const RedstoneWireNode,
    out_powers: []u8,
    prop_head: *[16]u16,
    prop_tail: *[16]u16,
    prop_next: *[MAX_WIRES]u16,
    u_idx: u16,
    cand_power: u8,
    edges_relaxed: *u64,
) void {
    const node = &nodes[u_idx];
    const deg: usize = node.neighbor_count;
    edges_relaxed.* += deg;
    var k: usize = 0;
    while (k < deg) : (k += 1) {
        const v_idx = node.neighbor_indices[k];
        if (cand_power > out_powers[v_idx]) {
            out_powers[v_idx] = cand_power;
            appendToList(prop_head, prop_tail, prop_next, cand_power, v_idx);
        }
    }
}

pub fn solveWireNetwork(
    cfg: RedstoneBatchConfig,
    nodes: []const RedstoneWireNode,
    out_powers: []u8,
    out_changed_indices: []u16,
    out_changed_count: *u32,
    out_stats: ?*RedstoneStats,
) abi.ErrorCode {
    out_changed_count.* = 0;
    const fault_mode = RedstoneFaultMode.fromRaw(cfg.fault_mode) orelse return .invalid_arg;
    if (cfg.flags != 0 or cfg.reserved != 0) return .invalid_arg;

    const n: usize = cfg.node_count;
    if (n > MAX_WIRES) return .fallback_required;
    if (nodes.len < n or out_powers.len < n or out_changed_indices.len < n) return .invalid_arg;

    if (n == 0) {
        if (out_stats) |st| {
            st.* = .{
                .networks_solved = 1,
                .wires_evaluated = 0,
                .edges_relaxed = 0,
                .wires_changed = 0,
            };
        }
        return .ok;
    }

    var ext_head: [16]u16 = [_]u16{BUCKET_EMPTY} ** 16;
    var ext_tail: [16]u16 = [_]u16{BUCKET_EMPTY} ** 16;
    var ext_next: [MAX_WIRES]u16 = undefined;

    var prop_head: [16]u16 = [_]u16{BUCKET_EMPTY} ** 16;
    var prop_tail: [16]u16 = [_]u16{BUCKET_EMPTY} ** 16;
    var prop_next: [MAX_WIRES]u16 = undefined;

    const n_u16: u16 = @intCast(n);
    const decay: u8 = if (fault_mode == .decay_by_two) 2 else 1;

    var i: usize = 0;
    while (i < n) : (i += 1) {
        const nd = &nodes[i];
        if (nd.current_power > 15 or nd.ext_power > 15 or nd.neighbor_count > MAX_NEIGHBORS) {
            return .invalid_arg;
        }
        if (nd.reserved_u8 != 0 or nd.reserved_u32 != 0) {
            return .invalid_arg;
        }
        var k: usize = 0;
        while (k < nd.neighbor_count) : (k += 1) {
            if (nd.neighbor_indices[k] >= n_u16) {
                return .invalid_arg;
            }
        }
        const ext = nd.ext_power;
        out_powers[i] = ext;
        if (ext > decay) {
            appendToList(&ext_head, &ext_tail, &ext_next, ext, @intCast(i));
        }
    }

    var edges_relaxed: u64 = 0;
    var p: u8 = 15;
    while (p > decay) : (p -= 1) {
        const cand: u8 = p - decay;

        var e_cur = ext_head[p];
        while (e_cur != BUCKET_EMPTY) {
            const nxt = ext_next[e_cur];
            if (out_powers[e_cur] == p) {
                relaxFromNode(nodes, out_powers, &prop_head, &prop_tail, &prop_next, e_cur, cand, &edges_relaxed);
            }
            e_cur = nxt;
        }

        var p_cur = prop_head[p];
        while (p_cur != BUCKET_EMPTY) {
            const nxt = prop_next[p_cur];
            if (out_powers[p_cur] == p) {
                relaxFromNode(nodes, out_powers, &prop_head, &prop_tail, &prop_next, p_cur, cand, &edges_relaxed);
            }
            p_cur = nxt;
        }
    }

    var changed: u32 = 0;
    i = 0;
    while (i < n) : (i += 1) {
        if (out_powers[i] != nodes[i].current_power) {
            out_changed_indices[changed] = @intCast(i);
            changed += 1;
        }
    }
    out_changed_count.* = changed;

    if (out_stats) |st| {
        st.* = .{
            .networks_solved = 1,
            .wires_evaluated = @intCast(n),
            .edges_relaxed = edges_relaxed,
            .wires_changed = @intCast(changed),
        };
    }
    return .ok;
}
