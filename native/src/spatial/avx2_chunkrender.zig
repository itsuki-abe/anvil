const std = @import("std");
const abi = @import("abi");

const Vec8f = @Vector(8, f32);
const Vec8u = @Vector(8, u32);

pub noinline fn stubReady() bool {
    _ = abi;
    return true;
}

pub noinline fn computeQuadSortKeysAvx2(
    centroids_f32_bits: [*]const u32,
    quad_count: u32,
    is_ortho_z: bool,
    origin_x_bits: u32,
    origin_y_bits: u32,
    origin_z_bits: u32,
    invert_order: bool,
    use_fma: bool,
    out_keys: [*]u64,
) u32 {
    @setFloatMode(.strict);
    const ox_vec: Vec8f = @splat(@as(f32, @bitCast(origin_x_bits)));
    const oy_vec: Vec8f = @splat(@as(f32, @bitCast(origin_y_bits)));
    const oz_vec: Vec8f = @splat(@as(f32, @bitCast(origin_z_bits)));

    const abs_mask: Vec8u = @splat(0x7FFF_FFFF);
    const inf_bits: Vec8u = @splat(0x7F80_0000);
    const canon_nan: Vec8u = @splat(0x7FC0_0000);
    const sign_bit: Vec8u = @splat(0x8000_0000);
    const zero_u: Vec8u = @splat(0);

    var i: u32 = 0;
    while (i + 8 <= quad_count) : (i += 8) {
        const base: usize = @as(usize, i) * 3;
        const c = centroids_f32_bits + base;

        const dist_bits: Vec8u = if (is_ortho_z) blk: {
            const cz_u: Vec8u = .{
                c[2],
                c[5],
                c[8],
                c[11],
                c[14],
                c[17],
                c[20],
                c[23],
            };
            break :blk cz_u ^ sign_bit;
        } else blk: {
            const cx: Vec8f = .{
                @bitCast(c[0]),
                @bitCast(c[3]),
                @bitCast(c[6]),
                @bitCast(c[9]),
                @bitCast(c[12]),
                @bitCast(c[15]),
                @bitCast(c[18]),
                @bitCast(c[21]),
            };
            const cy: Vec8f = .{
                @bitCast(c[1]),
                @bitCast(c[4]),
                @bitCast(c[7]),
                @bitCast(c[10]),
                @bitCast(c[13]),
                @bitCast(c[16]),
                @bitCast(c[19]),
                @bitCast(c[22]),
            };
            const cz: Vec8f = .{
                @bitCast(c[2]),
                @bitCast(c[5]),
                @bitCast(c[8]),
                @bitCast(c[11]),
                @bitCast(c[14]),
                @bitCast(c[17]),
                @bitCast(c[20]),
                @bitCast(c[23]),
            };
            const dx = ox_vec - cx;
            const dy = oy_vec - cy;
            const dz = oz_vec - cz;
            const dist_sq: Vec8f = if (use_fma)
                @mulAdd(Vec8f, dx, dx, @mulAdd(Vec8f, dy, dy, dz * dz))
            else
                (dx * dx) + ((dy * dy) + (dz * dz));
            break :blk @bitCast(dist_sq);
        };

        const is_nan = (dist_bits & abs_mask) > inf_bits;
        const canon = @select(u32, is_nan, canon_nan, dist_bits);
        const is_neg = (canon & sign_bit) != zero_u;
        const asc_rank = @select(u32, is_neg, ~canon, canon | sign_bit);
        const sort_rank = if (invert_order) asc_rank else ~asc_rank;

        inline for (0..8) |lane| {
            const q: u64 = @as(u64, i) + @as(u64, lane);
            out_keys[i + lane] = (@as(u64, sort_rank[lane]) << 32) | q;
        }
    }
    return i;
}

test "avx2 client slice stub and 8-wide sort key kernel compile and order distances" {
    try std.testing.expect(stubReady());
    var centroids: [24]u32 = undefined;
    for (0..8) |q| {
        const v: f32 = @floatFromInt(q);
        centroids[q * 3 + 0] = @bitCast(v);
        centroids[q * 3 + 1] = @bitCast(@as(f32, 0.0));
        centroids[q * 3 + 2] = @bitCast(@as(f32, 0.0));
    }
    var keys: [8]u64 = undefined;
    const processed = computeQuadSortKeysAvx2(&centroids, 8, false, 0, 0, 0, false, false, &keys);
    try std.testing.expectEqual(@as(u32, 8), processed);
    try std.testing.expect(keys[7] < keys[0]);
}
