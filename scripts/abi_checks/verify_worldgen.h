#ifndef ANVIL_VERIFY_WORLDGEN_ABI_H
#define ANVIL_VERIFY_WORLDGEN_ABI_H

#include <assert.h>
#include <stddef.h>
#include <stdint.h>

static inline void verify_worldgen_abi(void) {
    assert(ANVIL_WORLDGEN_FAULT_NONE == 0);
    assert(ANVIL_WORLDGEN_FAULT_SKIP_SMOOTHSTEP == 1);
    assert(ANVIL_WORLDGEN_FAULT_DROP_Y_TAIL == 2);

    assert(sizeof(AnvilPerlinVolumeParams) == 88);
    assert(offsetof(AnvilPerlinVolumeParams, offset_x) == 0);
    assert(offsetof(AnvilPerlinVolumeParams, offset_y) == 8);
    assert(offsetof(AnvilPerlinVolumeParams, offset_z) == 16);
    assert(offsetof(AnvilPerlinVolumeParams, xz_scale) == 24);
    assert(offsetof(AnvilPerlinVolumeParams, y_scale) == 32);
    assert(offsetof(AnvilPerlinVolumeParams, size_x) == 40);
    assert(offsetof(AnvilPerlinVolumeParams, size_y) == 44);
    assert(offsetof(AnvilPerlinVolumeParams, size_z) == 48);
    assert(offsetof(AnvilPerlinVolumeParams, min_block_x) == 52);
    assert(offsetof(AnvilPerlinVolumeParams, min_block_y) == 56);
    assert(offsetof(AnvilPerlinVolumeParams, min_block_z) == 60);
    assert(offsetof(AnvilPerlinVolumeParams, step_block_x) == 64);
    assert(offsetof(AnvilPerlinVolumeParams, step_block_y) == 68);
    assert(offsetof(AnvilPerlinVolumeParams, step_block_z) == 72);
    assert(offsetof(AnvilPerlinVolumeParams, amplitude_f32_bits) == 76);
    assert(offsetof(AnvilPerlinVolumeParams, fault_mode) == 80);
    assert(offsetof(AnvilPerlinVolumeParams, reserved) == 84);

    assert(sizeof(AnvilSmearedPerlinVolumeParams) == 96);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, offset_x) == 0);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, offset_y) == 8);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, offset_z) == 16);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, xz_scale) == 24);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, y_scale) == 32);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, fudge_y_scale) == 40);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, size_x) == 48);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, size_y) == 52);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, size_z) == 56);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, min_block_x) == 60);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, min_block_y) == 64);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, min_block_z) == 68);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, step_block_x) == 72);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, step_block_y) == 76);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, step_block_z) == 80);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, amplitude_f32_bits) == 84);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, fault_mode) == 88);
    assert(offsetof(AnvilSmearedPerlinVolumeParams, reserved) == 92);

    assert(sizeof(AnvilWorldgenStats) == 32);
    assert(offsetof(AnvilWorldgenStats, volumes_evaluated) == 0);
    assert(offsetof(AnvilWorldgenStats, columns_evaluated) == 8);
    assert(offsetof(AnvilWorldgenStats, simd_lanes_evaluated) == 16);
    assert(offsetof(AnvilWorldgenStats, cells_accumulated) == 24);

    uint8_t perms[256];
    for (uint32_t i = 0; i < 256u; ++i) {
        perms[i] = (uint8_t)((i * 73u + 19u) & 255u);
    }
    uint32_t values[20];
    for (uint32_t i = 0; i < 20u; ++i) {
        values[i] = 0u;
    }
    AnvilPerlinVolumeParams params = {
        12.5,
        34.25,
        56.75,
        0.025,
        0.05,
        2,
        5,
        2,
        -16,
        -64,
        32,
        4,
        8,
        4,
        0x3f800000u,
        ANVIL_WORLDGEN_FAULT_NONE,
        0u
    };
    AnvilWorldgenStats stats = { 0u, 0u, 0u, 0u };
    assert(anvil_worldgen_perlin_add_to_volume(NULL, &params, values, 20u, &stats) == ANVIL_ERR_INVALID_ARG);
    assert(anvil_worldgen_perlin_add_to_volume(perms, &params, values, 19u, &stats) == ANVIL_ERR_BUFFER_TOO_SMALL);
    assert(anvil_worldgen_perlin_add_to_volume(perms, &params, values, 20u, &stats) == ANVIL_OK);
    assert(stats.volumes_evaluated == 1u);
    assert(stats.columns_evaluated == 4u);
    assert(stats.simd_lanes_evaluated == 16u);
    assert(stats.cells_accumulated == 20u);

    AnvilSmearedPerlinVolumeParams sparams = {
        12.5,
        34.25,
        56.75,
        0.025,
        0.05,
        1.0,
        2,
        5,
        2,
        -16,
        -64,
        32,
        4,
        8,
        4,
        0x3f800000u,
        ANVIL_WORLDGEN_FAULT_NONE,
        0u
    };
    AnvilWorldgenStats sstats = { 0u, 0u, 0u, 0u };
    assert(anvil_worldgen_smeared_perlin_add_to_volume(NULL, &sparams, values, 20u, &sstats) == ANVIL_ERR_INVALID_ARG);
    assert(anvil_worldgen_smeared_perlin_add_to_volume(perms, &sparams, values, 19u, &sstats) == ANVIL_ERR_BUFFER_TOO_SMALL);
    assert(anvil_worldgen_smeared_perlin_add_to_volume(perms, &sparams, values, 20u, &sstats) == ANVIL_OK);
    assert(sstats.volumes_evaluated == 1u);
    assert(sstats.columns_evaluated == 4u);
    assert(sstats.simd_lanes_evaluated == 16u);
    assert(sstats.cells_accumulated == 20u);
}

#endif
