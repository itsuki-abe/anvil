#ifndef ANVIL_CULLING_H
#define ANVIL_CULLING_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum AnvilCullingFaultMode {
    ANVIL_CULL_FAULT_NONE = 0,
    ANVIL_CULL_FAULT_INVERT_FRUSTUM = 1,
    ANVIL_CULL_FAULT_FORCE_OCCLUDED = 2,
} AnvilCullingFaultMode;

#define ANVIL_CULL_FLAG_ENABLE_OCCLUSION 1u
#define ANVIL_CULL_FLAG_EXCLUDE_TARGET_VOXEL 2u

typedef struct AnvilOpaqueSectionEntry {
    int64_t section_key;
    const uint64_t* opaque_words_64;
} AnvilOpaqueSectionEntry;

typedef struct AnvilCullParams {
    double cam_x;
    double cam_y;
    double cam_z;
    double inflate_margin;
    double min_occlusion_dist_sq;
    uint32_t planes_f32_bits[24];
    uint32_t max_dda_steps;
    uint32_t flags;
    uint32_t fault_mode;
    uint32_t reserved;
} AnvilCullParams;

typedef struct AnvilCullStats {
    uint64_t candidates_tested;
    uint64_t frustum_passed;
    uint64_t occlusion_culled;
    uint64_t dda_rays_cast;
    uint64_t simd_vectors_evaluated;
} AnvilCullStats;

int32_t anvil_cull_aabbs_frustum_occlusion(
    const AnvilCullParams* params,
    const double* min_x,
    const double* min_y,
    const double* min_z,
    const double* max_x,
    const double* max_y,
    const double* max_z,
    uint32_t count,
    const AnvilOpaqueSectionEntry* sorted_sections,
    uint32_t section_count,
    uint8_t* out_visible_flags,
    AnvilCullStats* out_stats
);

#ifdef __cplusplus
}
#endif

#endif
