const std = @import("std");
const builtin = @import("builtin");
const flate = std.compress.flate;
const anvil = @import("anvil");
const bp = anvil.broadphase;
const avx2_kernels = anvil.avx2_kernels;
const cpu_features = anvil.spatial_phase1b_exports.cpu_features;
const v21 = @import("varint21.zig");

pub const MAX_COMPRESSED_LEN: u32 = 2097152;
pub const MAX_UNCOMPRESSED_LEN: u32 = 8388608;

comptime {
    std.debug.assert(@sizeOf(flate.Decompress) <= 16 * 1024);
}

pub const CodecError = error{
    InvalidArg,
    OutOfMemory,
    BufferTooSmall,
    CorruptStream,
};

const HuffCode = struct {
    code: u16,
    bits: u5,
};

const fixed_lit_codes: [288]u16 = blk: {
    var tbl: [288]u16 = undefined;
    var sym: u16 = 0;
    while (sym <= 143) : (sym += 1) {
        const raw: u8 = @intCast(0x30 + sym);
        tbl[sym] = @bitReverse(raw);
    }
    while (sym <= 255) : (sym += 1) {
        const raw: u9 = @intCast(0x190 + (sym - 144));
        tbl[sym] = @bitReverse(raw);
    }
    while (sym <= 279) : (sym += 1) {
        const raw: u7 = @intCast(sym - 256);
        tbl[sym] = @bitReverse(raw);
    }
    while (sym <= 287) : (sym += 1) {
        const raw: u8 = @intCast(0xC0 + (sym - 280));
        tbl[sym] = @bitReverse(raw);
    }
    break :blk tbl;
};

const fixed_lit_bits: [288]u5 = blk: {
    var tbl: [288]u5 = undefined;
    var sym: u16 = 0;
    while (sym <= 143) : (sym += 1) tbl[sym] = 8;
    while (sym <= 255) : (sym += 1) tbl[sym] = 9;
    while (sym <= 279) : (sym += 1) tbl[sym] = 7;
    while (sym <= 287) : (sym += 1) tbl[sym] = 8;
    break :blk tbl;
};

const fixed_dist_codes: [30]u16 = blk: {
    var tbl: [30]u16 = undefined;
    var sym: u5 = 0;
    while (sym < 30) : (sym += 1) {
        tbl[sym] = @bitReverse(sym);
    }
    break :blk tbl;
};

const fixed_dist_bits: [30]u5 = .{5} ** 30;

const CLEN_ORDER = [19]u8{
    16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15,
};

const LenEncoding = struct {
    sym: u16,
    extra_val: u8,
    extra_bits: u4,
};

const len_base = [29]u16{
    3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31,
    35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258,
};

const len_extra = [29]u4{
    0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2,
    3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0,
};

const len_lut: [259]LenEncoding = blk: {
    @setEvalBranchQuota(4000);
    var lut: [259]LenEncoding = undefined;
    lut[0] = .{ .sym = 257, .extra_val = 0, .extra_bits = 0 };
    lut[1] = .{ .sym = 257, .extra_val = 0, .extra_bits = 0 };
    lut[2] = .{ .sym = 257, .extra_val = 0, .extra_bits = 0 };
    var l: u16 = 3;
    while (l <= 258) : (l += 1) {
        var code_idx: usize = 28;
        while (code_idx > 0) : (code_idx -= 1) {
            if (l >= len_base[code_idx]) break;
        }
        lut[l] = .{
            .sym = @intCast(257 + code_idx),
            .extra_val = @intCast(l - len_base[code_idx]),
            .extra_bits = len_extra[code_idx],
        };
    }
    break :blk lut;
};

const dist_base = [30]u16{
    1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193,
    257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577,
};

const dist_extra = [30]u4{
    0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6,
    7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13,
};

const DistEncoding = struct {
    sym: u5,
    extra_val: u16,
    extra_bits: u4,
};

inline fn encodeDistSymbol(dist: u16) DistEncoding {
    if (dist <= 4) {
        const idx: u5 = @intCast(dist - 1);
        return .{ .sym = idx, .extra_val = 0, .extra_bits = 0 };
    }
    const d1 = dist - 1;
    const msb: u5 = @intCast(15 - @clz(d1));
    const eb: u4 = @intCast(msb - 1);
    const idx: u5 = (msb << 1) + @as(u5, @intCast((d1 >> eb) & 1));
    return .{
        .sym = idx,
        .extra_val = dist - dist_base[idx],
        .extra_bits = dist_extra[idx],
    };
}

fn adler32Scalar(data: []const u8) u32 {
    const base_mod: u32 = 65521;
    const nmax: usize = 5552;
    var s1: u32 = 1;
    var s2: u32 = 0;
    var pos: usize = 0;
    while (pos < data.len) {
        const chunk_len = @min(data.len - pos, nmax);
        for (data[pos .. pos + chunk_len]) |b| {
            s1 += b;
            s2 += s1;
        }
        s1 %= base_mod;
        s2 %= base_mod;
        pos += chunk_len;
    }
    return (s2 << 16) | s1;
}

pub fn computeAdler32(data: []const u8) u32 {
    if (data.len == 0) return 1;
    if (builtin.cpu.arch == .x86_64 and avx2_kernels.compiledWithAvx2Target() and cpu_features.activeSimdLevel() == .avx2) {
        return avx2_kernels.avx2_adler32(data.ptr, data.len);
    }
    return adler32Scalar(data);
}

