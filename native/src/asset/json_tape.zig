const std = @import("std");

pub const MAX_SUPPORTED_DEPTH: u32 = 255;
pub const MAX_SLICE_OFFSET: u32 = 0x0FFF_FFFF;
pub const FLAG_ASCII: u4 = 1;

pub const ParseError = error{
    InvalidArg,
    BufferTooSmall,
    FallbackRequired,
};

pub const AssetFaultMode = enum(u32) {
    none = 0,
    drop_last_object_field = 1,
    skip_string_unescape = 2,

    pub fn fromRaw(raw: u32) ?AssetFaultMode {
        return switch (raw) {
            0 => .none,
            1 => .drop_last_object_field,
            2 => .skip_string_unescape,
            else => null,
        };
    }
};

pub const TapeTag = enum(u4) {
    object_start = 0,
    object_end = 1,
    array_start = 2,
    array_end = 3,
    key_raw = 4,
    key_unescaped = 5,
    str_raw = 6,
    str_unescaped = 7,
    number = 8,
    bool_true = 9,
    bool_false = 10,
    null_val = 11,
};

pub const JsonParseConfig = extern struct {
    max_depth: u32,
    fault_mode: u32,
    flags: u64,
};

pub const AssetStats = extern struct {
    documents_parsed: u64,
    bytes_scanned: u64,
    tokens_emitted: u64,
    strings_unescaped: u64,
};

comptime {
    std.debug.assert(@sizeOf(JsonParseConfig) == 16);
    std.debug.assert(@alignOf(JsonParseConfig) == 8);
    std.debug.assert(@offsetOf(JsonParseConfig, "max_depth") == 0);
    std.debug.assert(@offsetOf(JsonParseConfig, "fault_mode") == 4);
    std.debug.assert(@offsetOf(JsonParseConfig, "flags") == 8);

    std.debug.assert(@sizeOf(AssetStats) == 32);
    std.debug.assert(@alignOf(AssetStats) == 8);
    std.debug.assert(@offsetOf(AssetStats, "documents_parsed") == 0);
    std.debug.assert(@offsetOf(AssetStats, "bytes_scanned") == 8);
    std.debug.assert(@offsetOf(AssetStats, "tokens_emitted") == 16);
    std.debug.assert(@offsetOf(AssetStats, "strings_unescaped") == 24);
}

pub inline fn packTapeWord(tag: TapeTag, flags: u4, offset: u32, length: u32) u64 {
    return @as(u64, @intFromEnum(tag)) |
        (@as(u64, flags) << 4) |
        (@as(u64, offset & MAX_SLICE_OFFSET) << 8) |
        (@as(u64, length & MAX_SLICE_OFFSET) << 36);
}

pub inline fn unpackTag(word: u64) TapeTag {
    return @enumFromInt(@as(u4, @truncate(word & 0xF)));
}

pub inline fn unpackFlags(word: u64) u4 {
    return @truncate((word >> 4) & 0xF);
}

pub inline fn unpackOffset(word: u64) u32 {
    return @truncate((word >> 8) & MAX_SLICE_OFFSET);
}

pub inline fn unpackLength(word: u64) u32 {
    return @truncate(word >> 36);
}

const Frame = struct {
    is_object: bool,
    start_tape_idx: u32,
    elem_count: u32,
    last_field_tape_idx: u32,
};

const State = enum {
    expect_value,
    expect_key,
    after_value,
};

pub const ParseOutcome = struct {
    tape_len: u32,
    str_len: u32,
    stats: AssetStats,
};

inline fn isWhitespace(b: u8) bool {
    return b == ' ' or b == '\n' or b == '\r' or b == '\t';
}

inline fn skipWhitespace(src: []const u8, start: usize) usize {
    var pos = start;
    const len = src.len;
    while (pos + 16 <= len) {
        const chunk: @Vector(16, u8) = src[pos..][0..16].*;
        const sp = chunk == @as(@Vector(16, u8), @splat(' '));
        const nl = chunk == @as(@Vector(16, u8), @splat('\n'));
        const cr = chunk == @as(@Vector(16, u8), @splat('\r'));
        const tb = chunk == @as(@Vector(16, u8), @splat('\t'));
        const ws = sp | nl | cr | tb;
        const ws_bits: u16 = @bitCast(ws);
        const non_ws: u16 = ~ws_bits;
        if (non_ws == 0) {
            pos += 16;
        } else {
            return pos + @ctz(non_ws);
        }
    }
    while (pos < len and isWhitespace(src[pos])) : (pos += 1) {}
    return pos;
}

