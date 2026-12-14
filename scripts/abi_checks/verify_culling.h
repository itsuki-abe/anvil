#ifndef ANVIL_VERIFY_CULLING_ABI_H
#define ANVIL_VERIFY_CULLING_ABI_H

#include <assert.h>
#include <stddef.h>
#include <stdint.h>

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

static inline void verify_culling_abi(void) {
    assert(ANVIL_CULL_FAULT_NONE == 0);
    assert(ANVIL_CULL_FAULT_INVERT_FRUSTUM == 1);
    assert(ANVIL_CULL_FAULT_FORCE_OCCLUDED == 2);
    assert(ANVIL_CULL_FLAG_ENABLE_OCCLUSION == 1u);
    assert(ANVIL_CULL_FLAG_EXCLUDE_TARGET_VOXEL == 2u);
    assert(anvil_cull_aabbs_frustum_occlusion(NULL, NULL, NULL, NULL, NULL, NULL, NULL, 1, NULL, 0, NULL, NULL) == ANVIL_ERR_INVALID_ARG);
}

#endif