const BitWriter = struct {
    dst: []u8,
    out_pos: usize,
    bit_buf: u64,
    bit_cnt: u7,

    inline fn writeBits(self: *BitWriter, val: u64, nbits: u6) error{BufferTooSmall}!void {
        if (nbits == 0) return;
        if (self.bit_cnt + nbits >= 64) {
            try self.flushBytes();
        }
        self.bit_buf |= (val << @intCast(self.bit_cnt));
        self.bit_cnt += nbits;
    }

    inline fn flushBytes(self: *BitWriter) error{BufferTooSmall}!void {
        const bytes_out: usize = self.bit_cnt >> 3;
        if (bytes_out == 0) return;
        if (self.out_pos + 8 <= self.dst.len) {
            std.mem.writeInt(u64, self.dst[self.out_pos..][0..8], self.bit_buf, .little);
            self.out_pos += bytes_out;
            self.bit_buf >>= @intCast(bytes_out << 3);
            self.bit_cnt &= 7;
        } else {
            if (self.out_pos + bytes_out > self.dst.len) return error.BufferTooSmall;
            var k: usize = 0;
            while (k < bytes_out) : (k += 1) {
                self.dst[self.out_pos] = @truncate(self.bit_buf);
                self.out_pos += 1;
                self.bit_buf >>= 8;
            }
            self.bit_cnt &= 7;
        }
    }

    inline fn alignToByte(self: *BitWriter) error{BufferTooSmall}!void {
        try self.flushBytes();
        if (self.bit_cnt > 0) {
            if (self.out_pos >= self.dst.len) return error.BufferTooSmall;
            self.dst[self.out_pos] = @truncate(self.bit_buf);
            self.out_pos += 1;
            self.bit_buf = 0;
            self.bit_cnt = 0;
        }
    }
};

const HuffNode = struct {
    freq: u32,
    depth: u16,

    inline fn smaller(a: HuffNode, b: HuffNode) bool {
        if (a.freq != b.freq) return a.freq < b.freq;
        return a.depth < b.depth;
    }
};

const MAX_HUFF_LEAFS: u16 = 286;
const MAX_HUFF_NODES: u16 = MAX_HUFF_LEAFS * 2;

fn heapSiftDown(nodes: []const HuffNode, heap: []u16, start: usize) void {
    var i = start;
    while (true) {
        var min = i;
        const l = i * 2 + 1;
        const r = l + 1;
        if (l < heap.len and nodes[heap[l]].smaller(nodes[heap[min]])) min = l;
        if (r < heap.len and nodes[heap[r]].smaller(nodes[heap[min]])) min = r;
        if (i == min) break;
        std.mem.swap(u16, &heap[i], &heap[min]);
        i = min;
    }
}

const HuffBuildResult = struct {
    total_bits: u64,
    last_nonzero: u16,
};

fn buildCanonicalHuffman(
    freqs: []const u32,
    out_codes: []u16,
    out_bits: []u5,
    max_bits: u5,
    incomplete_allowed: bool,
) HuffBuildResult {
    @memset(out_bits, 0);

    var tree_nodes: [MAX_HUFF_NODES]HuffNode = undefined;
    var tree_parent: [MAX_HUFF_NODES]u16 = undefined;
    var node_buf: [MAX_HUFF_NODES]u16 = undefined;

    var nodes_end: u16 = MAX_HUFF_LEAFS;
    var heap_end: u16 = 0;
    var sorted_start: u16 = MAX_HUFF_NODES;

    for (freqs, 0..) |freq, idx| {
        tree_nodes[idx] = .{ .freq = freq, .depth = 0 };
        if (freq != 0) {
            node_buf[heap_end] = @intCast(idx);
            heap_end += 1;
        }
    }

    if (heap_end == 0) {
        node_buf[0] = 0;
        heap_end = 1;
    }

    if (heap_end == 1 and incomplete_allowed) {
        const sym = node_buf[0];
        out_bits[sym] = 1;
        out_codes[sym] = 0;
        return .{
            .total_bits = freqs[sym],
            .last_nonzero = sym,
        };
    }

    if (heap_end == 1) {
        const alt: u16 = if (node_buf[0] == 0) 1 else 0;
        node_buf[1] = alt;
        heap_end = 2;
    }

    const last_nonzero: u16 = @max(node_buf[heap_end - 1], 1);

    var heapify_i: usize = (heap_end - 2) / 2;
    while (true) {
        heapSiftDown(&tree_nodes, node_buf[0..heap_end], heapify_i);
        if (heapify_i == 0) break;
        heapify_i -= 1;
    }

    while (heap_end > 1) {
        const a = node_buf[0];
        node_buf[0] = node_buf[heap_end - 1];
        heap_end -= 1;
        heapSiftDown(&tree_nodes, node_buf[0..heap_end], 0);
        const b = node_buf[0];

        sorted_start -= 2;
        node_buf[sorted_start] = b;
        node_buf[sorted_start + 1] = a;

        tree_nodes[nodes_end] = .{
            .freq = tree_nodes[a].freq + tree_nodes[b].freq,
            .depth = @max(tree_nodes[a].depth, tree_nodes[b].depth) + 1,
        };
        tree_parent[a] = nodes_end;
        tree_parent[b] = nodes_end;
        node_buf[0] = nodes_end;
        nodes_end += 1;
        heapSiftDown(&tree_nodes, node_buf[0..heap_end], 0);
    }
    sorted_start -= 1;
    node_buf[sorted_start] = node_buf[0];

    const sorted = node_buf[sorted_start..];
    var internal_bits: [MAX_HUFF_NODES - MAX_HUFF_LEAFS]u5 = undefined;
    var bit_counts: [16]u16 = .{0} ** 16;
    var overflowed: u16 = 0;

    internal_bits[sorted[0] - MAX_HUFF_LEAFS] = 0;
    for (sorted[1..]) |node_idx| {
        const p_bits = internal_bits[tree_parent[node_idx] - MAX_HUFF_LEAFS];
        if (p_bits == max_bits) {
            overflowed += 1;
        }
        const b: u5 = if (p_bits == max_bits) max_bits else p_bits + 1;
        if (node_idx < MAX_HUFF_LEAFS) {
            out_bits[node_idx] = b;
            bit_counts[b] += 1;
        } else {
            internal_bits[node_idx - MAX_HUFF_LEAFS] = b;
        }
    }

    if (overflowed > 0) {
        outer: while (true) {
            var deepest: u5 = max_bits - 1;
            while (bit_counts[deepest] == 0) deepest -= 1;
            while (overflowed != 0) {
                bit_counts[deepest] -= 1;
                bit_counts[deepest + 1] += 2;
                bit_counts[max_bits] -= 1;
                overflowed -= 2;
                if (overflowed == 0) break :outer;
                deepest += 1;
                if (deepest == max_bits) continue :outer;
            }
        }

        var s_idx: usize = 0;
        var b_len: u5 = 1;
        while (b_len <= max_bits) : (b_len += 1) {
            var rem = bit_counts[b_len];
            while (rem != 0) {
                const candidate = sorted[s_idx];
                s_idx += 1;
                if (candidate >= MAX_HUFF_LEAFS) continue;
                out_bits[candidate] = b_len;
                rem -= 1;
            }
        }
    }

    var next_code: [16]u16 = .{0} ** 16;
    var code_acc: u16 = 0;
    var bi: usize = 1;
    while (bi <= max_bits) : (bi += 1) {
        next_code[bi] = code_acc;
        code_acc = (code_acc + bit_counts[bi]) << 1;
    }

    var total_bits: u64 = 0;
    for (freqs, out_bits, out_codes) |f, b, *c_out| {
        if (b != 0) {
            const raw_c = next_code[b];
            next_code[b] = raw_c + 1;
            c_out.* = @bitReverse(raw_c) >> @intCast(16 - @as(u5, b));
            total_bits += @as(u64, f) * @as(u64, b);
        } else {
            c_out.* = 0;
        }
    }

    return .{
        .total_bits = total_bits,
        .last_nonzero = last_nonzero,
    };
}

