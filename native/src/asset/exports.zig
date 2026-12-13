const std = @import("std");
const abi = @import("abi");
pub const json_tape = @import("json_tape.zig");

fn mapParseError(err: json_tape.ParseError) i32 {
    return @intFromEnum(switch (err) {
        error.InvalidArg => abi.ErrorCode.invalid_arg,
        error.BufferTooSmall => abi.ErrorCode.buffer_too_small,
        error.FallbackRequired => abi.ErrorCode.fallback_required,
    });
}

pub export fn anvil_asset_parse_json_utf8(
    utf8_ptr: ?[*]const u8,
    utf8_len: u32,
    cfg: ?*const json_tape.JsonParseConfig,
    out_tape: ?[*]u64,
    tape_cap: u32,
    out_tape_len: ?*u32,
    out_str_buf: ?[*]u8,
    str_cap: u32,
    out_str_len: ?*u32,
    out_stats: ?*json_tape.AssetStats,
) callconv(.c) i32 {
    const parse_cfg = cfg orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const tape_len_out = out_tape_len orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const str_len_out = out_str_len orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    tape_len_out.* = 0;
    str_len_out.* = 0;

    if (utf8_len > 0 and utf8_ptr == null) return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (tape_cap > 0 and out_tape == null) return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (str_cap > 0 and out_str_buf == null) return @intFromEnum(abi.ErrorCode.invalid_arg);

    var empty_u8: [0]u8 = .{};
    var empty_u64: [0]u64 = .{};

    const src_slice: []const u8 = if (utf8_len == 0) empty_u8[0..] else utf8_ptr.?[0..utf8_len];
    const tape_slice: []u64 = if (tape_cap == 0) empty_u64[0..] else out_tape.?[0..tape_cap];
    const str_slice: []u8 = if (str_cap == 0) empty_u8[0..] else out_str_buf.?[0..str_cap];

    const outcome = json_tape.parseJsonUtf8(src_slice, parse_cfg.*, tape_slice, str_slice) catch |err| {
        return mapParseError(err);
    };

    tape_len_out.* = outcome.tape_len;
    str_len_out.* = outcome.str_len;
    if (out_stats) |dst| {
        dst.* = outcome.stats;
    }
    return @intFromEnum(abi.ErrorCode.ok);
}

test "json_tape parses nested recipe, SIMD ASCII strings, surrogate pairs, and non-ASCII UTF-8" {
    const doc =
        \\{
        \\  "type": "minecraft:crafting_shaped",
        \\  "group": "wooden_slab_with_long_simd_identifier_0123456789abcdef",
        \\  "title": "日本語テスト",
        \\  "emoji": "\uD83D\uDE00\n\/\"\\",
        \\  "ascii_esc": "\u0041\t\b\f\r",
        \\  "counts": [0, -0, 64, 3.14159, -1e+12, true, false, null],
        \\  "empty_obj": {},
        \\  "empty_arr": []
        \\}
    ;

    var tape: [128]u64 = undefined;
    var str_buf: [256]u8 = undefined;
    var tape_len: u32 = 0;
    var str_len: u32 = 0;
    var stats: json_tape.AssetStats = undefined;
    const cfg: json_tape.JsonParseConfig = .{ .max_depth = 255, .fault_mode = 0, .flags = 0 };

    const rc = anvil_asset_parse_json_utf8(
        doc.ptr,
        @intCast(doc.len),
        &cfg,
        &tape,
        tape.len,
        &tape_len,
        &str_buf,
        str_buf.len,
        &str_len,
        &stats,
    );
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), rc);
    try std.testing.expectEqual(@as(u64, 1), stats.documents_parsed);
    try std.testing.expectEqual(@as(u64, doc.len), stats.bytes_scanned);
    try std.testing.expectEqual(@as(u64, tape_len), stats.tokens_emitted);
    try std.testing.expectEqual(@as(u64, 2), stats.strings_unescaped);

    try std.testing.expectEqual(json_tape.TapeTag.object_start, json_tape.unpackTag(tape[0]));
    try std.testing.expectEqual(@as(u32, 8), json_tape.unpackOffset(tape[0]));

    var found_emoji = false;
    var found_jp = false;
    var found_ascii_esc = false;
    for (tape[0..tape_len]) |w| {
        const tag = json_tape.unpackTag(w);
        const flags = json_tape.unpackFlags(w);
        const off = json_tape.unpackOffset(w);
        const l = json_tape.unpackLength(w);
        if (tag == .str_raw) {
            const s = doc[off .. off + l];
            if (std.mem.eql(u8, s, "日本語テスト")) {
                try std.testing.expectEqual(@as(u4, 0), flags);
                found_jp = true;
            }
        } else if (tag == .str_unescaped) {
            const s = str_buf[off .. off + l];
            if (std.mem.eql(u8, s, "😀\n/\"\\")) {
                try std.testing.expectEqual(@as(u4, 0), flags);
                found_emoji = true;
            } else if (std.mem.eql(u8, s, "A\t\x08\x0c\r")) {
                try std.testing.expectEqual(json_tape.FLAG_ASCII, flags);
                found_ascii_esc = true;
            }
        }
    }
    try std.testing.expect(found_jp);
    try std.testing.expect(found_emoji);
    try std.testing.expect(found_ascii_esc);
}