inline fn validateUtf8Sequence(src: []const u8, pos: usize) ?usize {
    const b0 = src[pos];
    const rem = src.len - pos;
    if (b0 >= 0xC2 and b0 <= 0xDF) {
        if (rem < 2) return null;
        const b1 = src[pos + 1];
        if ((b1 & 0xC0) != 0x80) return null;
        return 2;
    } else if (b0 == 0xE0) {
        if (rem < 3) return null;
        const b1 = src[pos + 1];
        const b2 = src[pos + 2];
        if (b1 < 0xA0 or b1 > 0xBF or (b2 & 0xC0) != 0x80) return null;
        return 3;
    } else if ((b0 >= 0xE1 and b0 <= 0xEC) or (b0 >= 0xEE and b0 <= 0xEF)) {
        if (rem < 3) return null;
        const b1 = src[pos + 1];
        const b2 = src[pos + 2];
        if ((b1 & 0xC0) != 0x80 or (b2 & 0xC0) != 0x80) return null;
        return 3;
    } else if (b0 == 0xED) {
        if (rem < 3) return null;
        const b1 = src[pos + 1];
        const b2 = src[pos + 2];
        if (b1 < 0x80 or b1 > 0x9F or (b2 & 0xC0) != 0x80) return null;
        return 3;
    } else if (b0 == 0xF0) {
        if (rem < 4) return null;
        const b1 = src[pos + 1];
        const b2 = src[pos + 2];
        const b3 = src[pos + 3];
        if (b1 < 0x90 or b1 > 0xBF or (b2 & 0xC0) != 0x80 or (b3 & 0xC0) != 0x80) return null;
        return 4;
    } else if (b0 >= 0xF1 and b0 <= 0xF3) {
        if (rem < 4) return null;
        const b1 = src[pos + 1];
        const b2 = src[pos + 2];
        const b3 = src[pos + 3];
        if ((b1 & 0xC0) != 0x80 or (b2 & 0xC0) != 0x80 or (b3 & 0xC0) != 0x80) return null;
        return 4;
    } else if (b0 == 0xF4) {
        if (rem < 4) return null;
        const b1 = src[pos + 1];
        const b2 = src[pos + 2];
        const b3 = src[pos + 3];
        if (b1 < 0x80 or b1 > 0x8F or (b2 & 0xC0) != 0x80 or (b3 & 0xC0) != 0x80) return null;
        return 4;
    }
    return null;
}

inline fn parseHex4(src: []const u8, pos: usize) ?u16 {
    if (pos + 4 > src.len) return null;
    var acc: u16 = 0;
    inline for (0..4) |i| {
        const c = src[pos + i];
        const nib: u16 = switch (c) {
            '0'...'9' => c - '0',
            'a'...'f' => c - 'a' + 10,
            'A'...'F' => c - 'A' + 10,
            else => return null,
        };
        acc = (acc << 4) | nib;
    }
    return acc;
}

inline fn encodeUtf8Codepoint(cp: u21, dst: []u8, pos: u32) ParseError!u32 {
    const p: usize = pos;
    if (cp <= 0x7F) {
        if (p + 1 > dst.len) return error.BufferTooSmall;
        dst[p] = @intCast(cp);
        return pos + 1;
    } else if (cp <= 0x7FF) {
        if (p + 2 > dst.len) return error.BufferTooSmall;
        dst[p] = @intCast(0xC0 | (cp >> 6));
        dst[p + 1] = @intCast(0x80 | (cp & 0x3F));
        return pos + 2;
    } else if (cp <= 0xFFFF) {
        if (p + 3 > dst.len) return error.BufferTooSmall;
        dst[p] = @intCast(0xE0 | (cp >> 12));
        dst[p + 1] = @intCast(0x80 | ((cp >> 6) & 0x3F));
        dst[p + 2] = @intCast(0x80 | (cp & 0x3F));
        return pos + 3;
    } else {
        if (p + 4 > dst.len) return error.BufferTooSmall;
        dst[p] = @intCast(0xF0 | (cp >> 18));
        dst[p + 1] = @intCast(0x80 | ((cp >> 12) & 0x3F));
        dst[p + 2] = @intCast(0x80 | ((cp >> 6) & 0x3F));
        dst[p + 3] = @intCast(0x80 | (cp & 0x3F));
        return pos + 4;
    }
}

