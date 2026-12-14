#ifndef ANVIL_OCCLUSION_V4_H
#define ANVIL_OCCLUSION_V4_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum AnvilOcclusionFaultMode {
    ANVIL_OCCLUSION_FAULT_NONE = 0,
    ANVIL_OCCLUSION_FAULT_CULL_ALL_SECTIONS = 1,
    ANVIL_OCCLUSION_FAULT_DISABLE_SMART_CULL = 2,
} AnvilOcclusionFaultMode;

#define ANVIL_SEC_VIS_MASK_ALL 0x0000000FFFFFFFFFull
#define ANVIL_SEC_FLAG_CHUNK_LOADED (1ull << 36)
#define ANVIL_SEC_FLAG_EMPTY (1ull << 37)
#define ANVIL_SEC_FLAG_UNCOMPILED (1ull << 38)
#define ANVIL_SEC_FLAG_VALID (1ull << 39)

typedef struct AnvilSectionGraphConfig {
    double cam_x;
    double cam_y;
    double cam_z;
    double frustum_cam_x;
    double frustum_cam_y;
    double frustum_cam_z;
    int32_t cam_block_x;
    int32_t cam_block_y;
    int32_t cam_block_z;
    int32_t center_sec_x;
    int32_t center_sec_z;
    int32_t min_sec_y;
    int32_t max_sec_y;
    int32_t view_distance;
    int32_t min_block_y;
    int32_t max_block_y;
    uint32_t smart_cull;
    uint32_t fault_mode;
    uint32_t view_vec_f32_bits[4];
    uint32_t planes_f32_bits[24];
} AnvilSectionGraphConfig;

typedef struct AnvilSectionGraphStats {
    uint64_t traversals_executed;
    uint64_t bfs_nodes_popped;
    uint64_t octree_branches_tested;
    uint64_t visible_sections_emitted;
    uint64_t nearby_sections_emitted;
} AnvilSectionGraphStats;

uint32_t anvil_section_graph_scratch_bytes(uint32_t total_sections);

int32_t anvil_traverse_section_graph(
    const AnvilSectionGraphConfig* cfg,
    const uint64_t* section_states,
    uint32_t total_sections,
    uint8_t* scratch_buf,
    uint32_t scratch_cap_bytes,
    uint32_t* out_visible_indices,
    uint32_t* out_nearby_indices,
    uint32_t* out_waiting_chunk_indices,
    uint32_t* out_empty_uncompiled_indices,
    uint32_t out_cap,
    uint32_t* out_counts_4,
    AnvilSectionGraphStats* out_stats
);

#ifdef __cplusplus
}
#endif

#endif
