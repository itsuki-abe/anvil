#ifndef ANVIL_VERIFY_CHUNKRENDER_ABI_H
#define ANVIL_VERIFY_CHUNKRENDER_ABI_H

#include <assert.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>

_Static_assert(sizeof(AnvilVisGraphConfig) == 8, "AnvilVisGraphConfig size");
_Static_assert(offsetof(AnvilVisGraphConfig, fault_mode) == 0, "AnvilVisGraphConfig.fault_mode");
_Static_assert(offsetof(AnvilVisGraphConfig, flags) == 4, "AnvilVisGraphConfig.flags");

_Static_assert(sizeof(AnvilQuadSortConfig) == 32, "AnvilQuadSortConfig size");
_Static_assert(offsetof(AnvilQuadSortConfig, quad_count) == 0, "AnvilQuadSortConfig.quad_count");
_Static_assert(offsetof(AnvilQuadSortConfig, sort_mode) == 4, "AnvilQuadSortConfig.sort_mode");
_Static_assert(offsetof(AnvilQuadSortConfig, origin_x_bits) == 8, "AnvilQuadSortConfig.origin_x_bits");
_Static_assert(offsetof(AnvilQuadSortConfig, origin_y_bits) == 12, "AnvilQuadSortConfig.origin_y_bits");
_Static_assert(offsetof(AnvilQuadSortConfig, origin_z_bits) == 16, "AnvilQuadSortConfig.origin_z_bits");
_Static_assert(offsetof(AnvilQuadSortConfig, index_bytes) == 20, "AnvilQuadSortConfig.index_bytes");
_Static_assert(offsetof(AnvilQuadSortConfig, fault_mode) == 24, "AnvilQuadSortConfig.fault_mode");
_Static_assert(offsetof(AnvilQuadSortConfig, flags) == 28, "AnvilQuadSortConfig.flags");

_Static_assert(sizeof(AnvilChunkRenderStats) == 32, "AnvilChunkRenderStats size");
_Static_assert(offsetof(AnvilChunkRenderStats, visgraphs_resolved) == 0, "AnvilChunkRenderStats.visgraphs_resolved");
_Static_assert(offsetof(AnvilChunkRenderStats, bfs_voxels_visited) == 8, "AnvilChunkRenderStats.bfs_voxels_visited");
_Static_assert(offsetof(AnvilChunkRenderStats, sort_batches_executed) == 16, "AnvilChunkRenderStats.sort_batches_executed");
_Static_assert(offsetof(AnvilChunkRenderStats, quads_sorted) == 24, "AnvilChunkRenderStats.quads_sorted");

static inline void verify_chunkrender_abi(void) {
    assert(ANVIL_CHUNK_FAULT_NONE == 0);
    assert(ANVIL_CHUNK_FAULT_CLEAR_VISGRAPH == 1);
    assert(ANVIL_CHUNK_FAULT_INVERT_SORT_ORDER == 2);
    assert(ANVIL_SORT_DISTANCE_SQ == 0);
    assert(ANVIL_SORT_ORTHOGRAPHIC_Z == 1);
    assert(anvil_visgraph_resolve(NULL, NULL, NULL, NULL) == ANVIL_ERR_INVALID_ARG);
    assert(anvil_decode_pulled_quad_centroids(NULL, 0, 1, 16, 128, NULL) == ANVIL_ERR_INVALID_ARG);
    assert(anvil_sort_translucent_quads(NULL, NULL, NULL, 0, NULL, 0, NULL) == ANVIL_ERR_INVALID_ARG);

    uint64_t words[64];
    memset(words, 0, sizeof(words));
    AnvilVisGraphConfig vcfg = { ANVIL_CHUNK_FAULT_NONE, 0 };
    uint64_t vis_mask = 0;
    AnvilChunkRenderStats stats;
    memset(&stats, 0, sizeof(stats));
    assert(anvil_visgraph_resolve(words, &vcfg, &vis_mask, &stats) == ANVIL_OK);
    assert(vis_mask == ((1ULL << 36) - 1ULL));
    assert(stats.visgraphs_resolved == 1ULL);

    uint32_t centroids[6] = { 0u, 0u, 0u, 0x41200000u, 0u, 0u };
    uint64_t scratch[4] = { 0u, 0u, 0u, 0u };
    uint16_t indices[12];
    memset(indices, 0, sizeof(indices));
    AnvilQuadSortConfig scfg = {
        2u,
        ANVIL_SORT_DISTANCE_SQ,
        0u,
        0u,
        0u,
        2u,
        ANVIL_CHUNK_FAULT_NONE,
        0u
    };
    assert(anvil_sort_translucent_quads(
        centroids,
        &scfg,
        scratch,
        4u,
        (uint8_t*) indices,
        (uint32_t) sizeof(indices),
        &stats
    ) == ANVIL_OK);
    assert(indices[0] == 4u);
    assert(indices[6] == 0u);
    assert(stats.sort_batches_executed == 1ULL);
    assert(stats.quads_sorted == 2ULL);
}

#endif
