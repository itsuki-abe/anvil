#ifndef ANVIL_EXPLOSION_V4_H
#define ANVIL_EXPLOSION_V4_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum AnvilExplosionFaultMode {
    ANVIL_EXPLOSION_FAULT_NONE = 0,
    ANVIL_EXPLOSION_FAULT_ZERO_ATTENUATION = 1,
} AnvilExplosionFaultMode;

#define ANVIL_EXPLOSION_RAY_COUNT 1352u
#define ANVIL_EXPLOSION_FLAG_HAS_RESISTANCE 1u
#define ANVIL_EXPLOSION_FLAG_DESTRUCTIBLE 2u
#define ANVIL_EXPLOSION_FLAG_IN_BOUNDS 4u

typedef struct AnvilExplosionConfig {
    double center_x;
    double center_y;
    double center_z;
    int32_t origin_x;
    int32_t origin_y;
    int32_t origin_z;
    uint32_t size_x;
    uint32_t size_y;
    uint32_t size_z;
    uint32_t fault_mode;
    uint32_t reserved;
} AnvilExplosionConfig;

typedef struct AnvilExplosionStats {
    uint64_t batches_executed;
    uint64_t rays_traced;
    uint64_t steps_taken;
    uint64_t blocks_hit;
} AnvilExplosionStats;

int32_t anvil_explosion_raycast_batch_v4(
    const AnvilExplosionConfig* cfg,
    const uint32_t* ray_strengths_f32_bits,
    uint32_t ray_count,
    const uint32_t* grid_resistance_f32_bits,
    const uint8_t* grid_flags,
    uint32_t grid_len,
    uint32_t* out_hit_indices,
    uint32_t out_cap,
    uint32_t* out_hit_count,
    uint8_t* out_seen_bitset,
    uint32_t seen_bitset_len,
    AnvilExplosionStats* out_stats
);

#ifdef __cplusplus
}
#endif

#endif
