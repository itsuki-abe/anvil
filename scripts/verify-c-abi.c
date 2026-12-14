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

    assert(ANVIL_ABI_VERSION == 3u);
    assert(anvil_abi_version() == ANVIL_ABI_VERSION);
    verify_worldgen_abi();
    verify_lightredstone_abi();
    verify_asset_abi();
    verify_network_abi();
    verify_spatial_v2_abi();
    verify_chunkrender_abi();
    verify_culling_abi();
    verify_batch_abi();
    verify_shader_abi();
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
