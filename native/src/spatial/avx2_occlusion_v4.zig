const std = @import("std");

pub const stub_ready: bool = true;

test {
    std.testing.refAllDecls(@This());
}