const ClenRleResult = struct {
    count: u16,
    extra_bits_total: u32,
};

fn encodeClenRle(
    combined_bits: []const u5,
    out_syms: []u8,
    out_extras: []u8,
    out_freqs: *[19]u32,
) ClenRleResult {
    @memset(out_freqs, 0);
    var out_n: u16 = 0;
    var extra_total: u32 = 0;
    var rem = combined_bits;
    var prev: u5 = 0;

    while (rem.len > 0) {
        const b = rem[0];
        const n_max: usize = @min(
            rem.len,
            if (b != 0) (if (b != prev) @as(usize, 1) else @as(usize, 6)) else @as(usize, 138),
        );
        prev = b;

        var run: usize = 0;
        while (run < n_max and rem[run] == b) : (run += 1) {}
        rem = rem[run..];

        if (run <= 2) {
            var k: usize = 0;
            while (k < run) : (k += 1) {
                out_syms[out_n] = b;
                out_extras[out_n] = 0;
                out_freqs[b] += 1;
                out_n += 1;
            }
        } else if (b != 0) {
            out_syms[out_n] = 16;
            out_extras[out_n] = @intCast(run - 3);
            out_freqs[16] += 1;
            extra_total += 2;
            out_n += 1;
        } else if (run <= 10) {
            out_syms[out_n] = 17;
            out_extras[out_n] = @intCast(run - 3);
            out_freqs[17] += 1;
            extra_total += 3;
            out_n += 1;
        } else {
            out_syms[out_n] = 18;
            out_extras[out_n] = @intCast(run - 11);
            out_freqs[18] += 1;
            extra_total += 7;
            out_n += 1;
        }
    }

    return .{
        .count = out_n,
        .extra_bits_total = extra_total,
    };
}

fn computeHclen(clen_bits: *const [19]u5) u4 {
    var idx: usize = 18;
    while (idx >= 4) : (idx -= 1) {
        if (clen_bits[CLEN_ORDER[idx]] != 0) {
            return @intCast(idx - 3);
        }
    }
    return 0;
}

const Token = extern struct {
    lit_or_len: u16,
    dist: u16,
};

const HASH_BITS = 14;
const HASH_SIZE = 1 << HASH_BITS;
const HASH_SHIFT = 32 - HASH_BITS;
const BUCKET_WAYS = 4;
const MAX_GEN: u32 = 511;
const POS_MASK: u32 = 0x7F_FFFF;
const GEN_SHIFT: u5 = 23;
const NICE_MATCH_LEN: usize = 32;
const TOO_FAR_LEN3: usize = 4096;
const MAX_BLOCK_BYTES: usize = 65536;

inline fn hash3(w4: u32) usize {
    return @intCast(((w4 & 0x00FF_FFFF) *% 0x1E35_A7BD) >> HASH_SHIFT);
}

