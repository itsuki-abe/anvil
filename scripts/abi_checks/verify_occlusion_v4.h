#ifndef ANVIL_VERIFY_OCCLUSION_V4_ABI_H
#define ANVIL_VERIFY_OCCLUSION_V4_ABI_H

#include <assert.h>
#include <stddef.h>
#include <stdint.h>

_Static_assert(sizeof(AnvilSectionGraphConfig) == 208, "AnvilSectionGraphConfig size");
_Static_assert(_Alignof(AnvilSectionGraphConfig) == 8, "AnvilSectionGraphConfig align");
_Static_assert(offsetof(AnvilSectionGraphConfig, cam_x) == 0, "AnvilSectionGraphConfig.cam_x");
_Static_assert(offsetof(AnvilSectionGraphConfig, cam_y) == 8, "AnvilSectionGraphConfig.cam_y");
_Static_assert(offsetof(AnvilSectionGraphConfig, cam_z) == 16, "AnvilSectionGraphConfig.cam_z");
_Static_assert(offsetof(AnvilSectionGraphConfig, frustum_cam_x) == 24, "AnvilSectionGraphConfig.frustum_cam_x");
_Static_assert(offsetof(AnvilSectionGraphConfig, frustum_cam_y) == 32, "AnvilSectionGraphConfig.frustum_cam_y");
_Static_assert(offsetof(AnvilSectionGraphConfig, frustum_cam_z) == 40, "AnvilSectionGraphConfig.frustum_cam_z");
_Static_assert(offsetof(AnvilSectionGraphConfig, cam_block_x) == 48, "AnvilSectionGraphConfig.cam_block_x");
_Static_assert(offsetof(AnvilSectionGraphConfig, cam_block_y) == 52, "AnvilSectionGraphConfig.cam_block_y");
_Static_assert(offsetof(AnvilSectionGraphConfig, cam_block_z) == 56, "AnvilSectionGraphConfig.cam_block_z");
_Static_assert(offsetof(AnvilSectionGraphConfig, center_sec_x) == 60, "AnvilSectionGraphConfig.center_sec_x");
_Static_assert(offsetof(AnvilSectionGraphConfig, center_sec_z) == 64, "AnvilSectionGraphConfig.center_sec_z");
_Static_assert(offsetof(AnvilSectionGraphConfig, min_sec_y) == 68, "AnvilSectionGraphConfig.min_sec_y");
_Static_assert(offsetof(AnvilSectionGraphConfig, max_sec_y) == 72, "AnvilSectionGraphConfig.max_sec_y");
_Static_assert(offsetof(AnvilSectionGraphConfig, view_distance) == 76, "AnvilSectionGraphConfig.view_distance");
_Static_assert(offsetof(AnvilSectionGraphConfig, min_block_y) == 80, "AnvilSectionGraphConfig.min_block_y");
_Static_assert(offsetof(AnvilSectionGraphConfig, max_block_y) == 84, "AnvilSectionGraphConfig.max_block_y");
_Static_assert(offsetof(AnvilSectionGraphConfig, smart_cull) == 88, "AnvilSectionGraphConfig.smart_cull");
_Static_assert(offsetof(AnvilSectionGraphConfig, fault_mode) == 92, "AnvilSectionGraphConfig.fault_mode");
_Static_assert(offsetof(AnvilSectionGraphConfig, view_vec_f32_bits) == 96, "AnvilSectionGraphConfig.view_vec_f32_bits");
_Static_assert(offsetof(AnvilSectionGraphConfig, planes_f32_bits) == 112, "AnvilSectionGraphConfig.planes_f32_bits");

_Static_assert(sizeof(AnvilSectionGraphStats) == 40, "AnvilSectionGraphStats size");
_Static_assert(_Alignof(AnvilSectionGraphStats) == 8, "AnvilSectionGraphStats align");
_Static_assert(offsetof(AnvilSectionGraphStats, traversals_executed) == 0, "AnvilSectionGraphStats.traversals_executed");
_Static_assert(offsetof(AnvilSectionGraphStats, bfs_nodes_popped) == 8, "AnvilSectionGraphStats.bfs_nodes_popped");
_Static_assert(offsetof(AnvilSectionGraphStats, octree_branches_tested) == 16, "AnvilSectionGraphStats.octree_branches_tested");
_Static_assert(offsetof(AnvilSectionGraphStats, visible_sections_emitted) == 24, "AnvilSectionGraphStats.visible_sections_emitted");
_Static_assert(offsetof(AnvilSectionGraphStats, nearby_sections_emitted) == 32, "AnvilSectionGraphStats.nearby_sections_emitted");

static inline void verify_occlusion_v4_abi(void) {
    assert(ANVIL_OCCLUSION_FAULT_NONE == 0);
    assert(ANVIL_OCCLUSION_FAULT_CULL_ALL_SECTIONS == 1);
    assert(ANVIL_OCCLUSION_FAULT_DISABLE_SMART_CULL == 2);
    assert(ANVIL_SEC_VIS_MASK_ALL == 0x0000000FFFFFFFFFull);
    assert(ANVIL_SEC_FLAG_CHUNK_LOADED == (1ull << 36));
    assert(ANVIL_SEC_FLAG_EMPTY == (1ull << 37));
    assert(ANVIL_SEC_FLAG_UNCOMPILED == (1ull << 38));
    assert(ANVIL_SEC_FLAG_VALID == (1ull << 39));
    assert(anvil_section_graph_scratch_bytes(0u) >= 8192u);
    assert(anvil_section_graph_scratch_bytes(64u) >= 16384u);
    assert(anvil_traverse_section_graph(NULL, NULL, 0u, NULL, 0u, NULL, NULL, NULL, NULL, 0u, NULL, NULL) == ANVIL_ERR_INVALID_ARG);
}

#endif
