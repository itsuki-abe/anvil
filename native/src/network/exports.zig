const std = @import("std");
const abi = @import("abi");
const anvil = @import("anvil");
const bp = anvil.broadphase;
pub const varint21 = @import("varint21.zig");
pub const zlib_codec = @import("zlib_codec.zig");

fn mapCodecError(err: zlib_codec.CodecError) i32 {
    return switch (err) {
        error.InvalidArg => @intFromEnum(abi.ErrorCode.invalid_arg),
        error.OutOfMemory => @intFromEnum(abi.ErrorCode.out_of_memory),
        error.BufferTooSmall => @intFromEnum(abi.ErrorCode.buffer_too_small),
        error.CorruptStream => @intFromEnum(varint21.NetworkStatus.err_corrupt_stream),
    };
}

pub export fn anvil_net_deflater_create(
    engine: ?*bp.Engine,
    fault_mode: u32,
    out_deflater: ?*?*zlib_codec.NetDeflater,
) callconv(.c) i32 {
    const out = out_deflater orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    out.* = null;
    const e = engine orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const fm = varint21.NetworkFaultMode.fromRaw(fault_mode) orelse return @intFromEnum(abi.ErrorCode.invalid_arg);

    const def = zlib_codec.NetDeflater.create(e, fm) catch |err| return mapCodecError(err);
    out.* = def;
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_net_deflater_destroy(deflater: ?*zlib_codec.NetDeflater) callconv(.c) void {
    const def = deflater orelse return;
    def.destroy();
}

pub export fn anvil_net_deflater_set_fault_mode(
    deflater: ?*zlib_codec.NetDeflater,
    fault_mode: u32,
) callconv(.c) i32 {
    const def = deflater orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const fm = varint21.NetworkFaultMode.fromRaw(fault_mode) orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    def.setFaultMode(fm);
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_net_zlib_compress(
    deflater: ?*zlib_codec.NetDeflater,
    src: ?[*]const u8,
    src_len: u32,
    dst: ?[*]u8,
    dst_cap: u32,
    out_written: ?*u32,
    out_stats: ?*varint21.NetworkStats,
) callconv(.c) i32 {
    const out_w = out_written orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    out_w.* = 0;
    const def = deflater orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (src_len > 0 and src == null) return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (dst == null or dst_cap == 0) return @intFromEnum(abi.ErrorCode.invalid_arg);

    var empty_src: [0]u8 = .{};
    const src_slice: []const u8 = if (src_len == 0) empty_src[0..] else src.?[0..src_len];
    const dst_slice: []u8 = dst.?[0..dst_cap];

    const written = def.compressZlib(src_slice, dst_slice, out_stats) catch |err| return mapCodecError(err);
    out_w.* = written;
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_net_zlib_decompress(
    src: ?[*]const u8,
    src_len: u32,
    dst: ?[*]u8,
    expected_uncompressed_len: u32,
    fault_mode: u32,
    out_stats: ?*varint21.NetworkStats,
) callconv(.c) i32 {
    const fm = varint21.NetworkFaultMode.fromRaw(fault_mode) orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (src_len > 0 and src == null) return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (expected_uncompressed_len > 0 and dst == null) return @intFromEnum(abi.ErrorCode.invalid_arg);

    var empty_in: [0]u8 = .{};
    var empty_out: [0]u8 = .{};
    const src_slice: []const u8 = if (src_len == 0) empty_in[0..] else src.?[0..src_len];
    const dst_slice: []u8 = if (expected_uncompressed_len == 0) empty_out[0..] else dst.?[0..expected_uncompressed_len];

    zlib_codec.decompressZlib(src_slice, dst_slice, fm, out_stats) catch |err| return mapCodecError(err);
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_net_varint21_try_frame(
    src: ?[*]const u8,
    readable_len: u32,
    fault_mode: u32,
    out_header_bytes: ?*u32,
    out_payload_len: ?*u32,
    out_stats: ?*varint21.NetworkStats,
) callconv(.c) i32 {
    const out_hdr = out_header_bytes orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out_len = out_payload_len orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    out_hdr.* = 0;
    out_len.* = 0;

    const fm = varint21.NetworkFaultMode.fromRaw(fault_mode) orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (readable_len > 0 and src == null) return @intFromEnum(abi.ErrorCode.invalid_arg);

    var empty_in: [0]u8 = .{};
    const peek_len: usize = @min(readable_len, varint21.MAX_VARINT21_BYTES);
    const header_peek: []const u8 = if (peek_len == 0) empty_in[0..] else src.?[0..peek_len];

    return switch (varint21.tryDecodeFrame(header_peek, readable_len, fm, out_stats)) {
        .ok => |frame| {
            out_hdr.* = frame.header_bytes;
            out_len.* = frame.payload_len;
            return @intFromEnum(abi.ErrorCode.ok);
        },
        .incomplete => @intFromEnum(varint21.NetworkStatus.frame_incomplete),
        .varint_too_wide => |consumed| {
            out_hdr.* = consumed;
            return @intFromEnum(varint21.NetworkStatus.err_varint_too_wide);
        },
        .zero_frame => |consumed| {
            out_hdr.* = consumed;
            return @intFromEnum(varint21.NetworkStatus.err_zero_frame);
        },
    };
}

pub export fn anvil_net_varint21_write(
    value: u32,
    dst: ?[*]u8,
    dst_cap: u32,
    out_written: ?*u32,
    out_stats: ?*varint21.NetworkStats,
) callconv(.c) i32 {
    const out_w = out_written orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    out_w.* = 0;
    const d = dst orelse return @intFromEnum(abi.ErrorCode.invalid_arg);

    const written = varint21.writeVarint21(value, d[0..dst_cap], out_stats) catch |err| return switch (err) {
        error.VarintTooWide => @intFromEnum(varint21.NetworkStatus.err_varint_too_wide),
        error.BufferTooSmall => @intFromEnum(abi.ErrorCode.buffer_too_small),
    };
    out_w.* = written;
    return @intFromEnum(abi.ErrorCode.ok);
}

fn anvil_engine_create_for_test(cfg: *const abi.EngineConfig, out: *?*bp.Engine) i32 {
    const e = bp.Engine.create(std.testing.allocator, cfg.*) catch return -1;
    out.* = e;
    return 0;
}

test "varint21 framing boundary lengths, fragmentation, zero-length rejection, and fault truncation" {
    const gpa = std.testing.allocator;
    const buf = try gpa.alloc(u8, 2100000);
    defer gpa.free(buf);

    var written: u32 = 0;
    var hdr: u32 = 0;
    var plen: u32 = 0;
    var stats: varint21.NetworkStats = .{
        .frames_decoded = 0,
        .frames_prepended = 0,
        .packets_compressed = 0,
        .packets_decompressed = 0,
        .payload_bytes_processed = 0,
    };

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_net_varint21_write(0, buf.ptr, 16, &written, &stats));
    try std.testing.expectEqual(@as(u32, 1), written);
    try std.testing.expectEqual(@as(u8, 0), buf[0]);
    try std.testing.expectEqual(
        @intFromEnum(varint21.NetworkStatus.err_zero_frame),
        anvil_net_varint21_try_frame(buf.ptr, 1, 0, &hdr, &plen, &stats),
    );

    const overlong_zero = [_]u8{ 0x80, 0x80, 0x00 };
    try std.testing.expectEqual(
        @intFromEnum(varint21.NetworkStatus.err_zero_frame),
        anvil_net_varint21_try_frame(&overlong_zero, 3, 0, &hdr, &plen, null),
    );

    const boundaries = [_]struct { val: u32, expected_hdr: u32 }{
        .{ .val = 1, .expected_hdr = 1 },
        .{ .val = 127, .expected_hdr = 1 },
        .{ .val = 128, .expected_hdr = 2 },
        .{ .val = 16383, .expected_hdr = 2 },
        .{ .val = 16384, .expected_hdr = 3 },
        .{ .val = 2097151, .expected_hdr = 3 },
    };

    for (boundaries) |b| {
        try std.testing.expectEqual(
            @intFromEnum(abi.ErrorCode.buffer_too_small),
            anvil_net_varint21_write(b.val, buf.ptr, b.expected_hdr - 1, &written, null),
        );
        try std.testing.expectEqual(
            @intFromEnum(abi.ErrorCode.ok),
            anvil_net_varint21_write(b.val, buf.ptr, @intCast(buf.len), &written, &stats),
        );
        try std.testing.expectEqual(b.expected_hdr, written);

        try std.testing.expectEqual(
            @intFromEnum(varint21.NetworkStatus.frame_incomplete),
            anvil_net_varint21_try_frame(buf.ptr, b.expected_hdr - 1, 0, &hdr, &plen, null),
        );
        try std.testing.expectEqual(
            @intFromEnum(varint21.NetworkStatus.frame_incomplete),
            anvil_net_varint21_try_frame(buf.ptr, b.expected_hdr + b.val - 1, 0, &hdr, &plen, null),
        );
        try std.testing.expectEqual(
            @intFromEnum(abi.ErrorCode.ok),
            anvil_net_varint21_try_frame(buf.ptr, b.expected_hdr + b.val, 0, &hdr, &plen, &stats),
        );
        try std.testing.expectEqual(b.expected_hdr, hdr);
        try std.testing.expectEqual(b.val, plen);
    }

    try std.testing.expectEqual(@as(u64, 7), stats.frames_prepended);
    try std.testing.expectEqual(@as(u64, 6), stats.frames_decoded);

    try std.testing.expectEqual(
        @intFromEnum(varint21.NetworkStatus.err_varint_too_wide),
        anvil_net_varint21_write(2097152, buf.ptr, 16, &written, null),
    );

    const wide_hdr = [_]u8{ 0x80, 0x80, 0x80, 0x01 };
    try std.testing.expectEqual(
        @intFromEnum(varint21.NetworkStatus.err_varint_too_wide),
        anvil_net_varint21_try_frame(&wide_hdr, 3, 0, &hdr, &plen, null),
    );

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_net_varint21_write(300, buf.ptr, 16, &written, null));
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_net_varint21_try_frame(
            buf.ptr,
            written + 300,
            @intFromEnum(varint21.NetworkFaultMode.truncate_varint),
            &hdr,
            &plen,
            null,
        ),
    );
    try std.testing.expectEqual(@as(u32, 44), plen);
}

test "zlib rfc1950 roundtrip, incompressible stored blocks, fault injection, corrupt headers, and UAF-safe engine refcount" {
    const ecfg: abi.EngineConfig = .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 };
    var engine: ?*bp.Engine = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_engine_create_for_test(&ecfg, &engine));
    const base_bytes = engine.?.allocatedBytes();

    var deflater: ?*zlib_codec.NetDeflater = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_net_deflater_create(null, 0, &deflater));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.invalid_arg), anvil_net_deflater_create(engine, 99, &deflater));
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_net_deflater_create(engine, 0, &deflater));
    try std.testing.expect(engine.?.allocatedBytes() > base_bytes);

    var deflater2: ?*zlib_codec.NetDeflater = null;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_net_deflater_create(engine, 0, &deflater2));
    anvil_net_deflater_destroy(deflater2);

    engine.?.destroy();

    const gpa = std.testing.allocator;
    const sizes = [_]usize{ 0, 1, 64, 255, 256, 300, 1024, 16384, 65536, 131072 };
    for (sizes) |sz| {
        const src = try gpa.alloc(u8, @max(sz, 1));
        defer gpa.free(src);
        for (0..sz) |idx| {
            src[idx] = switch (idx % 12) {
                0...3 => @intCast((idx / 12) & 0x3F),
                4...7 => @intCast("minecraft:chunk"[idx % 15]),
                else => @intCast((idx *% 29) & 0xFF),
            };
        }
        const comp_cap: u32 = @intCast(sz + (sz >> 3) + 64);
        const comp_buf = try gpa.alloc(u8, comp_cap);
        defer gpa.free(comp_buf);
        const dec_buf = try gpa.alloc(u8, @max(sz, 1));
        defer gpa.free(dec_buf);

        var comp_len: u32 = 0;
        var stats: varint21.NetworkStats = .{
            .frames_decoded = 0,
            .frames_prepended = 0,
            .packets_compressed = 0,
            .packets_decompressed = 0,
            .payload_bytes_processed = 0,
        };
        try std.testing.expectEqual(
            @intFromEnum(abi.ErrorCode.ok),
            anvil_net_zlib_compress(deflater, src.ptr, @intCast(sz), comp_buf.ptr, comp_cap, &comp_len, &stats),
        );
        try std.testing.expect(comp_len >= 6);
        try std.testing.expectEqual(@as(u64, 1), stats.packets_compressed);

        try std.testing.expectEqual(
            @intFromEnum(abi.ErrorCode.ok),
            anvil_net_zlib_decompress(comp_buf.ptr, comp_len, dec_buf.ptr, @intCast(sz), 0, &stats),
        );
        try std.testing.expectEqualSlices(u8, src[0..sz], dec_buf[0..sz]);
        try std.testing.expectEqual(@as(u64, 1), stats.packets_decompressed);

        if (sz > 0) {
            try std.testing.expectEqual(
                @intFromEnum(varint21.NetworkStatus.err_corrupt_stream),
                anvil_net_zlib_decompress(comp_buf.ptr, comp_len, dec_buf.ptr, @intCast(sz - 1), 0, null),
            );
            const bigger = try gpa.alloc(u8, sz + 1);
            defer gpa.free(bigger);
            try std.testing.expectEqual(
                @intFromEnum(varint21.NetworkStatus.err_corrupt_stream),
                anvil_net_zlib_decompress(comp_buf.ptr, comp_len, bigger.ptr, @intCast(sz + 1), 0, null),
            );
        }
    }

    const random_len: usize = 70000;
    const random_src = try gpa.alloc(u8, random_len);
    defer gpa.free(random_src);
    var prng_state: u64 = 0x9E37_79B9_7F4A_7C15;
    for (random_src) |*b| {
        prng_state ^= prng_state << 13;
        prng_state ^= prng_state >> 7;
        prng_state ^= prng_state << 17;
        b.* = @truncate(prng_state);
    }
    const tight_stored_cap: u32 = @intCast(2 + 10 + random_len + 4);
    const random_comp = try gpa.alloc(u8, tight_stored_cap);
    defer gpa.free(random_comp);
    const random_dec = try gpa.alloc(u8, random_len);
    defer gpa.free(random_dec);
    var random_written: u32 = 0;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_net_zlib_compress(deflater, random_src.ptr, @intCast(random_len), random_comp.ptr, tight_stored_cap, &random_written, null),
    );
    try std.testing.expectEqual(tight_stored_cap, random_written);
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_net_zlib_decompress(random_comp.ptr, random_written, random_dec.ptr, @intCast(random_len), 0, null),
    );
    try std.testing.expectEqualSlices(u8, random_src, random_dec);

    const bad_fcheck = [_]u8{ 0x78, 0x02, 0x03, 0x00, 0x00, 0x00, 0x00, 0x01 };
    var dummy_out: [4]u8 = undefined;
    try std.testing.expectEqual(
        @intFromEnum(varint21.NetworkStatus.err_corrupt_stream),
        anvil_net_zlib_decompress(&bad_fcheck, bad_fcheck.len, &dummy_out, 0, 0, null),
    );
    const fdict_hdr = [_]u8{ 0x78, 0x3F, 0x03, 0x00, 0x00, 0x00, 0x00, 0x01 };
    try std.testing.expectEqual(
        @intFromEnum(varint21.NetworkStatus.err_corrupt_stream),
        anvil_net_zlib_decompress(&fdict_hdr, fdict_hdr.len, &dummy_out, 0, 0, null),
    );

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_net_deflater_set_fault_mode(deflater, @intFromEnum(varint21.NetworkFaultMode.corrupt_adler32)),
    );
    var sample = [_]u8{'A'} ** 512;
    var bad_comp: [1024]u8 = undefined;
    var bad_len: u32 = 0;
    var out_dec: [512]u8 = undefined;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_net_zlib_compress(deflater, &sample, 512, &bad_comp, 1024, &bad_len, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(varint21.NetworkStatus.err_corrupt_stream),
        anvil_net_zlib_decompress(&bad_comp, bad_len, &out_dec, 512, 0, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(varint21.NetworkStatus.err_corrupt_stream),
        anvil_net_zlib_decompress(
            &bad_comp,
            bad_len,
            &out_dec,
            512,
            @intFromEnum(varint21.NetworkFaultMode.corrupt_adler32),
            null,
        ),
    );

    anvil_net_deflater_destroy(deflater);
}
