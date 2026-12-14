#ifndef ANVIL_VERIFY_CULLING_ABI_H
#define ANVIL_VERIFY_CULLING_ABI_H

#include <assert.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>

_Static_assert(sizeof(AnvilOpaqueSectionEntry) == 16, "AnvilOpaqueSectionEntry size");
_Static_assert(offsetof(AnvilOpaqueSectionEntry, section_key) == 0, "AnvilOpaqueSectionEntry.section_key");
_Static_assert(offsetof(AnvilOpaqueSectionEntry, opaque_words_64) == 8, "AnvilOpaqueSectionEntry.opaque_words_64");

_Static_assert(sizeof(AnvilCullParams) == 152, "AnvilCullParams size");
_Static_assert(offsetof(AnvilCullParams, cam_x) == 0, "AnvilCullParams.cam_x");
_Static_assert(offsetof(AnvilCullParams, cam_y) == 8, "AnvilCullParams.cam_y");
_Static_assert(offsetof(AnvilCullParams, cam_z) == 16, "AnvilCullParams.cam_z");
_Static_assert(offsetof(AnvilCullParams, inflate_margin) == 24, "AnvilCullParams.inflate_margin");
_Static_assert(offsetof(AnvilCullParams, min_occlusion_dist_sq) == 32, "AnvilCullParams.min_occlusion_dist_sq");
_Static_assert(offsetof(AnvilCullParams, planes_f32_bits) == 40, "AnvilCullParams.planes_f32_bits");
_Static_assert(offsetof(AnvilCullParams, max_dda_steps) == 136, "AnvilCullParams.max_dda_steps");
_Static_assert(offsetof(AnvilCullParams, flags) == 140, "AnvilCullParams.flags");
_Static_assert(offsetof(AnvilCullParams, fault_mode) == 144, "AnvilCullParams.fault_mode");
_Static_assert(offsetof(AnvilCullParams, reserved) == 148, "AnvilCullParams.reserved");

_Static_assert(sizeof(AnvilCullStats) == 40, "AnvilCullStats size");
_Static_assert(offsetof(AnvilCullStats, candidates_tested) == 0, "AnvilCullStats.candidates_tested");
_Static_assert(offsetof(AnvilCullStats, frustum_passed) == 8, "AnvilCullStats.frustum_passed");
_Static_assert(offsetof(AnvilCullStats, occlusion_culled) == 16, "AnvilCullStats.occlusion_culled");
_Static_assert(offsetof(AnvilCullStats, dda_rays_cast) == 24, "AnvilCullStats.dda_rays_cast");
_Static_assert(offsetof(AnvilCullStats, simd_vectors_evaluated) == 32, "AnvilCullStats.simd_vectors_evaluated");

static inline uint32_t anvil_test_f32_bits(float v) {
    uint32_t u = 0;
    memcpy(&u, &v, sizeof(uint32_t));
    return u;
}

static inline void verify_culling_abi(void) {
    assert(ANVIL_CULL_FAULT_NONE == 0);
    assert(ANVIL_CULL_FAULT_INVERT_FRUSTUM == 1);
    assert(ANVIL_CULL_FAULT_FORCE_OCCLUDED == 2);
    assert(ANVIL_CULL_FLAG_ENABLE_OCCLUSION == 1u);
    assert(ANVIL_CULL_FLAG_EXCLUDE_TARGET_VOXEL == 2u);
    assert(anvil_cull_aabbs_frustum_occlusion(NULL, NULL, NULL, NULL, NULL, NULL, NULL, 1, NULL, 0, NULL, NULL) == ANVIL_ERR_INVALID_ARG);

    AnvilCullParams zero_params;
    memset(&zero_params, 0, sizeof(zero_params));
    double min_c = 1.0;
    double max_c = 2.0;
    uint8_t vis = 255;
    AnvilCullStats stats;
    memset(&stats, 0, sizeof(stats));
    assert(anvil_cull_aabbs_frustum_occlusion(&zero_params, &min_c, &min_c, &min_c, &max_c, &max_c, &max_c, 1, NULL, 0, &vis, &stats) == ANVIL_ERR_FALLBACK_REQUIRED);

    AnvilCullParams valid_params;
    memset(&valid_params, 0, sizeof(valid_params));
    valid_params.planes_f32_bits[0] = anvil_test_f32_bits(1.0f);
    valid_params.planes_f32_bits[3] = anvil_test_f32_bits(10.0f);
    valid_params.planes_f32_bits[4] = anvil_test_f32_bits(-1.0f);
    valid_params.planes_f32_bits[7] = anvil_test_f32_bits(10.0f);
    valid_params.planes_f32_bits[8] = anvil_test_f32_bits(0.0f);
    valid_params.planes_f32_bits[9] = anvil_test_f32_bits(1.0f);
    valid_params.planes_f32_bits[11] = anvil_test_f32_bits(10.0f);
    valid_params.planes_f32_bits[13] = anvil_test_f32_bits(-1.0f);
    valid_params.planes_f32_bits[15] = anvil_test_f32_bits(10.0f);
    valid_params.planes_f32_bits[18] = anvil_test_f32_bits(1.0f);
    valid_params.planes_f32_bits[19] = anvil_test_f32_bits(10.0f);
    valid_params.planes_f32_bits[22] = anvil_test_f32_bits(-1.0f);
    valid_params.planes_f32_bits[23] = anvil_test_f32_bits(10.0f);
    assert(anvil_cull_aabbs_frustum_occlusion(&valid_params, &min_c, &min_c, &min_c, &max_c, &max_c, &max_c, 1, NULL, 0, &vis, &stats) == ANVIL_OK);
    assert(vis == 1u);
    assert(stats.candidates_tested == 1u);
    assert(stats.frustum_passed == 1u);
}

#endif