test "json_tape enforces strict RFC 8259 + Gson strictness rules via FALLBACK_REQUIRED" {
    const invalid_cases = [_][]const u8{
        "",
        "   \t\r\n  ",
        "\x0c{}",
        "\xef\xbb\xbf{}",
        "{'a':1}",
        "{a:1}",
        "{\"a\":1,}",
        "[1,2,]",
        "{\"a\":+1}",
        "{\"a\":01}",
        "{\"a\":-01}",
        "{\"a\":.5}",
        "{\"a\":1.}",
        "{\"a\":1e}",
        "{\"a\":1e+}",
        "{\"a\":NaN}",
        "{\"a\":Infinity}",
        "{\"a\":\"\n\"}",
        "{\"a\":\"\t\"}",
        "{\"a\":\"\x1f\"}",
        "{\"a\":\"\\'\"}",
        "{\"a\":\"\\uD800\"}",
        "{\"a\":\"\\uDC00\"}",
        "{\"a\":\"\\uD800x\"}",
        "{\"a\":\"\\uD800\\u0041\"}",
        "{\"a\":\"\xed\xa0\x80\"}",
        "{\"a\":\"\xc0\xaf\"}",
        "{\"a\":\"\xf4\x90\x80\x80\"}",
        "true 123",
        "null 123",
        "{\"a\":1}//comment",
    };

    var tape: [64]u64 = undefined;
    var str_buf: [64]u8 = undefined;
    var tape_len: u32 = 0;
    var str_len: u32 = 0;
    const cfg: json_tape.JsonParseConfig = .{ .max_depth = 255, .fault_mode = 0, .flags = 0 };

    for (invalid_cases) |bad| {
        const rc = anvil_asset_parse_json_utf8(
            bad.ptr,
            @intCast(bad.len),
            &cfg,
            &tape,
            tape.len,
            &tape_len,
            &str_buf,
            str_buf.len,
            &str_len,
            null,
        );
        try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), rc);
    }

    const del_ok = "{\"del\":\"\x7f\"}";
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_asset_parse_json_utf8(del_ok.ptr, @intCast(del_ok.len), &cfg, &tape, tape.len, &tape_len, &str_buf, str_buf.len, &str_len, null),
    );
}

