#ifndef ANVIL_VERIFY_BATCH_ABI_H
#define ANVIL_VERIFY_BATCH_ABI_H

#include <assert.h>
#include <stddef.h>
#include <stdint.h>

_Static_assert(sizeof(AnvilBatchPoseHeader) == 120, "AnvilBatchPoseHeader size");
_Static_assert(offsetof(AnvilBatchPoseHeader, pose_m_f32_bits) == 0, "AnvilBatchPoseHeader.pose_m_f32_bits");
_Static_assert(offsetof(AnvilBatchPoseHeader, normal_m_f32_bits) == 64, "AnvilBatchPoseHeader.normal_m_f32_bits");
_Static_assert(offsetof(AnvilBatchPoseHeader, matrix_props) == 100, "AnvilBatchPoseHeader.matrix_props");
_Static_assert(offsetof(AnvilBatchPoseHeader, format_kind) == 104, "AnvilBatchPoseHeader.format_kind");
_Static_assert(offsetof(AnvilBatchPoseHeader, flags) == 108, "AnvilBatchPoseHeader.flags");
_Static_assert(offsetof(AnvilBatchPoseHeader, fault_mode) == 112, "AnvilBatchPoseHeader.fault_mode");
_Static_assert(offsetof(AnvilBatchPoseHeader, reserved) == 116, "AnvilBatchPoseHeader.reserved");

_Static_assert(sizeof(AnvilBakedQuadInput) == 128, "AnvilBakedQuadInput size");
_Static_assert(offsetof(AnvilBakedQuadInput, pos_xyz_f32_bits) == 0, "AnvilBakedQuadInput.pos_xyz_f32_bits");
_Static_assert(offsetof(AnvilBakedQuadInput, packed_uv) == 48, "AnvilBakedQuadInput.packed_uv");
_Static_assert(offsetof(AnvilBakedQuadInput, light_coords) == 80, "AnvilBakedQuadInput.light_coords");
_Static_assert(offsetof(AnvilBakedQuadInput, brightness) == 96, "AnvilBakedQuadInput.brightness");
_Static_assert(offsetof(AnvilBakedQuadInput, color_argb) == 112, "AnvilBakedQuadInput.color_argb");
_Static_assert(offsetof(AnvilBakedQuadInput, overlay_coords) == 116, "AnvilBakedQuadInput.overlay_coords");
_Static_assert(offsetof(AnvilBakedQuadInput, light_emission) == 120, "AnvilBakedQuadInput.light_emission");
_Static_assert(offsetof(AnvilBakedQuadInput, direction_ordinal) == 124, "AnvilBakedQuadInput.direction_ordinal");

_Static_assert(sizeof(AnvilImageOpConfig) == 32, "AnvilImageOpConfig size");
_Static_assert(offsetof(AnvilImageOpConfig, img_width) == 0, "AnvilImageOpConfig.img_width");
_Static_assert(offsetof(AnvilImageOpConfig, img_height) == 4, "AnvilImageOpConfig.img_height");
_Static_assert(offsetof(AnvilImageOpConfig, rect_x0) == 8, "AnvilImageOpConfig.rect_x0");
_Static_assert(offsetof(AnvilImageOpConfig, rect_y0) == 12, "AnvilImageOpConfig.rect_y0");
_Static_assert(offsetof(AnvilImageOpConfig, rect_x1) == 16, "AnvilImageOpConfig.rect_x1");
_Static_assert(offsetof(AnvilImageOpConfig, rect_y1) == 20, "AnvilImageOpConfig.rect_y1");
_Static_assert(offsetof(AnvilImageOpConfig, color_argb) == 24, "AnvilImageOpConfig.color_argb");
_Static_assert(offsetof(AnvilImageOpConfig, fault_mode) == 28, "AnvilImageOpConfig.fault_mode");

_Static_assert(sizeof(AnvilBatchStats) == 32, "AnvilBatchStats size");
_Static_assert(offsetof(AnvilBatchStats, quads_packed) == 0, "AnvilBatchStats.quads_packed");
_Static_assert(offsetof(AnvilBatchStats, vertices_emitted) == 8, "AnvilBatchStats.vertices_emitted");
_Static_assert(offsetof(AnvilBatchStats, pixels_processed) == 16, "AnvilBatchStats.pixels_processed");
_Static_assert(offsetof(AnvilBatchStats, simd_vectors_evaluated) == 24, "AnvilBatchStats.simd_vectors_evaluated");

static inline void verify_batch_abi(void) {
    assert(ANVIL_BATCH_FAULT_NONE == 0);
    assert(ANVIL_BATCH_FAULT_FLIP_Y_AND_SWAP_RB == 1);
    assert(ANVIL_BATCH_FAULT_INVERT_TRANSPARENCY == 2);
    assert(ANVIL_BATCH_FMT_ENTITY_36B == 0);
    assert(ANVIL_BATCH_FMT_BLOCK_28B == 1);
    assert(ANVIL_BATCH_FLAG_TRUSTED_NORMALS == 1u);
    assert(ANVIL_BATCH_FLAG_USE_FMA == 2u);
    assert(ANVIL_IMAGE_ALPHA_HAS_ZERO == 1u);
    assert(ANVIL_IMAGE_ALPHA_HAS_TRANSLUCENT == 2u);
    assert(anvil_batch_pack_baked_quads(NULL, NULL, 1, NULL, 0, NULL) == ANVIL_ERR_INVALID_ARG);
    assert(anvil_image_compute_transparency_rgba(NULL, 0, NULL, NULL, NULL) == ANVIL_ERR_INVALID_ARG);
    assert(anvil_image_abgr_to_argb_copy(NULL, NULL, 1, 0, NULL) == ANVIL_ERR_INVALID_ARG);
    assert(anvil_image_fill_rect_rgba(NULL, 0, NULL, NULL) == ANVIL_ERR_INVALID_ARG);

    AnvilBatchPoseHeader pose = {0};
    pose.matrix_props = 4u;
    pose.format_kind = ANVIL_BATCH_FMT_ENTITY_36B;
    pose.flags = ANVIL_BATCH_FLAG_TRUSTED_NORMALS;
    AnvilBakedQuadInput quad = {0};
    uint8_t vbuf[144];
    vbuf[35] = 0xA5u;
    AnvilBatchStats stats = {0};
    assert(anvil_batch_pack_baked_quads(&pose, &quad, 1u, vbuf, sizeof(vbuf), &stats) == ANVIL_OK);
    assert(stats.quads_packed == 1u);
    assert(stats.vertices_emitted == 4u);
    assert(vbuf[35] == 0xA5u);

    uint8_t img[16] = {0};
    AnvilImageOpConfig icfg = { 2u, 2u, 0u, 0u, 2u, 2u, 0x80112233u, ANVIL_BATCH_FAULT_NONE };
    assert(anvil_image_fill_rect_rgba(img, sizeof(img), &icfg, &stats) == ANVIL_OK);
    uint32_t mask = 0u;
    assert(anvil_image_compute_transparency_rgba(img, sizeof(img), &icfg, &mask, &stats) == ANVIL_OK);
    assert(mask == ANVIL_IMAGE_ALPHA_HAS_TRANSLUCENT);
    uint32_t argb[4] = {0};
    assert(anvil_image_abgr_to_argb_copy(img, argb, 4u, ANVIL_BATCH_FAULT_NONE, &stats) == ANVIL_OK);
    assert(argb[0] == 0x80112233u);
}

#endif
