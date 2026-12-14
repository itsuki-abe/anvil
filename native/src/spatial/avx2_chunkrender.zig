const std = @import("std");
const abi = @import("abi");

pub fn stubReady() bool {
    _ = abi;
    return true;
}

test "avx2 client slice stub compiles" {
    try std.testing.expect(stubReady());
}