pub const NetDeflater = struct {
    engine: *bp.Engine,
    fault_mode: v21.NetworkFaultMode,
    gen: u32,
    buckets: [HASH_SIZE][BUCKET_WAYS]u32,
    tokens: [MAX_BLOCK_BYTES]Token,

    pub fn create(engine: *bp.Engine, fault_mode: v21.NetworkFaultMode) CodecError!*NetDeflater {
        const alloc = engine.allocator();
        const self = alloc.create(NetDeflater) catch return error.OutOfMemory;
        engine.retain();
        self.engine = engine;
        self.fault_mode = fault_mode;
        self.gen = 0;
        @memset(&self.buckets, .{ 0, 0, 0, 0 });
        return self;
    }

    pub fn destroy(self: *NetDeflater) void {
        const engine = self.engine;
        const alloc = engine.allocator();
        alloc.destroy(self);
        engine.releaseRef();
    }

    pub fn setFaultMode(self: *NetDeflater, fault_mode: v21.NetworkFaultMode) void {
        self.fault_mode = fault_mode;
    }

    pub fn compressZlib(
        self: *NetDeflater,
        src: []const u8,
        dst: []u8,
        out_stats: ?*v21.NetworkStats,
    ) CodecError!u32 {
        if (src.len > MAX_UNCOMPRESSED_LEN) return error.InvalidArg;

        var adler = computeAdler32(src);
        if (self.fault_mode == .corrupt_adler32) {
            adler ^= 1;
        }

        if (src.len == 0) {
            if (dst.len < 8) return error.BufferTooSmall;
            dst[0] = 0x78;
            dst[1] = 0x01;
            dst[2] = 0x03;
            dst[3] = 0x00;
            std.mem.writeInt(u32, dst[4..8], adler, .big);
            if (out_stats) |st| {
                st.packets_compressed +%= 1;
            }
            return 8;
        }

        const num_stored_blocks = (src.len + 65534) / 65535;
        const stored_total = 2 + (num_stored_blocks * 5) + src.len + 4;

        if (self.tryCompressBlocksZlib(src, dst, adler, stored_total)) |written| {
            if (out_stats) |st| {
                st.packets_compressed +%= 1;
                st.payload_bytes_processed +%= @intCast(src.len);
            }
            return @intCast(written);
        } else |err| switch (err) {
            error.UseStoredFallback => {
                const written = try writeStoredZlib(src, dst, adler);
                if (out_stats) |st| {
                    st.packets_compressed +%= 1;
                    st.payload_bytes_processed +%= @intCast(src.len);
                }
                return @intCast(written);
            },
            error.BufferTooSmall => return error.BufferTooSmall,
        }
    }

    inline fn findLongestMatchAndInsert(
        self: *NetDeflater,
        src: []const u8,
        pos: usize,
        w4: u32,
        h: usize,
        cur_gen: u32,
    ) struct { len: usize, dist: u16 } {
        const slot = self.buckets[h];
        const entry: u32 = (cur_gen << GEN_SHIFT) | @as(u32, @intCast(pos));
        self.buckets[h] = .{ entry, slot[0], slot[1], slot[2] };

        const max_mlen = @min(@as(usize, 258), src.len - pos);
        const nice_len = @min(NICE_MATCH_LEN, max_mlen);
        var best_len: usize = 2;
        var best_dist: u16 = 0;

        inline for (0..BUCKET_WAYS) |way| {
            const cand = slot[way];
            if ((cand >> GEN_SHIFT) != cur_gen) break;
            const mpos: usize = cand & POS_MASK;
            const dist: usize = pos - mpos;
            if (dist > flate.history_len) break;

            if (src[mpos + best_len] == src[pos + best_len]) {
                const cw4 = std.mem.readInt(u32, src[mpos..][0..4], .little);
                if (((cw4 ^ w4) & 0x00FF_FFFF) == 0) {
                    const mlen: usize = if (cw4 == w4) blk: {
                        var l: usize = 4;
                        while (l + 8 <= max_mlen) {
                            const a = std.mem.readInt(u64, src[pos + l ..][0..8], .little);
                            const b = std.mem.readInt(u64, src[mpos + l ..][0..8], .little);
                            const diff = a ^ b;
                            if (diff != 0) {
                                l += (@ctz(diff) >> 3);
                                break :blk l;
                            }
                            l += 8;
                        }
                        while (l < max_mlen and src[pos + l] == src[mpos + l]) : (l += 1) {}
                        break :blk l;
                    } else 3;

                    if (mlen > best_len and (mlen >= 4 or dist <= TOO_FAR_LEN3)) {
                        best_len = mlen;
                        best_dist = @intCast(dist);
                        if (best_len >= nice_len) break;
                    }
                }
            }
        }

        return .{ .len = best_len, .dist = best_dist };
    }

    inline fn insertHash(self: *NetDeflater, pos: usize, h: usize, cur_gen: u32) void {
        const slot = self.buckets[h];
        const entry: u32 = (cur_gen << GEN_SHIFT) | @as(u32, @intCast(pos));
        self.buckets[h] = .{ entry, slot[0], slot[1], slot[2] };
    }

    fn tokenizeBlock(
        self: *NetDeflater,
        src: []const u8,
        block_start: usize,
        block_end: usize,
        cur_gen: u32,
        lit_freqs: *[286]u32,
        dist_freqs: *[30]u32,
    ) usize {
        @memset(lit_freqs, 0);
        @memset(dist_freqs, 0);

        var num_tokens: usize = 0;
        var i: usize = block_start;
        const hash_limit: usize = if (block_end >= 4) block_end - 3 else 0;

        while (i < hash_limit) {
            const w4 = std.mem.readInt(u32, src[i..][0..4], .little);
            const h = hash3(w4);
            const match = self.findLongestMatchAndInsert(src, i, w4, h, cur_gen);

            if (match.dist != 0) {
                const clamped_len: usize = @min(match.len, block_end - i);
                if (clamped_len >= 3) {
                    const le = len_lut[clamped_len];
                    const de = encodeDistSymbol(match.dist);
                    self.tokens[num_tokens] = .{
                        .lit_or_len = @intCast(clamped_len - 3),
                        .dist = match.dist,
                    };
                    num_tokens += 1;
                    lit_freqs[le.sym] += 1;
                    dist_freqs[de.sym] += 1;

                    if (i + 1 < hash_limit) {
                        const kw1 = std.mem.readInt(u32, src[i + 1 ..][0..4], .little);
                        self.insertHash(i + 1, hash3(kw1), cur_gen);
                    }
                    const tail_pos = i + clamped_len - 1;
                    if (tail_pos > i + 1 and tail_pos < hash_limit) {
                        const kw2 = std.mem.readInt(u32, src[tail_pos..][0..4], .little);
                        self.insertHash(tail_pos, hash3(kw2), cur_gen);
                    }
                    i += clamped_len;
                    continue;
                }
            }

            const lit = src[i];
            self.tokens[num_tokens] = .{ .lit_or_len = lit, .dist = 0 };
            num_tokens += 1;
            lit_freqs[lit] += 1;
            i += 1;
        }

        while (i < block_end) : (i += 1) {
            const lit = src[i];
            self.tokens[num_tokens] = .{ .lit_or_len = lit, .dist = 0 };
            num_tokens += 1;
            lit_freqs[lit] += 1;
        }

        lit_freqs[256] = 1;
        return num_tokens;
    }

    fn tryCompressBlocksZlib(
        self: *NetDeflater,
        src: []const u8,
        dst: []u8,
        adler: u32,
        stored_total: usize,
    ) error{ BufferTooSmall, UseStoredFallback }!usize {
        if (dst.len < 8) return error.BufferTooSmall;

        if (self.gen >= MAX_GEN) {
            @memset(&self.buckets, .{ 0, 0, 0, 0 });
            self.gen = 1;
        } else {
            self.gen += 1;
        }
        const cur_gen = self.gen;

        dst[0] = 0x78;
        dst[1] = 0x01;

        var bw: BitWriter = .{
            .dst = dst,
            .out_pos = 2,
            .bit_buf = 0,
            .bit_cnt = 0,
        };

        const block_step: usize = if (src.len <= MAX_BLOCK_BYTES) src.len else 65535;
        var block_start: usize = 0;

        while (block_start < src.len) {
            const block_len = @min(block_step, src.len - block_start);
            const block_end = block_start + block_len;
            const is_final = (block_end == src.len);

            self.emitBestBlock(
                src,
                block_start,
                block_end,
                is_final,
                cur_gen,
                &bw,
            ) catch |err| switch (err) {
                error.BufferTooSmall => {
                    return if (dst.len >= stored_total) error.UseStoredFallback else error.BufferTooSmall;
                },
            };

            if (src.len >= 64 and bw.out_pos + 4 > stored_total and dst.len >= stored_total) {
                return error.UseStoredFallback;
            }
            block_start = block_end;
        }

        bw.alignToByte() catch {
            return if (dst.len >= stored_total) error.UseStoredFallback else error.BufferTooSmall;
        };

        if (bw.out_pos + 4 > stored_total and dst.len >= stored_total) {
            return error.UseStoredFallback;
        }
        if (bw.out_pos + 4 > dst.len) return error.BufferTooSmall;

        std.mem.writeInt(u32, dst[bw.out_pos..][0..4], adler, .big);
        bw.out_pos += 4;
        return bw.out_pos;
    }

    fn emitBestBlock(
        self: *NetDeflater,
        src: []const u8,
        block_start: usize,
        block_end: usize,
        is_final: bool,
        cur_gen: u32,
        bw: *BitWriter,
    ) error{BufferTooSmall}!void {
        var lit_freqs: [286]u32 = undefined;
        var dist_freqs: [30]u32 = undefined;
        const num_tokens = self.tokenizeBlock(src, block_start, block_end, cur_gen, &lit_freqs, &dist_freqs);

        var extra_payload_bits: u64 = 0;
        for (0..29) |idx| {
            extra_payload_bits += @as(u64, lit_freqs[257 + idx]) * @as(u64, len_extra[idx]);
        }
        for (0..30) |idx| {
            extra_payload_bits += @as(u64, dist_freqs[idx]) * @as(u64, dist_extra[idx]);
        }

        var fixed_sym_bits: u64 = 0;
        for (0..286) |sym| {
            fixed_sym_bits += @as(u64, lit_freqs[sym]) * @as(u64, fixed_lit_bits[sym]);
        }
        for (0..30) |sym| {
            fixed_sym_bits += @as(u64, dist_freqs[sym]) * 5;
        }
        const fixed_raw_bits: u64 = 3 + fixed_sym_bits + extra_payload_bits;
        const block_len = block_end - block_start;
        const cur_mod8: u64 = bw.bit_cnt & 7;
        const num_sub: u64 = (block_len + 65534) / 65535;
        const first_pad: u64 = (8 - ((cur_mod8 + 3) & 7)) & 7;
        const stored_raw_bits: u64 = (3 + first_pad + 32) + (num_sub - 1) * 40 + @as(u64, block_len) * 8;
        const fixed_cost = effectiveBitCost(cur_mod8, fixed_raw_bits, is_final);
        const stored_cost = effectiveBitCost(cur_mod8, stored_raw_bits, is_final);

        var dyn_codes_buf: [286 + 30]u16 = undefined;
        var dyn_bits_buf: [286 + 30]u5 = undefined;

        const lit_res = buildCanonicalHuffman(
            &lit_freqs,
            dyn_codes_buf[0..286],
            dyn_bits_buf[0..286],
            15,
            true,
        );
        const dyn_lit_len: usize = @max(@as(usize, 257), @as(usize, lit_res.last_nonzero) + 1);

        const dist_res = buildCanonicalHuffman(
            &dist_freqs,
            dyn_codes_buf[dyn_lit_len..][0..30],
            dyn_bits_buf[dyn_lit_len..][0..30],
            15,
            true,
        );
        const dyn_dist_len: usize = @max(@as(usize, 1), @as(usize, dist_res.last_nonzero) + 1);

        var clen_syms: [286 + 30]u8 = undefined;
        var clen_extras: [286 + 30]u8 = undefined;
        var clen_freqs: [19]u32 = undefined;
        const rle_res = encodeClenRle(
            dyn_bits_buf[0 .. dyn_lit_len + dyn_dist_len],
            &clen_syms,
            &clen_extras,
            &clen_freqs,
        );

        var clen_codes: [19]u16 = undefined;
        var clen_bits: [19]u5 = undefined;
        const clen_tree = buildCanonicalHuffman(
            &clen_freqs,
            &clen_codes,
            &clen_bits,
            7,
            false,
        );
        const hclen = computeHclen(&clen_bits);

        const dyn_header_bits: u64 = 3 + 14 + (@as(u64, hclen) + 4) * 3 + clen_tree.total_bits + rle_res.extra_bits_total;
        const dyn_raw_bits: u64 = dyn_header_bits + lit_res.total_bits + dist_res.total_bits + extra_payload_bits;

        const dyn_cost = effectiveBitCost(cur_mod8, dyn_raw_bits, is_final);

        if (stored_cost <= dyn_cost and stored_cost <= fixed_cost) {
            try emitStoredSubBlocks(src[block_start..block_end], is_final, bw);
            return;
        }

        if (dyn_cost < fixed_cost) {
            const bfinal_bit: u64 = if (is_final) 1 else 0;
            const hdr17: u64 = bfinal_bit |
                (@as(u64, 0b10) << 1) |
                (@as(u64, dyn_lit_len - 257) << 3) |
                (@as(u64, dyn_dist_len - 1) << 8) |
                (@as(u64, hclen) << 13);
            try bw.writeBits(hdr17, 17);

            const hclen_total: usize = @as(usize, hclen) + 4;
            for (0..hclen_total) |k| {
                try bw.writeBits(clen_bits[CLEN_ORDER[k]], 3);
            }

            const rle_n: usize = rle_res.count;
            for (0..rle_n) |idx| {
                const csym = clen_syms[idx];
                var cval: u64 = clen_codes[csym];
                var cbits: u6 = clen_bits[csym];
                switch (csym) {
                    16 => {
                        cval |= (@as(u64, clen_extras[idx]) << cbits);
                        cbits += 2;
                    },
                    17 => {
                        cval |= (@as(u64, clen_extras[idx]) << cbits);
                        cbits += 3;
                    },
                    18 => {
                        cval |= (@as(u64, clen_extras[idx]) << cbits);
                        cbits += 7;
                    },
                    else => {},
                }
                try bw.writeBits(cval, cbits);
            }

            try emitTokens(
                self.tokens[0..num_tokens],
                dyn_codes_buf[0..dyn_lit_len],
                dyn_bits_buf[0..dyn_lit_len],
                dyn_codes_buf[dyn_lit_len..][0..dyn_dist_len],
                dyn_bits_buf[dyn_lit_len..][0..dyn_dist_len],
                bw,
            );
        } else {
            const hdr3: u64 = (if (is_final) @as(u64, 1) else @as(u64, 0)) | (@as(u64, 0b01) << 1);
            try bw.writeBits(hdr3, 3);
            try emitTokens(
                self.tokens[0..num_tokens],
                &fixed_lit_codes,
                &fixed_lit_bits,
                &fixed_dist_codes,
                &fixed_dist_bits,
                bw,
            );
        }
    }
};

