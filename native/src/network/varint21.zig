const std = @import("std");

pub const MAX_VARINT21_BYTES: u32 = 3;
pub const MAX_VARINT21_VALUE: u32 = 2097151;

pub const NetworkFaultMode = enum(u32) {
    none = 0,
    corrupt_adler32 = 1,
    truncate_varint = 2,

    pub fn fromRaw(raw: u32) ?NetworkFaultMode {
        return switch (raw) {
            0 => .none,
            1 => .corrupt_adler32,
            2 => .truncate_varint,
            else => null,
        };
    }
};

pub const NetworkStatus = enum(i32) {
    frame_incomplete = 10,
    err_varint_too_wide = 11,
    err_zero_frame = 12,
    err_corrupt_stream = 13,
};

pub const NetworkStats = extern struct {
    frames_decoded: u64,
    frames_prepended: u64,
    packets_compressed: u64,
    packets_decompressed: u64,
    payload_bytes_processed: u64,
};

comptime {
    std.debug.assert(@sizeOf(NetworkStats) == 40);
    std.debug.assert(@alignOf(NetworkStats) == 8);
    std.debug.assert(@offsetOf(NetworkStats, "frames_decoded") == 0);
    std.debug.assert(@offsetOf(NetworkStats, "frames_prepended") == 8);
    std.debug.assert(@offsetOf(NetworkStats, "packets_compressed") == 16);
    std.debug.assert(@offsetOf(NetworkStats, "packets_decompressed") == 24);
    std.debug.assert(@offsetOf(NetworkStats, "payload_bytes_processed") == 32);
}

pub const FrameDecodeOutcome = union(enum) {
    ok: struct {
        header_bytes: u32,
        payload_len: u32,
    },
    incomplete,
    varint_too_wide: u32,
    zero_frame: u32,
};

pub const VarintWriteError = error{
    VarintTooWide,
    BufferTooSmall,
};

pub inline fn byteSize(value: u32) VarintWriteError!u32 {
    if (value < (1 << 7)) return 1;
    if (value < (1 << 14)) return 2;
    if (value <= MAX_VARINT21_VALUE) return 3;
    return error.VarintTooWide;
}

pub fn writeVarint21(
    value: u32,
    dst: []u8,
    out_stats: ?*NetworkStats,
) VarintWriteError!u32 {
    const needed = try byteSize(value);
    if (dst.len < needed) return error.BufferTooSmall;

    switch (needed) {
        1 => {
            dst[0] = @intCast(value);
        },
        2 => {
            dst[0] = @intCast((value & 0x7F) | 0x80);
            dst[1] = @intCast(value >> 7);
        },
        3 => {
            dst[0] = @intCast((value & 0x7F) | 0x80);
            dst[1] = @intCast(((value >> 7) & 0x7F) | 0x80);
            dst[2] = @intCast(value >> 14);
        },
        else => unreachable,
    }

    if (out_stats) |st| {
        st.frames_prepended +%= 1;
    }
    return needed;
}

pub fn tryDecodeFrame(
    header_peek: []const u8,
    total_readable_len: u32,
    fault_mode: NetworkFaultMode,
    out_stats: ?*NetworkStats,
) FrameDecodeOutcome {
    if (total_readable_len == 0 or header_peek.len == 0) return .incomplete;

    var header_bytes: u32 = 1;
    const b0 = header_peek[0];
    var payload_len: u32 = b0 & 0x7F;

    if ((b0 & 0x80) != 0) {
        if (total_readable_len < 2 or header_peek.len < 2) return .incomplete;
        const b1 = header_peek[1];
        header_bytes = 2;
        payload_len |= (@as(u32, b1 & 0x7F) << 7);

        if ((b1 & 0x80) != 0) {
            if (total_readable_len < 3 or header_peek.len < 3) return .incomplete;
            const b2 = header_peek[2];
            if ((b2 & 0x80) != 0) return .{ .varint_too_wide = 3 };
            header_bytes = 3;
            payload_len |= (@as(u32, b2 & 0x7F) << 14);
        }
    }

    if (payload_len == 0) return .{ .zero_frame = header_bytes };

    if (fault_mode == .truncate_varint and payload_len > 1) {
        const masked = payload_len & 0x7F;
        payload_len = if (masked != 0 and masked < payload_len) masked else (payload_len - 1);
    }

    if (total_readable_len - header_bytes < payload_len) return .incomplete;

    if (out_stats) |st| {
        st.frames_decoded +%= 1;
        st.payload_bytes_processed +%= payload_len;
    }

    return .{
        .ok = .{
            .header_bytes = header_bytes,
            .payload_len = payload_len,
        },
    };
}
