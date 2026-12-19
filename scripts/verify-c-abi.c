#include <assert.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include "../native/include/anvil.h"
#include "abi_checks/verify_worldgen.h"
#include "abi_checks/verify_lightredstone.h"
#include "abi_checks/verify_asset.h"
#include "abi_checks/verify_network.h"
#include "abi_checks/verify_spatial_v2.h"
#include "abi_checks/verify_chunkrender.h"
#include "abi_checks/verify_culling.h"
#include "abi_checks/verify_batch.h"
#include "abi_checks/verify_shader.h"
#include "abi_checks/verify_mesher_v4.h"
#include "abi_checks/verify_occlusion_v4.h"
#include "abi_checks/verify_shader_v4.h"
#include "abi_checks/verify_explosion_v4.h"
#include "abi_checks/verify_aquifer_v4.h"

static void verify_all_52_exported_symbols_linked(void) {
    const uintptr_t exported_symbols[52] = {
        (uintptr_t)&anvil_abi_version,
        (uintptr_t)&anvil_target_info,
        (uintptr_t)&anvil_engine_create,
        (uintptr_t)&anvil_engine_destroy,
        (uintptr_t)&anvil_engine_allocated_bytes,
        (uintptr_t)&anvil_world_create,
        (uintptr_t)&anvil_world_destroy,
        (uintptr_t)&anvil_world_bind_soa,
        (uintptr_t)&anvil_world_section_add_entity,
        (uintptr_t)&anvil_world_section_remove_entity,
        (uintptr_t)&anvil_world_section_set_status,
        (uintptr_t)&anvil_world_section_remove_key,
        (uintptr_t)&anvil_world_clear,
        (uintptr_t)&anvil_world_query_aabb,
        (uintptr_t)&anvil_spatial_v2_simd_level,
        (uintptr_t)&anvil_spatial_v2_hardware_simd_level,
        (uintptr_t)&anvil_spatial_v2_set_simd_override,
        (uintptr_t)&anvil_spatial_v2_collide_axis,
        (uintptr_t)&anvil_spatial_v2_collide_movement,
        (uintptr_t)&anvil_worldgen_perlin_add_to_volume,
        (uintptr_t)&anvil_worldgen_smeared_perlin_add_to_volume,
        (uintptr_t)&anvil_light_create_context,
        (uintptr_t)&anvil_light_destroy_context,
        (uintptr_t)&anvil_light_propagate_block_batch,
        (uintptr_t)&anvil_light_propagate_sky_batch,
        (uintptr_t)&anvil_redstone_solve_wire_network,
        (uintptr_t)&anvil_asset_parse_json_utf8,
        (uintptr_t)&anvil_net_deflater_create,
        (uintptr_t)&anvil_net_deflater_destroy,
        (uintptr_t)&anvil_net_deflater_set_fault_mode,
        (uintptr_t)&anvil_net_zlib_compress,
        (uintptr_t)&anvil_net_zlib_decompress,
        (uintptr_t)&anvil_net_varint21_try_frame,
        (uintptr_t)&anvil_net_varint21_write,
        (uintptr_t)&anvil_visgraph_resolve,
        (uintptr_t)&anvil_decode_pulled_quad_centroids,
        (uintptr_t)&anvil_sort_translucent_quads,
        (uintptr_t)&anvil_cull_aabbs_frustum_occlusion,
        (uintptr_t)&anvil_batch_pack_baked_quads,
        (uintptr_t)&anvil_image_compute_transparency_rgba,
        (uintptr_t)&anvil_image_abgr_to_argb_copy,
        (uintptr_t)&anvil_image_fill_rect_rgba,
        (uintptr_t)&anvil_shader_parse_properties,
        (uintptr_t)&anvil_shader_preprocess_glsl,
        (uintptr_t)&anvil_cull_shadow_cascade,
        (uintptr_t)&anvil_mesh_compile_section_quads,
        (uintptr_t)&anvil_section_graph_scratch_bytes,
        (uintptr_t)&anvil_traverse_section_graph,
        (uintptr_t)&anvil_shader_preprocess_glsl_v4,
        (uintptr_t)&anvil_explosion_raycast_batch_v4,
        (uintptr_t)&anvil_aquifer_find_nearest3_v4,
        (uintptr_t)&anvil_aquifer_compute_batch_v4
    };
    for (size_t i = 0; i < 52; ++i) {
        assert(exported_symbols[i] != 0u);
    }
}