inline fn effectiveBitCost(cur_mod8: u64, raw_bits: u64, is_final: bool) u64 {
    if (!is_final) return raw_bits;
    return ((cur_mod8 + raw_bits + 7) & ~@as(u64, 7)) - cur_mod8;
}

fn emitStoredSubBlocks(
    block: []const u8,
    is_final_block: bool,
    bw: *BitWriter,
) error{BufferTooSmall}!void {
    var pos: usize = 0;
    while (true) {
        const rem = block.len - pos;
        const sub_len: u16 = @intCast(@min(rem, 65535));
        const sub_final = is_final_block and (pos + sub_len == block.len);

        const hdr3: u64 = if (sub_final) 1 else 0;
        try bw.writeBits(hdr3, 3);
        try bw.alignToByte();

        if (bw.out_pos + 4 + sub_len > bw.dst.len) return error.BufferTooSmall;
        std.mem.writeInt(u16, bw.dst[bw.out_pos..][0..2], sub_len, .little);
        std.mem.writeInt(u16, bw.dst[bw.out_pos + 2 ..][0..2], ~sub_len, .little);
        bw.out_pos += 4;
        if (sub_len > 0) {
            @memcpy(bw.dst[bw.out_pos .. bw.out_pos + sub_len], block[pos .. pos + sub_len]);
            bw.out_pos += sub_len;
            pos += sub_len;
        }
        if (pos == block.len) break;
    }
}

