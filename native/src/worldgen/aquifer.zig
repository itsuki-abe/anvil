const std = @import("std");
const abi = @import("abi");

pub const UNINITIALIZED_POS: i64 = 0x7FFFFFFFFFFFFFFF;

pub const AquiferFaultMode = enum(u32) {
    none = 0,
    swap_nearest = 1,
};

pub const AquiferGridParams = extern struct {
    min_grid_x: i32,
    min_grid_y: i32,
    min_grid_z: i32,
    grid_size_x: i32,
    grid_size_y: i32,
    grid_size_z: i32,
    fault_mode: u32,
    reserved: u32,
};

pub const AquiferNearest4 = extern struct {
    idx1: i32,
    idx2: i32,
    idx3: i32,
    idx4: i32,
    dist1: i32,
    dist2: i32,
    dist3: i32,
    dist4: i32,
    sim12: f64,
    sim13: f64,
    sim23: f64,
    sim14: f64,
};

pub const AquiferStats = extern struct {
    queries_evaluated: u64,
    cells_scanned: u64,
    cache_misses: u64,
};

comptime {
    if (@sizeOf(AquiferGridParams) != 32 or @alignOf(AquiferGridParams) != 4) {
        @compileError("AquiferGridParams ABI mismatch");
    }
    if (@sizeOf(AquiferNearest4) != 64 or @alignOf(AquiferNearest4) != 8) {
        @compileError("AquiferNearest4 ABI mismatch");
    }
    if (@sizeOf(AquiferStats) != 24 or @alignOf(AquiferStats) != 8) {
        @compileError("AquiferStats ABI mismatch");
    }
}

pub inline fn gridX(x: i32) i32 {
    return (x +% -5) >> 4;
}

pub inline fn gridY(y: i32) i32 {
    return @divFloor(y +% 1, 12);
}

pub inline fn gridZ(z: i32) i32 {
    return (z +% -5) >> 4;
}

pub inline fn unpackPosX(packed_pos: i64) i32 {
    return @as(i32, @truncate(packed_pos >> 38));
}

pub inline fn unpackPosY(packed_pos: i64) i32 {
    return @as(i32, @truncate((packed_pos << 52) >> 52));
}

pub inline fn unpackPosZ(packed_pos: i64) i32 {
    return @as(i32, @truncate((packed_pos << 26) >> 38));
}

pub inline fn packPos(x: i32, y: i32, z: i32) i64 {
    const xl: i64 = (@as(i64, x) & 0x3FFFFFF) << 38;
    const zl: i64 = (@as(i64, z) & 0x3FFFFFF) << 12;
    const yl: i64 = @as(i64, y) & 0xFFF;
    return xl | zl | yl;
}

pub inline fn similarity(a: i32, b: i32) f64 {
    @setFloatMode(.strict);
    return 1.0 - (@as(f64, @floatFromInt(b -% a)) / 25.0);
}

pub inline fn getIndex(grid: AquiferGridParams, gx: i32, gy: i32, gz: i32) i32 {
    const lx = gx -% grid.min_grid_x;
    const ly = gy -% grid.min_grid_y;
    const lz = gz -% grid.min_grid_z;
    return (ly *% grid.grid_size_z +% lz) *% grid.grid_size_x +% lx;
}

