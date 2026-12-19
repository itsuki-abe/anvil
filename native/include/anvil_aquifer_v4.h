#ifndef ANVIL_AQUIFER_V4_H
#define ANVIL_AQUIFER_V4_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define ANVIL_AQUIFER_UNINITIALIZED_POS 0x7FFFFFFFFFFFFFFFLL

typedef enum AnvilAquiferFaultMode {
    ANVIL_AQUIFER_FAULT_NONE = 0,
    ANVIL_AQUIFER_FAULT_SWAP_NEAREST = 1,
} AnvilAquiferFaultMode;

typedef struct AnvilAquiferGridParams {
    int32_t min_grid_x;
    int32_t min_grid_y;
    int32_t min_grid_z;
    int32_t grid_size_x;
    int32_t grid_size_y;
    int32_t grid_size_z;
    uint32_t fault_mode;
    uint32_t reserved;
} AnvilAquiferGridParams;

typedef struct AnvilAquiferNearest4 {
    int32_t idx1;
    int32_t idx2;
    int32_t idx3;
    int32_t idx4;
    int32_t dist1;
    int32_t dist2;
    int32_t dist3;
    int32_t dist4;
    double sim12;
    double sim13;
    double sim23;
    double sim14;
} AnvilAquiferNearest4;

typedef struct AnvilAquiferStats {
    uint64_t queries_evaluated;
    uint64_t cells_scanned;
    uint64_t cache_misses;
} AnvilAquiferStats;

int32_t anvil_aquifer_find_nearest3_v4(
    const AnvilAquiferGridParams* grid,
    const int64_t* location_cache,
    uint32_t cache_len,
    int32_t x,
    int32_t y,
    int32_t z,
    AnvilAquiferNearest4* out_result,
    AnvilAquiferStats* out_stats
);

int32_t anvil_aquifer_compute_batch_v4(
    const AnvilAquiferGridParams* grid,
    const int64_t* location_cache,
    uint32_t cache_len,
    const int32_t* xs,
    const int32_t* ys,
    const int32_t* zs,
    uint32_t count,
    AnvilAquiferNearest4* out_results,
    uint32_t out_capacity,
    AnvilAquiferStats* out_stats
);

#ifdef __cplusplus
}
#endif

#endif