fn emitTokens(
    tokens: []const Token,
    lit_codes: []const u16,
    lit_bits: []const u5,
    dist_codes: []const u16,
    dist_bits: []const u5,
    bw: *BitWriter,
) error{BufferTooSmall}!void {
    var out_pos = bw.out_pos;
    var bit_buf = bw.bit_buf;
    var bit_cnt = bw.bit_cnt;
    const dst = bw.dst;

    for (tokens) |tok| {
        var combined: u64 = undefined;
        var cbits: u6 = undefined;

        if (tok.dist == 0) {
            const sym = tok.lit_or_len;
            combined = lit_codes[sym];
            cbits = lit_bits[sym];
        } else {
            const mlen: usize = @as(usize, tok.lit_or_len) + 3;
            const le = len_lut[mlen];
            const de = encodeDistSymbol(tok.dist);

            combined = lit_codes[le.sym];
            cbits = lit_bits[le.sym];
            if (le.extra_bits != 0) {
                combined |= (@as(u64, le.extra_val) << cbits);
                cbits += le.extra_bits;
            }
            combined |= (@as(u64, dist_codes[de.sym]) << cbits);
            cbits += dist_bits[de.sym];
            if (de.extra_bits != 0) {
                combined |= (@as(u64, de.extra_val) << cbits);
                cbits += de.extra_bits;
            }
        }

        if (bit_cnt + cbits >= 64) {
            const bytes_out: usize = bit_cnt >> 3;
            if (out_pos + 8 <= dst.len) {
                std.mem.writeInt(u64, dst[out_pos..][0..8], bit_buf, .little);
                out_pos += bytes_out;
                bit_buf >>= @intCast(bytes_out << 3);
                bit_cnt &= 7;
            } else {
                bw.out_pos = out_pos;
                bw.bit_buf = bit_buf;
                bw.bit_cnt = bit_cnt;
                try bw.writeBits(combined, cbits);
                out_pos = bw.out_pos;
                bit_buf = bw.bit_buf;
                bit_cnt = bw.bit_cnt;
                continue;
            }
        }
        bit_buf |= (combined << @intCast(bit_cnt));
        bit_cnt += cbits;
    }

    bw.out_pos = out_pos;
    bw.bit_buf = bit_buf;
    bw.bit_cnt = bit_cnt;
    try bw.writeBits(lit_codes[256], lit_bits[256]);
}

