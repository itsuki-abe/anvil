#ifndef ANVIL_VERIFY_EXPLOSION_V4_ABI_H
#define ANVIL_VERIFY_EXPLOSION_V4_ABI_H

#include <assert.h>
#include <stddef.h>
#include <stdint.h>

_Static_assert(sizeof(AnvilExplosionConfig) == 56, "AnvilExplosionConfig size");
_Static_assert(_Alignof(AnvilExplosionConfig) == 8, "AnvilExplosionConfig align");
_Static_assert(offsetof(AnvilExplosionConfig, center_x) == 0, "AnvilExplosionConfig.center_x");
_Static_assert(offsetof(AnvilExplosionConfig, center_y) == 8, "AnvilExplosionConfig.center_y");
_Static_assert(offsetof(AnvilExplosionConfig, center_z) == 16, "AnvilExplosionConfig.center_z");
_Static_assert(offsetof(AnvilExplosionConfig, origin_x) == 24, "AnvilExplosionConfig.origin_x");
_Static_assert(offsetof(AnvilExplosionConfig, origin_y) == 28, "AnvilExplosionConfig.origin_y");
_Static_assert(offsetof(AnvilExplosionConfig, origin_z) == 32, "AnvilExplosionConfig.origin_z");
_Static_assert(offsetof(AnvilExplosionConfig, size_x) == 36, "AnvilExplosionConfig.size_x");
_Static_assert(offsetof(AnvilExplosionConfig, size_y) == 40, "AnvilExplosionConfig.size_y");
_Static_assert(offsetof(AnvilExplosionConfig, size_z) == 44, "AnvilExplosionConfig.size_z");
_Static_assert(offsetof(AnvilExplosionConfig, fault_mode) == 48, "AnvilExplosionConfig.fault_mode");
_Static_assert(offsetof(AnvilExplosionConfig, reserved) == 52, "AnvilExplosionConfig.reserved");

_Static_assert(sizeof(AnvilExplosionStats) == 32, "AnvilExplosionStats size");
_Static_assert(_Alignof(AnvilExplosionStats) == 8, "AnvilExplosionStats align");
_Static_assert(offsetof(AnvilExplosionStats, batches_executed) == 0, "AnvilExplosionStats.batches_executed");
_Static_assert(offsetof(AnvilExplosionStats, rays_traced) == 8, "AnvilExplosionStats.rays_traced");
_Static_assert(offsetof(AnvilExplosionStats, steps_taken) == 16, "AnvilExplosionStats.steps_taken");
_Static_assert(offsetof(AnvilExplosionStats, blocks_hit) == 24, "AnvilExplosionStats.blocks_hit");

static inline void verify_explosion_v4_abi(void) {
    assert(ANVIL_EXPLOSION_FAULT_NONE == 0);
    assert(ANVIL_EXPLOSION_FAULT_ZERO_ATTENUATION == 1);
    assert(ANVIL_EXPLOSION_RAY_COUNT == 1352u);
    assert(ANVIL_EXPLOSION_FLAG_HAS_RESISTANCE == 1u);
    assert(ANVIL_EXPLOSION_FLAG_DESTRUCTIBLE == 2u);
    assert(ANVIL_EXPLOSION_FLAG_IN_BOUNDS == 4u);
    assert(anvil_explosion_raycast_batch_v4(NULL, NULL, 0u, NULL, NULL, 0u, NULL, 0u, NULL, NULL, 0u, NULL) == ANVIL_ERR_INVALID_ARG);
}

#endif
