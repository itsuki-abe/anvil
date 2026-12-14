#ifndef ANVIL_CHUNKRENDER_H
#define ANVIL_CHUNKRENDER_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum AnvilChunkRenderFaultMode {
    ANVIL_CHUNK_FAULT_NONE = 0,
    ANVIL_CHUNK_FAULT_CLEAR_VISGRAPH = 1,
    ANVIL_CHUNK_FAULT_INVERT_SORT_ORDER = 2,
} AnvilChunkRenderFaultMode;

typedef enum AnvilQuadSortMode {
    ANVIL_SORT_DISTANCE_SQ = 0,
    ANVIL_SORT_ORTHOGRAPHIC_Z = 1,
} AnvilQuadSortMode;

typedef struct AnvilVisGraphConfig {
    uint32_t fault_mode;
    uint32_t flags;
} AnvilVisGraphConfig;

typedef struct AnvilQuadSortConfig {
    uint32_t quad_count;
    uint32_t sort_mode;
    uint32_t origin_x_bits;
    uint32_t origin_y_bits;
    uint32_t origin_z_bits;
    uint32_t index_bytes;
    uint32_t fault_mode;
    uint32_t flags;
} AnvilQuadSortConfig;

typedef struct AnvilChunkRenderStats {
    uint64_t visgraphs_resolved;
    uint64_t bfs_voxels_visited;
    uint64_t sort_batches_executed;
    uint64_t quads_sorted;
} AnvilChunkRenderStats;

int32_t anvil_visgraph_resolve(
    const uint64_t* opaque_words_64,
    const AnvilVisGraphConfig* cfg,
    uint64_t* out_visibility_mask,
    AnvilChunkRenderStats* out_stats
);

int32_t anvil_decode_pulled_quad_centroids(
    const uint8_t* section_buf_ptr,
    uint32_t section_buf_len,
    uint32_t quad_count,
    uint32_t face_stride_bytes,
    uint32_t baked_quad_stride_bytes,
    uint32_t* out_centroids_f32_bits
);

int32_t anvil_sort_translucent_quads(
    const uint32_t* centroids_f32_bits,
    const AnvilQuadSortConfig* cfg,
    uint64_t* scratch_keys_u64,
    uint32_t scratch_cap_u64,
    uint8_t* out_index_bytes,
    uint32_t out_index_cap_bytes,
    AnvilChunkRenderStats* out_stats
);

#ifdef __cplusplus
}
#endif

#endif