fn writeStoredZlib(src: []const u8, dst: []u8, adler: u32) error{BufferTooSmall}!usize {
    const num_blocks = @max(@as(usize, 1), (src.len + 65534) / 65535);
    const total = 2 + (num_blocks * 5) + src.len + 4;
    if (dst.len < total) return error.BufferTooSmall;

    dst[0] = 0x78;
    dst[1] = 0x01;
    var out_pos: usize = 2;
    var in_pos: usize = 0;

    while (true) {
        const rem = src.len - in_pos;
        const chunk_len: u16 = @intCast(@min(rem, 65535));
        const is_final = (in_pos + chunk_len == src.len);
        dst[out_pos] = if (is_final) 0x01 else 0x00;
        std.mem.writeInt(u16, dst[out_pos + 1 ..][0..2], chunk_len, .little);
        std.mem.writeInt(u16, dst[out_pos + 3 ..][0..2], ~chunk_len, .little);
        out_pos += 5;
        if (chunk_len > 0) {
            @memcpy(dst[out_pos .. out_pos + chunk_len], src[in_pos .. in_pos + chunk_len]);
            out_pos += chunk_len;
            in_pos += chunk_len;
        }
        if (is_final) break;
    }

    std.mem.writeInt(u32, dst[out_pos..][0..4], adler, .big);
    out_pos += 4;
    return out_pos;
}

pub fn decompressZlib(
    src: []const u8,
    dst: []u8,
    fault_mode: v21.NetworkFaultMode,
    out_stats: ?*v21.NetworkStats,
) CodecError!void {
    if (dst.len > MAX_UNCOMPRESSED_LEN) return error.InvalidArg;
    if (src.len < 6) return error.CorruptStream;

    const cmf = src[0];
    const flg = src[1];
    if ((cmf & 0x0F) != 8 or (cmf >> 4) > 7) return error.CorruptStream;
    if ((flg & 0x20) != 0) return error.CorruptStream;
    const hdr16: u16 = (@as(u16, cmf) << 8) | flg;
    if ((hdr16 % 31) != 0) return error.CorruptStream;

    var in_reader: std.Io.Reader = .fixed(src);
    var out_writer: std.Io.Writer = .fixed(dst);
    var dec: flate.Decompress = .init(&in_reader, .zlib, &.{});

    var zero_progress_steps: u32 = 0;
    while (dec.state != .end) {
        switch (dec.state) {
            .fixed_block_literal,
            .fixed_block_match,
            .dynamic_block_literal,
            .dynamic_block_match,
            => {
                if (out_writer.end >= dst.len) return error.CorruptStream;
            },
            .stored_block => |rem_stored| {
                if (rem_stored > dst.len - out_writer.end) return error.CorruptStream;
            },
            else => {},
        }

        const rem_out = dst.len - out_writer.end;
        const n = dec.reader.vtable.stream(&dec.reader, &out_writer, .limited(rem_out)) catch |err| switch (err) {
            error.EndOfStream => break,
            else => return error.CorruptStream,
        };
        if (n == 0) {
            zero_progress_steps += 1;
            if (zero_progress_steps > 32) return error.CorruptStream;
        } else {
            zero_progress_steps = 0;
        }
    }

    if (dec.state != .end or out_writer.end != dst.len) return error.CorruptStream;

    var actual_adler = computeAdler32(dst);
    if (fault_mode == .corrupt_adler32) {
        actual_adler ^= 2;
    }
    if (actual_adler != dec.container_metadata.zlib.adler) return error.CorruptStream;

    if (out_stats) |st| {
        st.packets_decompressed +%= 1;
        st.payload_bytes_processed +%= @intCast(dst.len);
    }
}

