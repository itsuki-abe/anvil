const std = @import("std");

pub const PropertySpan = extern struct {
    key_offset: u32,
    key_len: u32,
    val_offset: u32,
    val_len: u32,
};

pub const ParseError = error{
    InvalidArg,
    BufferTooSmall,
    FallbackRequired,
};

pub const ParseOutcome = struct {
    norm_len: u32,
    spans_count: u32,
};

fn isHorizontalSpace(b: u8) bool {
    return b == ' ' or b == '\t';
}

fn isTrimSpace(b: u8) bool {
    return b == ' ' or b == '\t' or b == '\r';
}

fn trimLeadingHorizontal(s: []const u8) []const u8 {
    var i: usize = 0;
    while (i < s.len and isHorizontalSpace(s[i])) : (i += 1) {}
    return s[i..];
}

fn trimAllHorizontal(s: []const u8) []const u8 {
    var start: usize = 0;
    var end: usize = s.len;
    while (start < end and isTrimSpace(s[start])) : (start += 1) {}
    while (end > start and isTrimSpace(s[end - 1])) : (end -= 1) {}
    return s[start..end];
}

fn endsWithOddBackslashes(s: []const u8) bool {
    var count: usize = 0;
    var i: usize = s.len;
    while (i > 0 and s[i - 1] == '\\') : (i -= 1) {
        count += 1;
    }
    return (count & 1) == 1;
}

fn nextPhysicalLine(src: []const u8, cursor: *usize) ?[]const u8 {
    if (cursor.* >= src.len) return null;
    const start = cursor.*;
    const rel_nl = std.mem.indexOfScalar(u8, src[start..], '\n');
    const end = if (rel_nl) |rel| start + rel else src.len;
    cursor.* = if (rel_nl != null) end + 1 else src.len;
    const clean_end = if (end > start and src[end - 1] == '\r') end - 1 else end;
    return src[start..clean_end];
}

pub fn parseProperties(
    src_raw: []const u8,
    norm_buf: []u8,
    out_spans: []PropertySpan,
) ParseError!ParseOutcome {
    if (std.mem.indexOfScalar(u8, src_raw, 0) != null) {
        return error.FallbackRequired;
    }

    var src = src_raw;
    if (src.len >= 3 and src[0] == 0xEF and src[1] == 0xBB and src[2] == 0xBF) {
        src = src[3..];
    }

    var cursor: usize = 0;
    var norm_pos: usize = 0;
    var span_idx: usize = 0;

    while (nextPhysicalLine(src, &cursor)) |first_line| {
        const lead_trim = trimLeadingHorizontal(first_line);
        if (lead_trim.len == 0 or lead_trim[0] == '#') {
            continue;
        }

        const logical_start = norm_pos;
        if (norm_pos + first_line.len > norm_buf.len) {
            return error.BufferTooSmall;
        }
        @memcpy(norm_buf[norm_pos .. norm_pos + first_line.len], first_line);
        var logical_len: usize = first_line.len;

        while (endsWithOddBackslashes(norm_buf[logical_start .. logical_start + logical_len])) {
            logical_len -= 1;
            const cont_raw = nextPhysicalLine(src, &cursor) orelse break;
            const cont_trim = trimLeadingHorizontal(cont_raw);
            if (logical_start + logical_len + cont_trim.len > norm_buf.len) {
                return error.BufferTooSmall;
            }
            @memcpy(
                norm_buf[logical_start + logical_len .. logical_start + logical_len + cont_trim.len],
                cont_trim,
            );
            logical_len += cont_trim.len;
        }

        const logical_slice = trimAllHorizontal(norm_buf[logical_start .. logical_start + logical_len]);
        if (logical_slice.len == 0 or logical_slice[0] == '#') {
            continue;
        }

        const sep_opt = std.mem.indexOfScalar(u8, logical_slice, '=') orelse
            std.mem.indexOfScalar(u8, logical_slice, ':');

        var raw_key: []const u8 = undefined;
        var raw_val: []const u8 = undefined;
        if (sep_opt) |sep| {
            raw_key = trimAllHorizontal(logical_slice[0..sep]);
            raw_val = trimAllHorizontal(logical_slice[sep + 1 ..]);
        } else {
            raw_key = logical_slice;
            raw_val = logical_slice[logical_slice.len..];
        }

        if (raw_key.len == 0) {
            continue;
        }
        if (span_idx >= out_spans.len) {
            return error.BufferTooSmall;
        }

        const needed = raw_key.len + 1 + raw_val.len + 1;
        if (norm_pos + needed > norm_buf.len) {
            return error.BufferTooSmall;
        }

        var tmp_key_off: usize = @intFromPtr(raw_key.ptr) - @intFromPtr(norm_buf.ptr);
        var tmp_val_off: usize = @intFromPtr(raw_val.ptr) - @intFromPtr(norm_buf.ptr);
        const key_len = raw_key.len;
        const val_len = raw_val.len;

        if (tmp_val_off < norm_pos + key_len + 1) {
            if (norm_pos + logical_len + needed > norm_buf.len) {
                return error.BufferTooSmall;
            }
            const stage_base = norm_pos + logical_len;
            std.mem.copyForwards(u8, norm_buf[stage_base .. stage_base + key_len], norm_buf[tmp_key_off .. tmp_key_off + key_len]);
            std.mem.copyForwards(u8, norm_buf[stage_base + key_len .. stage_base + key_len + val_len], norm_buf[tmp_val_off .. tmp_val_off + val_len]);
            tmp_key_off = stage_base;
            tmp_val_off = stage_base + key_len;
        }

        const final_key_off = norm_pos;
        std.mem.copyForwards(u8, norm_buf[final_key_off .. final_key_off + key_len], norm_buf[tmp_key_off .. tmp_key_off + key_len]);
        norm_buf[final_key_off + key_len] = 0;

        const final_val_off = final_key_off + key_len + 1;
        std.mem.copyForwards(u8, norm_buf[final_val_off .. final_val_off + val_len], norm_buf[tmp_val_off .. tmp_val_off + val_len]);
        norm_buf[final_val_off + val_len] = 0;

        norm_pos = final_val_off + val_len + 1;
        out_spans[span_idx] = .{
            .key_offset = @intCast(final_key_off),
            .key_len = @intCast(key_len),
            .val_offset = @intCast(final_val_off),
            .val_len = @intCast(val_len),
        };
        span_idx += 1;
    }

    return .{
        .norm_len = @intCast(norm_pos),
        .spans_count = @intCast(span_idx),
    };
}