fn parseString(
    src: []const u8,
    quote_pos: usize,
    is_key: bool,
    fault_mode: AssetFaultMode,
    out_tape: []u64,
    tape_pos: *u32,
    out_str_buf: []u8,
    str_pos: *u32,
    strings_unescaped: *u64,
) ParseError!usize {
    var pos = quote_pos + 1;
    const raw_start = pos;
    const len = src.len;
    var raw_high_bit: u8 = 0;

    while (pos < len) {
        while (pos + 16 <= len) {
            const chunk: @Vector(16, u8) = src[pos..][0..16].*;
            const is_q = chunk == @as(@Vector(16, u8), @splat('"'));
            const is_bs = chunk == @as(@Vector(16, u8), @splat('\\'));
            const is_ctrl = chunk < @as(@Vector(16, u8), @splat(0x20));
            const is_hi = chunk >= @as(@Vector(16, u8), @splat(0x80));
            const special_bits: u16 = @bitCast(is_q | is_bs | is_ctrl | is_hi);
            if (special_bits == 0) {
                pos += 16;
                continue;
            }
            pos += @ctz(special_bits);
            break;
        }
        if (pos >= len) return error.FallbackRequired;
        const b = src[pos];
        if (b == '"') {
            if (tape_pos.* >= out_tape.len) return error.BufferTooSmall;
            const tag: TapeTag = if (is_key) .key_raw else .str_raw;
            const flags: u4 = if (raw_high_bit == 0) FLAG_ASCII else 0;
            out_tape[tape_pos.*] = packTapeWord(
                tag,
                flags,
                @intCast(raw_start),
                @intCast(pos - raw_start),
            );
            tape_pos.* += 1;
            return pos + 1;
        } else if (b == '\\') {
            return parseEscapedStringTail(
                src,
                raw_start,
                pos,
                raw_high_bit,
                is_key,
                fault_mode,
                out_tape,
                tape_pos,
                out_str_buf,
                str_pos,
                strings_unescaped,
            );
        } else if (b < 0x20) {
            return error.FallbackRequired;
        } else if (b >= 0x80) {
            const seq_len = validateUtf8Sequence(src, pos) orelse return error.FallbackRequired;
            raw_high_bit = 0x80;
            pos += seq_len;
        } else {
            pos += 1;
        }
    }
    return error.FallbackRequired;
}

