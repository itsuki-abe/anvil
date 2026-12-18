#ifndef ANVIL_WORLDGEN_H
#define ANVIL_WORLDGEN_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum AnvilWorldgenFaultMode {
    ANVIL_WORLDGEN_FAULT_NONE = 0,
    ANVIL_WORLDGEN_FAULT_SKIP_SMOOTHSTEP = 1,
    ANVIL_WORLDGEN_FAULT_DROP_Y_TAIL = 2,
} AnvilWorldgenFaultMode;

typedef struct AnvilPerlinVolumeParams {
    double offset_x;
    double offset_y;
    double offset_z;
    double xz_scale;
    double y_scale;
    int32_t size_x;
    int32_t size_y;
    int32_t size_z;
    int32_t min_block_x;
    int32_t min_block_y;
    int32_t min_block_z;
    int32_t step_block_x;
    int32_t step_block_y;
    int32_t step_block_z;
    uint32_t amplitude_f32_bits;
    uint32_t fault_mode;
    uint32_t reserved;
} AnvilPerlinVolumeParams;

typedef struct AnvilSmearedPerlinVolumeParams {
    double offset_x;
    double offset_y;
    double offset_z;
    double xz_scale;
    double y_scale;
    double fudge_y_scale;
    int32_t size_x;
    int32_t size_y;
    int32_t size_z;
    int32_t min_block_x;
    int32_t min_block_y;
    int32_t min_block_z;
    int32_t step_block_x;
    int32_t step_block_y;
    int32_t step_block_z;
    uint32_t amplitude_f32_bits;
    uint32_t fault_mode;
    uint32_t reserved;
} AnvilSmearedPerlinVolumeParams;

typedef struct AnvilWorldgenStats {
    uint64_t volumes_evaluated;
    uint64_t columns_evaluated;
    uint64_t simd_lanes_evaluated;
    uint64_t cells_accumulated;
} AnvilWorldgenStats;

int32_t anvil_worldgen_perlin_add_to_volume(
    const uint8_t* perms_256,
    const AnvilPerlinVolumeParams* params,
    uint32_t* inout_values_f32_bits,
    uint32_t values_len,
    AnvilWorldgenStats* out_stats
);

int32_t anvil_worldgen_smeared_perlin_add_to_volume(
    const uint8_t* perms_256,
    const AnvilSmearedPerlinVolumeParams* params,
    uint32_t* inout_values_f32_bits,
    uint32_t values_len,
    AnvilWorldgenStats* out_stats
);

#ifdef __cplusplus
}
#endif

#endif
