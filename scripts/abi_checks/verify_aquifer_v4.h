#ifndef ANVIL_VERIFY_AQUIFER_V4_ABI_H
#define ANVIL_VERIFY_AQUIFER_V4_ABI_H

#include <assert.h>
#include <stddef.h>
#include <stdint.h>

static inline void verify_aquifer_v4_abi(void) {
    assert(ANVIL_AQUIFER_FAULT_NONE == 0);
    assert(ANVIL_AQUIFER_FAULT_SWAP_NEAREST == 1);

    assert(sizeof(AnvilAquiferGridParams) == 32);
    assert(offsetof(AnvilAquiferGridParams, min_grid_x) == 0);
    assert(offsetof(AnvilAquiferGridParams, min_grid_y) == 4);
    assert(offsetof(AnvilAquiferGridParams, min_grid_z) == 8);
    assert(offsetof(AnvilAquiferGridParams, grid_size_x) == 12);
    assert(offsetof(AnvilAquiferGridParams, grid_size_y) == 16);
    assert(offsetof(AnvilAquiferGridParams, grid_size_z) == 20);
    assert(offsetof(AnvilAquiferGridParams, fault_mode) == 24);
    assert(offsetof(AnvilAquiferGridParams, reserved) == 28);

    assert(sizeof(AnvilAquiferNearest4) == 64);
    assert(offsetof(AnvilAquiferNearest4, idx1) == 0);
    assert(offsetof(AnvilAquiferNearest4, idx2) == 4);
    assert(offsetof(AnvilAquiferNearest4, idx3) == 8);
    assert(offsetof(AnvilAquiferNearest4, idx4) == 12);
    assert(offsetof(AnvilAquiferNearest4, dist1) == 16);
    assert(offsetof(AnvilAquiferNearest4, dist2) == 20);
    assert(offsetof(AnvilAquiferNearest4, dist3) == 24);
    assert(offsetof(AnvilAquiferNearest4, dist4) == 28);
    assert(offsetof(AnvilAquiferNearest4, sim12) == 32);
    assert(offsetof(AnvilAquiferNearest4, sim13) == 40);
    assert(offsetof(AnvilAquiferNearest4, sim23) == 48);
    assert(offsetof(AnvilAquiferNearest4, sim14) == 56);

    assert(sizeof(AnvilAquiferStats) == 24);
    assert(offsetof(AnvilAquiferStats, queries_evaluated) == 0);
    assert(offsetof(AnvilAquiferStats, cells_scanned) == 8);
    assert(offsetof(AnvilAquiferStats, cache_misses) == 16);

    AnvilAquiferGridParams grid = { 0, 0, 0, 2, 3, 2, ANVIL_AQUIFER_FAULT_NONE, 0u };
    int64_t cache[12];
    for (int32_t gy = 0; gy < 3; ++gy) {
        for (int32_t gz = 0; gz < 2; ++gz) {
            for (int32_t gx = 0; gx < 2; ++gx) {
                int32_t idx = (gy * 2 + gz) * 2 + gx;
                int64_t px = (int64_t)(gx * 16 + 4);
                int64_t py = (int64_t)(gy * 12 + 4);
                int64_t pz = (int64_t)(gz * 16 + 4);
                cache[idx] = ((px & 0x3FFFFFFLL) << 38) | ((pz & 0x3FFFFFFLL) << 12) | (py & 0xFFFLL);
            }
        }
    }
    AnvilAquiferNearest4 out;
    AnvilAquiferStats stats = { 0u, 0u, 0u };
    assert(anvil_aquifer_find_nearest3_v4(NULL, cache, 12u, 10, 12, 10, &out, &stats) == ANVIL_ERR_INVALID_ARG);
    assert(anvil_aquifer_find_nearest3_v4(&grid, cache, 12u, 10, 12, 10, &out, &stats) == ANVIL_OK);
    assert(out.dist1 <= out.dist2 && out.dist2 <= out.dist3 && out.dist3 <= out.dist4);
    assert(stats.queries_evaluated == 1u);
    assert(stats.cells_scanned == 12u);
    assert(stats.cache_misses == 0u);
}

#endif