pub fn findNearest4(
    grid: AquiferGridParams,
    location_cache: []const i64,
    x: i32,
    y: i32,
    z: i32,
    out_result: *AquiferNearest4,
    out_stats: ?*AquiferStats,
) abi.ErrorCode {
    if (grid.grid_size_x <= 0 or grid.grid_size_y <= 0 or grid.grid_size_z <= 0) {
        return .invalid_arg;
    }
    const base_gx = gridX(x);
    const base_gy = gridY(y);
    const base_gz = gridZ(z);

    var d1: i32 = std.math.maxInt(i32);
    var d2: i32 = std.math.maxInt(i32);
    var d3: i32 = std.math.maxInt(i32);
    var d4: i32 = std.math.maxInt(i32);
    var idx1: i32 = 0;
    var idx2: i32 = 0;
    var idx3: i32 = 0;
    var idx4: i32 = 0;
    var scanned: u64 = 0;

    var ox: i32 = 0;
    while (ox <= 1) : (ox += 1) {
        const gx = base_gx +% ox;
        if (gx < grid.min_grid_x or gx >= grid.min_grid_x +% grid.grid_size_x) {
            return .invalid_arg;
        }
        var oy: i32 = -1;
        while (oy <= 1) : (oy += 1) {
            const gy = base_gy +% oy;
            if (gy < grid.min_grid_y or gy >= grid.min_grid_y +% grid.grid_size_y) {
                return .invalid_arg;
            }
            var oz: i32 = 0;
            while (oz <= 1) : (oz += 1) {
                const gz = base_gz +% oz;
                if (gz < grid.min_grid_z or gz >= grid.min_grid_z +% grid.grid_size_z) {
                    return .invalid_arg;
                }
                const idx = getIndex(grid, gx, gy, gz);
                if (idx < 0 or @as(usize, @intCast(idx)) >= location_cache.len) {
                    return .buffer_too_small;
                }
                const pos = location_cache[@as(usize, @intCast(idx))];
                scanned += 1;
                if (pos == UNINITIALIZED_POS) {
                    if (out_stats) |s| {
                        s.cells_scanned += scanned;
                        s.cache_misses += 1;
                    }
                    return .fallback_required;
                }
                const dx = unpackPosX(pos) -% x;
                const dy = unpackPosY(pos) -% y;
                const dz = unpackPosZ(pos) -% z;
                const dist = (dx *% dx) +% (dy *% dy) +% (dz *% dz);

                if (d1 >= dist) {
                    idx4 = idx3;
                    idx3 = idx2;
                    idx2 = idx1;
                    idx1 = idx;
                    d4 = d3;
                    d3 = d2;
                    d2 = d1;
                    d1 = dist;
                } else if (d2 >= dist) {
                    idx4 = idx3;
                    idx3 = idx2;
                    idx2 = idx;
                    d4 = d3;
                    d3 = d2;
                    d2 = dist;
                } else if (d3 >= dist) {
                    idx4 = idx3;
                    idx3 = idx;
                    d4 = d3;
                    d3 = dist;
                } else if (d4 >= dist) {
                    idx4 = idx;
                    d4 = dist;
                }
            }
        }
    }

    if (grid.fault_mode == @intFromEnum(AquiferFaultMode.swap_nearest)) {
        const tmp_i = idx1;
        idx1 = idx2;
        idx2 = tmp_i;
        const tmp_d = d1;
        d1 = d2;
        d2 = tmp_d;
    }

    out_result.* = .{
        .idx1 = idx1,
        .idx2 = idx2,
        .idx3 = idx3,
        .idx4 = idx4,
        .dist1 = d1,
        .dist2 = d2,
        .dist3 = d3,
        .dist4 = d4,
        .sim12 = similarity(d1, d2),
        .sim13 = similarity(d1, d3),
        .sim23 = similarity(d2, d3),
        .sim14 = similarity(d1, d4),
    };
    if (out_stats) |s| {
        s.queries_evaluated += 1;
        s.cells_scanned += scanned;
    }
    return .ok;
}

pub fn computeBatch(
    grid: AquiferGridParams,
    location_cache: []const i64,
    xs: []const i32,
    ys: []const i32,
    zs: []const i32,
    out_results: []AquiferNearest4,
    out_stats: ?*AquiferStats,
) abi.ErrorCode {
    const n = xs.len;
    if (ys.len < n or zs.len < n or out_results.len < n) {
        return .buffer_too_small;
    }
    var i: usize = 0;
    while (i < n) : (i += 1) {
        const rc = findNearest4(grid, location_cache, xs[i], ys[i], zs[i], &out_results[i], out_stats);
        if (rc != .ok) {
            return rc;
        }
    }
    return .ok;
}