int main(void) {
    assert(sizeof(AnvilEngineConfig) == 16);
    assert(offsetof(AnvilEngineConfig, abi_version) == 0);
    assert(offsetof(AnvilEngineConfig, flags) == 4);
    assert(offsetof(AnvilEngineConfig, mem_budget_bytes) == 8);

    assert(sizeof(AnvilWorldConfig) == 8);
    assert(offsetof(AnvilWorldConfig, initial_entity_cap) == 0);
    assert(offsetof(AnvilWorldConfig, initial_section_cap) == 4);

    assert(sizeof(AnvilControlHeader) == 64);
    assert(offsetof(AnvilControlHeader, dirty_flag) == 0);
    assert(offsetof(AnvilControlHeader, fault_mode) == 4);
    assert(offsetof(AnvilControlHeader, reserved) == 8);

    assert(sizeof(AnvilSoaView) == 80);
    assert(offsetof(AnvilSoaView, control) == 0);
    assert(offsetof(AnvilSoaView, dirty_words) == 8);
    assert(offsetof(AnvilSoaView, min_x) == 16);
    assert(offsetof(AnvilSoaView, min_y) == 24);
    assert(offsetof(AnvilSoaView, min_z) == 32);
    assert(offsetof(AnvilSoaView, max_x) == 40);
    assert(offsetof(AnvilSoaView, max_y) == 48);
    assert(offsetof(AnvilSoaView, max_z) == 56);
    assert(offsetof(AnvilSoaView, type_mask) == 64);
    assert(offsetof(AnvilSoaView, capacity) == 72);
    assert(offsetof(AnvilSoaView, dirty_words_len) == 76);

    assert(sizeof(AnvilAabb) == 48);
    assert(offsetof(AnvilAabb, min_x) == 0);
    assert(offsetof(AnvilAabb, min_y) == 8);
    assert(offsetof(AnvilAabb, min_z) == 16);
    assert(offsetof(AnvilAabb, max_x) == 24);
    assert(offsetof(AnvilAabb, max_y) == 32);
    assert(offsetof(AnvilAabb, max_z) == 40);

    assert(sizeof(AnvilQueryStats) == 48);
    assert(offsetof(AnvilQueryStats, queries_executed) == 0);
    assert(offsetof(AnvilQueryStats, dirty_slots_flushed) == 8);
    assert(offsetof(AnvilQueryStats, sections_visited) == 16);
    assert(offsetof(AnvilQueryStats, simd_vectors_evaluated) == 24);
    assert(offsetof(AnvilQueryStats, entities_tested) == 32);
    assert(offsetof(AnvilQueryStats, intersections_emitted) == 40);

    assert(ANVIL_ABI_VERSION == 4u);
    assert(anvil_abi_version() == ANVIL_ABI_VERSION);
    verify_all_52_exported_symbols_linked();
    verify_worldgen_abi();
    verify_lightredstone_abi();
    verify_asset_abi();
    verify_network_abi();
    verify_spatial_v2_abi();
    verify_chunkrender_abi();
    verify_culling_abi();
    verify_batch_abi();
    verify_shader_abi();
    verify_mesher_v4_abi();
    verify_occlusion_v4_abi();
    verify_shader_v4_abi();
    verify_explosion_v4_abi();
    verify_aquifer_v4_abi();
    assert(anvil_target_info() != 0);

    AnvilEngineConfig ecfg = { ANVIL_ABI_VERSION, 0, 0 };
    AnvilEngine* engine = NULL;
    assert(anvil_engine_create(&ecfg, &engine) == ANVIL_OK);
    assert(engine != NULL);

    AnvilWorldConfig wcfg = { 64, 16 };
    AnvilWorld* world = NULL;
    assert(anvil_world_create(engine, &wcfg, &world) == ANVIL_OK);
    assert(world != NULL);
    assert(anvil_world_clear(world) == ANVIL_OK);

    anvil_engine_destroy(engine);
    anvil_world_destroy(world);
    printf("C-ABI layout and linkage verified (ABI v%u)\n", anvil_abi_version());
    return 0;
}