fn parseEscapedStringTail(
    src: []const u8,
    raw_start: usize,
    first_bs_pos: usize,
    initial_high_bit: u8,
    is_key: bool,
    fault_mode: AssetFaultMode,
    out_tape: []u64,
    tape_pos: *u32,
    out_str_buf: []u8,
    str_pos: *u32,
    strings_unescaped: *u64,
) ParseError!usize {
    const str_start = str_pos.*;
    var write_pos = str_start;
    const prefix_len = first_bs_pos - raw_start;
    if (@as(usize, write_pos) + prefix_len > out_str_buf.len) return error.BufferTooSmall;
    if (prefix_len > 0) {
        @memcpy(out_str_buf[write_pos .. write_pos + @as(u32, @intCast(prefix_len))], src[raw_start..first_bs_pos]);
        write_pos += @intCast(prefix_len);
    }

    var raw_high_bit: u8 = initial_high_bit;
    var unesc_high_bit: u8 = initial_high_bit;
    var pos = first_bs_pos;
    const len = src.len;

    while (pos < len) {
        const b = src[pos];
        if (b == '"') {
            strings_unescaped.* += 1;
            if (tape_pos.* >= out_tape.len) return error.BufferTooSmall;
            if (fault_mode == .skip_string_unescape) {
                const tag: TapeTag = if (is_key) .key_raw else .str_raw;
                const flags: u4 = if (raw_high_bit == 0) FLAG_ASCII else 0;
                out_tape[tape_pos.*] = packTapeWord(
                    tag,
                    flags,
                    @intCast(raw_start),
                    @intCast(pos - raw_start),
                );
                tape_pos.* += 1;
                return pos + 1;
            }
            const unesc_len = write_pos - str_start;
            str_pos.* = write_pos;
            const tag: TapeTag = if (is_key) .key_unescaped else .str_unescaped;
            const flags: u4 = if (unesc_high_bit == 0) FLAG_ASCII else 0;
            out_tape[tape_pos.*] = packTapeWord(
                tag,
                flags,
                str_start,
                unesc_len,
            );
            tape_pos.* += 1;
            return pos + 1;
        } else if (b == '\\') {
            if (pos + 1 >= len) return error.FallbackRequired;
            const esc = src[pos + 1];
            switch (esc) {
                '"', '\\', '/' => {
                    if (write_pos >= out_str_buf.len) return error.BufferTooSmall;
                    out_str_buf[write_pos] = esc;
                    write_pos += 1;
                    pos += 2;
                },
                'b' => {
                    if (write_pos >= out_str_buf.len) return error.BufferTooSmall;
                    out_str_buf[write_pos] = 0x08;
                    write_pos += 1;
                    pos += 2;
                },
                'f' => {
                    if (write_pos >= out_str_buf.len) return error.BufferTooSmall;
                    out_str_buf[write_pos] = 0x0C;
                    write_pos += 1;
                    pos += 2;
                },
                'n' => {
                    if (write_pos >= out_str_buf.len) return error.BufferTooSmall;
                    out_str_buf[write_pos] = 0x0A;
                    write_pos += 1;
                    pos += 2;
                },
                'r' => {
                    if (write_pos >= out_str_buf.len) return error.BufferTooSmall;
                    out_str_buf[write_pos] = 0x0D;
                    write_pos += 1;
                    pos += 2;
                },
                't' => {
                    if (write_pos >= out_str_buf.len) return error.BufferTooSmall;
                    out_str_buf[write_pos] = 0x09;
                    write_pos += 1;
                    pos += 2;
                },
                'u' => {
                    const u_hi = parseHex4(src, pos + 2) orelse return error.FallbackRequired;
                    pos += 6;
                    if (u_hi >= 0xDC00 and u_hi <= 0xDFFF) {
                        return error.FallbackRequired;
                    }
                    var codepoint: u21 = u_hi;
                    if (u_hi >= 0xD800 and u_hi <= 0xDBFF) {
                        if (pos + 6 > len or src[pos] != '\\' or src[pos + 1] != 'u') {
                            return error.FallbackRequired;
                        }
                        const u_lo = parseHex4(src, pos + 2) orelse return error.FallbackRequired;
                        if (u_lo < 0xDC00 or u_lo > 0xDFFF) {
                            return error.FallbackRequired;
                        }
                        pos += 6;
                        codepoint = 0x10000 + ((@as(u21, u_hi - 0xD800) << 10) | @as(u21, u_lo - 0xDC00));
                    }
                    if (codepoint >= 0x80) {
                        unesc_high_bit = 0x80;
                    }
                    write_pos = try encodeUtf8Codepoint(codepoint, out_str_buf, write_pos);
                },
                else => return error.FallbackRequired,
            }
        } else if (b < 0x20) {
            return error.FallbackRequired;
        } else if (b >= 0x80) {
            const seq_len = validateUtf8Sequence(src, pos) orelse return error.FallbackRequired;
            if (@as(usize, write_pos) + seq_len > out_str_buf.len) return error.BufferTooSmall;
            @memcpy(out_str_buf[write_pos .. write_pos + @as(u32, @intCast(seq_len))], src[pos .. pos + seq_len]);
            write_pos += @intCast(seq_len);
            raw_high_bit = 0x80;
            unesc_high_bit = 0x80;
            pos += seq_len;
        } else {
            const run_start = pos;
            pos += 1;
            while (pos < len) {
                const c = src[pos];
                if (c == '"' or c == '\\' or c < 0x20 or c >= 0x80) break;
                pos += 1;
            }
            const run_len = pos - run_start;
            if (@as(usize, write_pos) + run_len > out_str_buf.len) return error.BufferTooSmall;
            @memcpy(out_str_buf[write_pos .. write_pos + @as(u32, @intCast(run_len))], src[run_start..pos]);
            write_pos += @intCast(run_len);
        }
    }
    return error.FallbackRequired;
}