test "json_tape enforces exact 255 nesting limit, buffer_too_small, invalid_arg, and fault modes" {
    var deep_255: [511]u8 = undefined;
    for (0..255) |i| deep_255[i] = '[';
    deep_255[255] = '1';
    for (0..255) |i| deep_255[256 + i] = ']';

    var deep_256: [513]u8 = undefined;
    for (0..256) |i| deep_256[i] = '[';
    deep_256[256] = '1';
    for (0..256) |i| deep_256[257 + i] = ']';

    var tape: [600]u64 = undefined;
    var str_buf: [64]u8 = undefined;
    var tape_len: u32 = 0;
    var str_len: u32 = 0;
    const cfg: json_tape.JsonParseConfig = .{ .max_depth = 255, .fault_mode = 0, .flags = 0 };

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_asset_parse_json_utf8(&deep_255, deep_255.len, &cfg, &tape, tape.len, &tape_len, &str_buf, str_buf.len, &str_len, null),
    );
    try std.testing.expectEqual(@as(u32, 511), tape_len);

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        anvil_asset_parse_json_utf8(&deep_256, deep_256.len, &cfg, &tape, tape.len, &tape_len, &str_buf, str_buf.len, &str_len, null),
    );

    const sample = "{\"a\":\"x\\ny\",\"b\":2}";
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.buffer_too_small),
        anvil_asset_parse_json_utf8(sample.ptr, sample.len, &cfg, &tape, 3, &tape_len, &str_buf, str_buf.len, &str_len, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.buffer_too_small),
        anvil_asset_parse_json_utf8(sample.ptr, sample.len, &cfg, &tape, tape.len, &tape_len, &str_buf, 1, &str_len, null),
    );

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil_asset_parse_json_utf8(null, 5, &cfg, &tape, tape.len, &tape_len, &str_buf, str_buf.len, &str_len, null),
    );
    const bad_fault_cfg: json_tape.JsonParseConfig = .{ .max_depth = 255, .fault_mode = 99, .flags = 0 };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil_asset_parse_json_utf8(sample.ptr, sample.len, &bad_fault_cfg, &tape, tape.len, &tape_len, &str_buf, str_buf.len, &str_len, null),
    );

    const drop_cfg: json_tape.JsonParseConfig = .{ .max_depth = 255, .fault_mode = 1, .flags = 0 };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_asset_parse_json_utf8(sample.ptr, sample.len, &drop_cfg, &tape, tape.len, &tape_len, &str_buf, str_buf.len, &str_len, null),
    );
    try std.testing.expectEqual(@as(u32, 1), json_tape.unpackOffset(tape[0]));
    try std.testing.expectEqual(@as(u32, 4), tape_len);

    const skip_esc_cfg: json_tape.JsonParseConfig = .{ .max_depth = 255, .fault_mode = 2, .flags = 0 };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_asset_parse_json_utf8(sample.ptr, sample.len, &skip_esc_cfg, &tape, tape.len, &tape_len, &str_buf, str_buf.len, &str_len, null),
    );
    try std.testing.expectEqual(@as(u32, 0), str_len);
    try std.testing.expectEqual(json_tape.TapeTag.str_raw, json_tape.unpackTag(tape[2]));
    const raw_off = json_tape.unpackOffset(tape[2]);
    const raw_len = json_tape.unpackLength(tape[2]);
    try std.testing.expectEqualStrings("x\\ny", sample[raw_off .. raw_off + raw_len]);
}

test "json_tape delegates oversized number literals past 63 bytes to fallback_required" {
    var ok_63: [72]u8 = undefined;
    const prefix = "{\"n\":";
    @memcpy(ok_63[0..prefix.len], prefix);
    for (0..63) |i| ok_63[prefix.len + i] = if (i == 0) '1' else '0';
    ok_63[prefix.len + 63] = '}';
    const slice_63 = ok_63[0 .. prefix.len + 64];

    var over_64: [73]u8 = undefined;
    @memcpy(over_64[0..prefix.len], prefix);
    for (0..64) |i| over_64[prefix.len + i] = if (i == 0) '1' else '0';
    over_64[prefix.len + 64] = '}';
    const slice_64 = over_64[0 .. prefix.len + 65];

    var over_1025: [1034]u8 = undefined;
    @memcpy(over_1025[0..prefix.len], prefix);
    for (0..1025) |i| over_1025[prefix.len + i] = '9';
    over_1025[prefix.len + 1025] = '}';
    const slice_1025 = over_1025[0 .. prefix.len + 1026];

    var tape: [32]u64 = undefined;
    var str_buf: [32]u8 = undefined;
    var tape_len: u32 = 0;
    var str_len: u32 = 0;
    const cfg: json_tape.JsonParseConfig = .{ .max_depth = 255, .fault_mode = 0, .flags = 0 };

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_asset_parse_json_utf8(slice_63.ptr, @intCast(slice_63.len), &cfg, &tape, tape.len, &tape_len, &str_buf, str_buf.len, &str_len, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        anvil_asset_parse_json_utf8(slice_64.ptr, @intCast(slice_64.len), &cfg, &tape, tape.len, &tape_len, &str_buf, str_buf.len, &str_len, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        anvil_asset_parse_json_utf8(slice_1025.ptr, @intCast(slice_1025.len), &cfg, &tape, tape.len, &tape_len, &str_buf, str_buf.len, &str_len, null),
    );
}
