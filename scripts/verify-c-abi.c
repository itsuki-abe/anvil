#include <assert.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include "../native/include/anvil.h"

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
    assert(offsetof(AnvilControlHeader, write_sequence) == 8);
    assert(offsetof(AnvilControlHeader, reserved) == 16);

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

    assert(anvil_abi_version() == ANVIL_ABI_VERSION);
    assert(anvil_target_info() != 0);

    AnvilEngineConfig ecfg = { ANVIL_ABI_VERSION, 0, 0 };
    AnvilEngine* engine = NULL;
    assert(anvil_engine_create(&ecfg, &engine) == ANVIL_OK);
    assert(engine != NULL);

    AnvilWorldConfig wcfg = { 64, 16 };
    AnvilWorld* world = NULL;
    assert(anvil_world_create(engine, &wcfg, &world) == ANVIL_OK);
    assert(world != NULL);

    anvil_world_destroy(world);
    anvil_engine_destroy(engine);
    printf("C-ABI layout and linkage verified (ABI v%u)\n", anvil_abi_version());
    return 0;
}