inline fn parseNumber(src: []const u8, start: usize) ?usize {
    var pos = start;
    const len = src.len;
    if (pos < len and src[pos] == '-') {
        pos += 1;
    }
    if (pos >= len) return null;

    if (src[pos] == '0') {
        pos += 1;
        if (pos < len and src[pos] >= '0' and src[pos] <= '9') {
            return null;
        }
    } else if (src[pos] >= '1' and src[pos] <= '9') {
        pos += 1;
        while (pos < len and src[pos] >= '0' and src[pos] <= '9') : (pos += 1) {}
    } else {
        return null;
    }

    if (pos < len and src[pos] == '.') {
        pos += 1;
        if (pos >= len or src[pos] < '0' or src[pos] > '9') return null;
        pos += 1;
        while (pos < len and src[pos] >= '0' and src[pos] <= '9') : (pos += 1) {}
    }

    if (pos < len and (src[pos] == 'e' or src[pos] == 'E')) {
        pos += 1;
        if (pos < len and (src[pos] == '+' or src[pos] == '-')) {
            pos += 1;
        }
        if (pos >= len or src[pos] < '0' or src[pos] > '9') return null;
        pos += 1;
        while (pos < len and src[pos] >= '0' and src[pos] <= '9') : (pos += 1) {}
    }

    if (pos - start > 63) return null;
    return pos;
}