test "dynamic huffman BTYPE=10 eliminates 64KB chunk bloat, zero per-packet allocations, and SIMD adler32 parity" {
    defer _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));

    const gpa = std.testing.allocator;
    const ecfg: anvil.abi.EngineConfig = .{ .abi_version = anvil.abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    const engine = try bp.Engine.create(gpa, ecfg);
    defer engine.destroy();

    const def = try NetDeflater.create(engine, .none);
    defer def.destroy();

    const steady_bytes = engine.allocatedBytes();

    const chunk_len: usize = 65536;
    const chunk_src = try gpa.alloc(u8, chunk_len);
    defer gpa.free(chunk_src);

    const tag = "minecraft:entity";
    var jrng: u64 = (0x2604 + chunk_len) ^ 0x5DEECE66D;
    for (0..chunk_len) |idx| {
        chunk_src[idx] = switch (idx % 10) {
            0, 1, 2 => @intCast((idx / 10) & 0x7F),
            3, 4, 5 => tag[idx % 16],
            else => blk: {
                jrng = (jrng *% 0x5DEECE66D +% 0xB) & ((@as(u64, 1) << 48) - 1);
                break :blk @intCast((jrng >> 24) & 0xFF);
            },
        };
    }

    const comp_cap: usize = chunk_len + 4096;
    const comp_buf = try gpa.alloc(u8, comp_cap);
    defer gpa.free(comp_buf);
    const dec_buf = try gpa.alloc(u8, chunk_len);
    defer gpa.free(dec_buf);

    const comp_len = try def.compressZlib(chunk_src, comp_buf, null);
    try std.testing.expectEqual(steady_bytes, engine.allocatedBytes());
    try std.testing.expectEqual(@as(u8, 0x04), comp_buf[2] & 0x06);
    try std.testing.expect(comp_len <= 39000);

    try decompressZlib(comp_buf[0..comp_len], dec_buf, .none, null);
    try std.testing.expectEqualSlices(u8, chunk_src, dec_buf);

    var tiny_out: [64]u8 = undefined;
    var tiny_dec: [8]u8 = undefined;
    const tiny_in = "abcdefgh";
    const tiny_len = try def.compressZlib(tiny_in, &tiny_out, null);
    try std.testing.expectEqual(@as(u8, 0x02), tiny_out[2] & 0x06);
    try decompressZlib(tiny_out[0..tiny_len], &tiny_dec, .none, null);
    try std.testing.expectEqualSlices(u8, tiny_in, &tiny_dec);

    var zero_match_src: [512]u8 = undefined;
    for (0..512) |idx| {
        const hi: u8 = @intCast(0xE0 + ((idx * 7) & 0x07));
        zero_match_src[idx] = if ((idx & 1) == 0) hi else @intCast(0x90 + ((idx >> 1) & 0x3F));
    }
    var zm_comp: [1024]u8 = undefined;
    var zm_dec: [512]u8 = undefined;
    const zm_len = try def.compressZlib(&zero_match_src, &zm_comp, null);
    try std.testing.expectEqual(@as(u8, 0x04), zm_comp[2] & 0x06);
    try decompressZlib(zm_comp[0..zm_len], &zm_dec, .none, null);
    try std.testing.expectEqualSlices(u8, &zero_match_src, &zm_dec);

    const multi_len: usize = 200_000;
    const multi_src = try gpa.alloc(u8, multi_len);
    defer gpa.free(multi_src);
    for (0..multi_len) |idx| {
        multi_src[idx] = @intCast(((idx / 16) *% 13 + (idx & 15)) & 0x7F);
    }
    const multi_comp = try gpa.alloc(u8, multi_len + 1024);
    defer gpa.free(multi_comp);
    const multi_dec = try gpa.alloc(u8, multi_len);
    defer gpa.free(multi_dec);

    try std.testing.expect(cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_baseline)));
    const adler_base = computeAdler32(multi_src);
    try std.testing.expectEqual(std.hash.Adler32.hash(multi_src), adler_base);

    if (builtin.cpu.arch == .x86_64 and cpu_features.hardwareSimdLevel() == .avx2) {
        try std.testing.expect(cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_avx2)));
        const adler_avx2 = computeAdler32(multi_src);
        try std.testing.expectEqual(adler_base, adler_avx2);
    }
    try std.testing.expect(cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto)));

    const multi_comp_len = try def.compressZlib(multi_src, multi_comp, null);
    try std.testing.expectEqual(steady_bytes, engine.allocatedBytes());
    try decompressZlib(multi_comp[0..multi_comp_len], multi_dec, .none, null);
    try std.testing.expectEqualSlices(u8, multi_src, multi_dec);
}

test "length-limited canonical huffman handles deep fibonacci frequencies <= 15 and <= 7 bits" {
    var fib_freqs: [32]u32 = .{0} ** 32;
    fib_freqs[0] = 1;
    fib_freqs[1] = 1;
    for (2..22) |idx| {
        fib_freqs[idx] = fib_freqs[idx - 1] + fib_freqs[idx - 2];
    }
    var codes32: [32]u16 = undefined;
    var bits32: [32]u5 = undefined;
    _ = buildCanonicalHuffman(&fib_freqs, &codes32, &bits32, 15, true);
    var kraft15: u32 = 0;
    for (bits32) |b| {
        try std.testing.expect(b <= 15);
        if (b != 0) kraft15 += (@as(u32, 1) << @intCast(15 - b));
    }
    try std.testing.expectEqual(@as(u32, 1 << 15), kraft15);

    var clen_fib: [19]u32 = .{0} ** 19;
    clen_fib[0] = 1;
    clen_fib[1] = 1;
    for (2..14) |idx| {
        clen_fib[idx] = clen_fib[idx - 1] + clen_fib[idx - 2];
    }
    var codes19: [19]u16 = undefined;
    var bits19: [19]u5 = undefined;
    _ = buildCanonicalHuffman(&clen_fib, &codes19, &bits19, 7, false);
    var kraft7: u32 = 0;
    for (bits19) |b| {
        try std.testing.expect(b <= 7);
        if (b != 0) kraft7 += (@as(u32, 1) << @intCast(7 - b));
    }
    try std.testing.expectEqual(@as(u32, 1 << 7), kraft7);
}
