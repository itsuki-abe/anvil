const std = @import("std");
const builtin = @import("builtin");

pub fn compiledWithAvx2Target() bool {
    if (builtin.cpu.arch != .x86_64) return false;
    return std.Target.x86.featureSetHas(builtin.cpu.features, .avx2);
}

test "avx2_kernels target enables avx2 only on x86_64" {
    if (builtin.cpu.arch == .x86_64) {
        try std.testing.expect(compiledWithAvx2Target());
    } else {
        try std.testing.expect(!compiledWithAvx2Target());
    }
}
