#ifndef ANVIL_BATCH_H
#define ANVIL_BATCH_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum AnvilBatchFaultMode {
    ANVIL_BATCH_FAULT_NONE = 0,
    ANVIL_BATCH_FAULT_FLIP_Y_AND_SWAP_RB = 1,
    ANVIL_BATCH_FAULT_INVERT_TRANSPARENCY = 2,
} AnvilBatchFaultMode;

typedef enum AnvilBatchFormatKind {
    ANVIL_BATCH_FMT_ENTITY_36B = 0,
    ANVIL_BATCH_FMT_BLOCK_28B = 1,
} AnvilBatchFormatKind;

#define ANVIL_BATCH_FLAG_TRUSTED_NORMALS 1u
#define ANVIL_BATCH_FLAG_USE_FMA 2u
#define ANVIL_IMAGE_ALPHA_HAS_ZERO 1u
#define ANVIL_IMAGE_ALPHA_HAS_TRANSLUCENT 2u

typedef struct AnvilBatchPoseHeader {
    uint32_t pose_m_f32_bits[16];
    uint32_t normal_m_f32_bits[9];
    uint32_t matrix_props;
    uint32_t format_kind;
    uint32_t flags;
    uint32_t fault_mode;
    uint32_t reserved;
} AnvilBatchPoseHeader;

typedef struct AnvilBakedQuadInput {
    uint32_t pos_xyz_f32_bits[12];
    uint64_t packed_uv[4];
    uint32_t light_coords[4];
    uint32_t brightness[4];
    uint32_t color_argb;
    uint32_t overlay_coords;
    uint32_t light_emission;
    uint32_t direction_ordinal;
} AnvilBakedQuadInput;

typedef struct AnvilImageOpConfig {
    uint32_t img_width;
    uint32_t img_height;
    uint32_t rect_x0;
    uint32_t rect_y0;
    uint32_t rect_x1;
    uint32_t rect_y1;
    uint32_t color_argb;
    uint32_t fault_mode;
} AnvilImageOpConfig;

typedef struct AnvilBatchStats {
    uint64_t quads_packed;
    uint64_t vertices_emitted;
    uint64_t pixels_processed;
    uint64_t simd_vectors_evaluated;
} AnvilBatchStats;

int32_t anvil_batch_pack_baked_quads(
    const AnvilBatchPoseHeader* pose_hdr,
    const AnvilBakedQuadInput* quads,
    uint32_t quad_count,
    uint8_t* dst_vertex_bytes,
    uint32_t dst_cap_bytes,
    AnvilBatchStats* out_stats
);

int32_t anvil_image_compute_transparency_rgba(
    const uint8_t* pixels_abgr_ptr,
    uint64_t pixels_byte_len,
    const AnvilImageOpConfig* cfg,
    uint32_t* out_transparency_mask,
    AnvilBatchStats* out_stats
);

int32_t anvil_image_abgr_to_argb_copy(
    const uint8_t* src_pixels_abgr_ptr,
    uint32_t* dst_argb_ints,
    uint32_t pixel_count,
    uint32_t fault_mode,
    AnvilBatchStats* out_stats
);

int32_t anvil_image_fill_rect_rgba(
    uint8_t* dst_pixels_abgr_ptr,
    uint64_t pixels_byte_len,
    const AnvilImageOpConfig* cfg,
    AnvilBatchStats* out_stats
);

#ifdef __cplusplus
}
#endif

#endif
