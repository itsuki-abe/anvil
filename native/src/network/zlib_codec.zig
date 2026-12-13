const std = @import("std");
const flate = std.compress.flate;
const anvil = @import("anvil");
const bp = anvil.broadphase;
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

const FixedCode = struct {
    code: u16,
    bits: u5,
};

const fixed_lit_table: [288]FixedCode = blk: {
    var tbl: [288]FixedCode = undefined;
    var sym: u16 = 0;
    while (sym <= 143) : (sym += 1) {
        const raw: u8 = @intCast(0x30 + sym);
        tbl[sym] = .{ .code = @bitReverse(raw), .bits = 8 };
    }
    while (sym <= 255) : (sym += 1) {
        const raw: u9 = @intCast(0x190 + (sym - 144));
        tbl[sym] = .{ .code = @bitReverse(raw), .bits = 9 };
    }
    while (sym <= 279) : (sym += 1) {
        const raw: u7 = @intCast(sym - 256);
        tbl[sym] = .{ .code = @bitReverse(raw), .bits = 7 };
    }
    while (sym <= 287) : (sym += 1) {
        const raw: u8 = @intCast(0xC0 + (sym - 280));
        tbl[sym] = .{ .code = @bitReverse(raw), .bits = 8 };
    }
    break :blk tbl;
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

inline fn encodeDist(dist: u16) struct { code5: u5, extra_val: u16, extra_bits: u4 } {
    if (dist <= 4) {
        const idx: u5 = @intCast(dist - 1);
        return .{ .code5 = @bitReverse(idx), .extra_val = 0, .extra_bits = 0 };
    }
    const d1 = dist - 1;
    const msb: u5 = @intCast(15 - @clz(d1));
    const eb: u4 = @intCast(msb - 1);
    const idx: u5 = (msb << 1) + @as(u5, @intCast((d1 >> eb) & 1));
    return .{
        .code5 = @bitReverse(idx),
        .extra_val = dist - dist_base[idx],
        .extra_bits = dist_extra[idx],
    };
}

const HashSlot = struct {
    gen: u32,
    pos: u32,
};

const HASH_BITS = 13;
const HASH_SIZE = 1 << HASH_BITS;
const HASH_SHIFT = 32 - HASH_BITS;

pub const NetDeflater = struct {
    engine: *bp.Engine,
    fault_mode: v21.NetworkFaultMode,
    gen: u32,
    ht: [HASH_SIZE]HashSlot,

    pub fn create(engine: *bp.Engine, fault_mode: v21.NetworkFaultMode) CodecError!*NetDeflater {
        const alloc = engine.allocator();
        const self = alloc.create(NetDeflater) catch return error.OutOfMemory;
        engine.retain();
        self.engine = engine;
        self.fault_mode = fault_mode;
        self.gen = 1;
        @memset(&self.ht, .{ .gen = 0, .pos = 0 });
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

        var adler = std.hash.Adler32.hash(src);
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

        if (self.tryCompressFixedZlib(src, dst, adler, stored_total)) |written| {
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

    fn tryCompressFixedZlib(
        self: *NetDeflater,
        src: []const u8,
        dst: []u8,
        adler: u32,
        stored_total: usize,
    ) error{ BufferTooSmall, UseStoredFallback }!usize {
        if (dst.len < 10) return error.BufferTooSmall;

        self.gen +%= 1;
        if (self.gen == 0) {
            @memset(&self.ht, .{ .gen = 0, .pos = 0 });
            self.gen = 1;
        }
        const cur_gen = self.gen;

        dst[0] = 0x78;
        dst[1] = 0x01;
        var out_pos: usize = 2;

        var bit_buf: u64 = 0b011;
        var bit_cnt: u7 = 3;

        var i: usize = 0;
        const limit4 = src.len -| 4;
        while (i < limit4) {
            const w4 = std.mem.readInt(u32, src[i..][0..4], .little);
            const h: usize = @intCast((w4 *% 0x1E35_A7BD) >> HASH_SHIFT);
            const prev = self.ht[h];
            self.ht[h] = .{ .gen = cur_gen, .pos = @intCast(i) };

            if (prev.gen == cur_gen and i > prev.pos and (i - prev.pos) <= flate.history_len) {
                const mpos: usize = prev.pos;
                if (std.mem.readInt(u32, src[mpos..][0..4], .little) == w4) {
                    var mlen: usize = 4;
                    const max_mlen = @min(@as(usize, 258), src.len - i);
                    while (mlen + 8 <= max_mlen) {
                        const a = std.mem.readInt(u64, src[i + mlen ..][0..8], .little);
                        const b = std.mem.readInt(u64, src[mpos + mlen ..][0..8], .little);
                        const diff = a ^ b;
                        if (diff != 0) {
                            mlen += (@ctz(diff) >> 3);
                            break;
                        }
                        mlen += 8;
                    } else {
                        while (mlen < max_mlen and src[i + mlen] == src[mpos + mlen]) : (mlen += 1) {}
                    }

                    const dist: u16 = @intCast(i - mpos);
                    const le = len_lut[mlen];
                    const lc = fixed_lit_table[le.sym];
                    const de = encodeDist(dist);

                    var combined: u64 = lc.code;
                    var cbits: u6 = lc.bits;
                    if (le.extra_bits != 0) {
                        combined |= (@as(u64, le.extra_val) << cbits);
                        cbits += le.extra_bits;
                    }
                    combined |= (@as(u64, de.code5) << cbits);
                    cbits += 5;
                    if (de.extra_bits != 0) {
                        combined |= (@as(u64, de.extra_val) << cbits);
                        cbits += de.extra_bits;
                    }

                    if (bit_cnt + cbits >= 64) {
                        if (out_pos + 8 > dst.len) {
                            return if (dst.len >= stored_total) error.UseStoredFallback else error.BufferTooSmall;
                        }
                        std.mem.writeInt(u64, dst[out_pos..][0..8], bit_buf, .little);
                        const bytes_out: usize = bit_cnt >> 3;
                        out_pos += bytes_out;
                        if (src.len >= 64 and out_pos + 6 >= stored_total) return error.UseStoredFallback;
                        bit_buf >>= @intCast(bytes_out << 3);
                        bit_cnt &= 7;
                    }
                    bit_buf |= (combined << @intCast(bit_cnt));
                    bit_cnt += cbits;

                    if (i + 2 < limit4) {
                        const w_mid = std.mem.readInt(u32, src[i + 2 ..][0..4], .little);
                        const h_mid: usize = @intCast((w_mid *% 0x1E35_A7BD) >> HASH_SHIFT);
                        self.ht[h_mid] = .{ .gen = cur_gen, .pos = @intCast(i + 2) };
                    }
                    i += mlen;
                    continue;
                }
            }

            const lc = fixed_lit_table[src[i]];
            if (bit_cnt + lc.bits >= 64) {
                if (out_pos + 8 > dst.len) {
                    return if (dst.len >= stored_total) error.UseStoredFallback else error.BufferTooSmall;
                }
                std.mem.writeInt(u64, dst[out_pos..][0..8], bit_buf, .little);
                const bytes_out: usize = bit_cnt >> 3;
                out_pos += bytes_out;
                if (src.len >= 64 and out_pos + 6 >= stored_total) return error.UseStoredFallback;
                bit_buf >>= @intCast(bytes_out << 3);
                bit_cnt &= 7;
            }
            bit_buf |= (@as(u64, lc.code) << @intCast(bit_cnt));
            bit_cnt += lc.bits;
            i += 1;
        }

        while (i < src.len) : (i += 1) {
            const lc = fixed_lit_table[src[i]];
            if (bit_cnt + lc.bits >= 64) {
                if (out_pos + 8 > dst.len) {
                    return if (dst.len >= stored_total) error.UseStoredFallback else error.BufferTooSmall;
                }
                std.mem.writeInt(u64, dst[out_pos..][0..8], bit_buf, .little);
                const bytes_out: usize = bit_cnt >> 3;
                out_pos += bytes_out;
                bit_buf >>= @intCast(bytes_out << 3);
                bit_cnt &= 7;
            }
            bit_buf |= (@as(u64, lc.code) << @intCast(bit_cnt));
            bit_cnt += lc.bits;
        }

        if (bit_cnt + 7 >= 64) {
            if (out_pos + 8 > dst.len) {
                return if (dst.len >= stored_total) error.UseStoredFallback else error.BufferTooSmall;
            }
            std.mem.writeInt(u64, dst[out_pos..][0..8], bit_buf, .little);
            const bytes_out: usize = bit_cnt >> 3;
            out_pos += bytes_out;
            bit_buf >>= @intCast(bytes_out << 3);
            bit_cnt &= 7;
        }
        bit_cnt += 7;

        while (bit_cnt > 0) {
            if (out_pos >= dst.len) {
                return if (dst.len >= stored_total) error.UseStoredFallback else error.BufferTooSmall;
            }
            dst[out_pos] = @truncate(bit_buf);
            out_pos += 1;
            if (bit_cnt <= 8) break;
            bit_buf >>= 8;
            bit_cnt -= 8;
        }

        if (src.len >= 64 and out_pos + 4 > stored_total and dst.len >= stored_total) {
            return error.UseStoredFallback;
        }
        if (out_pos + 4 > dst.len) return error.BufferTooSmall;
        std.mem.writeInt(u32, dst[out_pos..][0..4], adler, .big);
        out_pos += 4;
        return out_pos;
    }
};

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

    var actual_adler = std.hash.Adler32.hash(dst);
    if (fault_mode == .corrupt_adler32) {
        actual_adler ^= 2;
    }
    if (actual_adler != dec.container_metadata.zlib.adler) return error.CorruptStream;

    if (out_stats) |st| {
        st.packets_decompressed +%= 1;
        st.payload_bytes_processed +%= @intCast(dst.len);
    }
}
