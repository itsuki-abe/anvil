const std = @import("std");
const abi = @import("abi");

test "network exports stub loads" {
    try std.testing.expectEqual(@as(u32, 2), abi.ANVIL_ABI_VERSION);
}
