#ifndef ANVIL_VERIFY_LIGHTREDSTONE_ABI_H
#define ANVIL_VERIFY_LIGHTREDSTONE_ABI_H

static inline void verify_lightredstone_abi(void) {
    assert(sizeof(AnvilLightSectionView) == 32);
    assert(offsetof(AnvilLightSectionView, section_pos) == 0);
    assert(offsetof(AnvilLightSectionView, light_nibbles_2048) == 8);
    assert(offsetof(AnvilLightSectionView, opacity_emission_4096) == 16);
    assert(offsetof(AnvilLightSectionView, light_on_in_section) == 24);
    assert(offsetof(AnvilLightSectionView, dirty_out) == 28);

    assert(sizeof(AnvilLightBatchConfig) == 32);
    assert(offsetof(AnvilLightBatchConfig, section_count) == 0);
    assert(offsetof(AnvilLightBatchConfig, check_node_count) == 4);
    assert(offsetof(AnvilLightBatchConfig, fault_mode) == 8);
    assert(offsetof(AnvilLightBatchConfig, reserved) == 12);
    assert(offsetof(AnvilLightBatchConfig, work_queue_cap) == 16);
    assert(offsetof(AnvilLightBatchConfig, flags) == 24);

    assert(sizeof(AnvilLightStats) == 40);
    assert(offsetof(AnvilLightStats, batches_executed) == 0);
    assert(offsetof(AnvilLightStats, nodes_checked) == 8);
    assert(offsetof(AnvilLightStats, decrease_steps) == 16);
    assert(offsetof(AnvilLightStats, increase_steps) == 24);
    assert(offsetof(AnvilLightStats, nibbles_written) == 32);

    assert(ANVIL_LIGHT_FAULT_NONE == 0);
    assert(ANVIL_LIGHT_FAULT_WRONG_ATTENUATION == 1);
    assert(ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE == 2);

    AnvilEngineConfig ecfg = { ANVIL_ABI_VERSION, 0, 0 };
    AnvilEngine* engine = NULL;
    assert(anvil_engine_create(&ecfg, &engine) == ANVIL_OK);
    assert(engine != NULL);

    void* ctx = NULL;
    assert(anvil_light_create_context(engine, 128u, &ctx) == ANVIL_OK);
    assert(ctx != NULL);

    uint8_t nibbles[2048] = {0};
    AnvilLightSectionView sec = { 0, nibbles, NULL, 1u, 0u };
    AnvilLightBatchConfig bcfg = { 1u, 0u, ANVIL_LIGHT_FAULT_NONE, 0u, 0ull, 0ull };
    uint32_t work_count = 99u;
    AnvilLightStats stats = {0};
    assert(anvil_light_propagate_block_batch(ctx, &bcfg, &sec, NULL, &work_count, &stats) == ANVIL_OK);
    assert(work_count == 0u);
    assert(stats.batches_executed == 1ull);

    anvil_engine_destroy(engine);
    anvil_light_destroy_context(ctx);
}

#endif