pub fn parseJsonUtf8(
    src: []const u8,
    cfg: JsonParseConfig,
    out_tape: []u64,
    out_str_buf: []u8,
) ParseError!ParseOutcome {
    const fault_mode = AssetFaultMode.fromRaw(cfg.fault_mode) orelse return error.InvalidArg;
    if (src.len == 0 or src.len > MAX_SLICE_OFFSET) {
        return error.FallbackRequired;
    }

    const max_depth: u32 = if (cfg.max_depth == 0 or cfg.max_depth > MAX_SUPPORTED_DEPTH)
        MAX_SUPPORTED_DEPTH
    else
        cfg.max_depth;

    var stack: [MAX_SUPPORTED_DEPTH]Frame = undefined;
    var depth: u32 = 0;
    var tape_pos: u32 = 0;
    var str_pos: u32 = 0;
    var strings_unescaped: u64 = 0;
    var pos: usize = 0;
    const len = src.len;
    var state: State = .expect_value;

    while (true) {
        switch (state) {
            .expect_value => {
                pos = skipWhitespace(src, pos);
                if (pos >= len) return error.FallbackRequired;
                const c = src[pos];
                switch (c) {
                    '{' => {
                        if (depth >= max_depth) return error.FallbackRequired;
                        if (tape_pos >= out_tape.len) return error.BufferTooSmall;
                        const start_idx = tape_pos;
                        out_tape[tape_pos] = packTapeWord(.object_start, 0, 0, 0);
                        tape_pos += 1;
                        pos += 1;
                        pos = skipWhitespace(src, pos);
                        if (pos >= len) return error.FallbackRequired;
                        if (src[pos] == '}') {
                            pos += 1;
                            if (tape_pos >= out_tape.len) return error.BufferTooSmall;
                            out_tape[tape_pos] = packTapeWord(.object_end, 0, 0, 0);
                            tape_pos += 1;
                            state = .after_value;
                        } else {
                            stack[depth] = .{
                                .is_object = true,
                                .start_tape_idx = start_idx,
                                .elem_count = 0,
                                .last_field_tape_idx = tape_pos,
                            };
                            depth += 1;
                            state = .expect_key;
                        }
                    },
                    '[' => {
                        if (depth >= max_depth) return error.FallbackRequired;
                        if (tape_pos >= out_tape.len) return error.BufferTooSmall;
                        const start_idx = tape_pos;
                        out_tape[tape_pos] = packTapeWord(.array_start, 0, 0, 0);
                        tape_pos += 1;
                        pos += 1;
                        pos = skipWhitespace(src, pos);
                        if (pos >= len) return error.FallbackRequired;
                        if (src[pos] == ']') {
                            pos += 1;
                            if (tape_pos >= out_tape.len) return error.BufferTooSmall;
                            out_tape[tape_pos] = packTapeWord(.array_end, 0, 0, 0);
                            tape_pos += 1;
                            state = .after_value;
                        } else {
                            stack[depth] = .{
                                .is_object = false,
                                .start_tape_idx = start_idx,
                                .elem_count = 0,
                                .last_field_tape_idx = 0,
                            };
                            depth += 1;
                            state = .expect_value;
                        }
                    },
                    '"' => {
                        pos = try parseString(
                            src,
                            pos,
                            false,
                            fault_mode,
                            out_tape,
                            &tape_pos,
                            out_str_buf,
                            &str_pos,
                            &strings_unescaped,
                        );
                        state = .after_value;
                    },
                    '-', '0'...'9' => {
                        const num_end = parseNumber(src, pos) orelse return error.FallbackRequired;
                        if (tape_pos >= out_tape.len) return error.BufferTooSmall;
                        out_tape[tape_pos] = packTapeWord(
                            .number,
                            FLAG_ASCII,
                            @intCast(pos),
                            @intCast(num_end - pos),
                        );
                        tape_pos += 1;
                        pos = num_end;
                        state = .after_value;
                    },
                    't' => {
                        if (pos + 4 > len or !std.mem.eql(u8, src[pos .. pos + 4], "true")) {
                            return error.FallbackRequired;
                        }
                        if (tape_pos >= out_tape.len) return error.BufferTooSmall;
                        out_tape[tape_pos] = packTapeWord(.bool_true, 0, 0, 0);
                        tape_pos += 1;
                        pos += 4;
                        state = .after_value;
                    },
                    'f' => {
                        if (pos + 5 > len or !std.mem.eql(u8, src[pos .. pos + 5], "false")) {
                            return error.FallbackRequired;
                        }
                        if (tape_pos >= out_tape.len) return error.BufferTooSmall;
                        out_tape[tape_pos] = packTapeWord(.bool_false, 0, 0, 0);
                        tape_pos += 1;
                        pos += 5;
                        state = .after_value;
                    },
                    'n' => {
                        if (pos + 4 > len or !std.mem.eql(u8, src[pos .. pos + 4], "null")) {
                            return error.FallbackRequired;
                        }
                        if (tape_pos >= out_tape.len) return error.BufferTooSmall;
                        out_tape[tape_pos] = packTapeWord(.null_val, 0, 0, 0);
                        tape_pos += 1;
                        pos += 4;
                        state = .after_value;
                    },
                    else => return error.FallbackRequired,
                }
            },
            .expect_key => {
                pos = skipWhitespace(src, pos);
                if (pos >= len or src[pos] != '"') return error.FallbackRequired;
                stack[depth - 1].last_field_tape_idx = tape_pos;
                pos = try parseString(
                    src,
                    pos,
                    true,
                    fault_mode,
                    out_tape,
                    &tape_pos,
                    out_str_buf,
                    &str_pos,
                    &strings_unescaped,
                );
                pos = skipWhitespace(src, pos);
                if (pos >= len or src[pos] != ':') return error.FallbackRequired;
                pos += 1;
                state = .expect_value;
            },
            .after_value => {
                var advanced = false;
                while (depth > 0) {
                    stack[depth - 1].elem_count += 1;
                    pos = skipWhitespace(src, pos);
                    if (pos >= len) return error.FallbackRequired;
                    const c = src[pos];
                    if (stack[depth - 1].is_object) {
                        if (c == ',') {
                            pos += 1;
                            state = .expect_key;
                            advanced = true;
                            break;
                        } else if (c == '}') {
                            pos += 1;
                            depth -= 1;
                            var frame = stack[depth];
                            if (fault_mode == .drop_last_object_field and frame.elem_count >= 1) {
                                tape_pos = frame.last_field_tape_idx;
                                frame.elem_count -= 1;
                            }
                            out_tape[frame.start_tape_idx] = packTapeWord(.object_start, 0, frame.elem_count, 0);
                            if (tape_pos >= out_tape.len) return error.BufferTooSmall;
                            out_tape[tape_pos] = packTapeWord(.object_end, 0, 0, 0);
                            tape_pos += 1;
                        } else {
                            return error.FallbackRequired;
                        }
                    } else {
                        if (c == ',') {
                            pos += 1;
                            pos = skipWhitespace(src, pos);
                            if (pos >= len or src[pos] == ']') return error.FallbackRequired;
                            state = .expect_value;
                            advanced = true;
                            break;
                        } else if (c == ']') {
                            pos += 1;
                            depth -= 1;
                            const frame = stack[depth];
                            out_tape[frame.start_tape_idx] = packTapeWord(.array_start, 0, frame.elem_count, 0);
                            if (tape_pos >= out_tape.len) return error.BufferTooSmall;
                            out_tape[tape_pos] = packTapeWord(.array_end, 0, 0, 0);
                            tape_pos += 1;
                        } else {
                            return error.FallbackRequired;
                        }
                    }
                }
                if (!advanced) {
                    pos = skipWhitespace(src, pos);
                    if (pos != len) return error.FallbackRequired;
                    return .{
                        .tape_len = tape_pos,
                        .str_len = str_pos,
                        .stats = .{
                            .documents_parsed = 1,
                            .bytes_scanned = src.len,
                            .tokens_emitted = tape_pos,
                            .strings_unescaped = strings_unescaped,
                        },
                    };
                }
            },
        }
    }
}
