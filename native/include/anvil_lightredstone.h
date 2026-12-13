#ifndef ANVIL_LIGHTREDSTONE_H
#define ANVIL_LIGHTREDSTONE_H

#include <stdint.h>

typedef enum AnvilLightFaultMode {
    ANVIL_LIGHT_FAULT_NONE = 0,
    ANVIL_LIGHT_FAULT_WRONG_ATTENUATION = 1,
    ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE = 2,
} AnvilLightFaultMode;

typedef struct AnvilLightSectionView {
    int64_t section_pos;
    uint8_t* light_nibbles_2048;
    const uint8_t* opacity_emission_4096;
    uint32_t light_on_in_section;
    uint32_t dirty_out;
} AnvilLightSectionView;

typedef struct AnvilLightBatchConfig {
    uint32_t section_count;
    uint32_t check_node_count;
    uint32_t fault_mode;
    uint32_t reserved;
    uint64_t work_queue_cap;
    uint64_t flags;
} AnvilLightBatchConfig;

typedef struct AnvilLightStats {
    uint64_t batches_executed;
    uint64_t nodes_checked;
    uint64_t decrease_steps;
    uint64_t increase_steps;
    uint64_t nibbles_written;
} AnvilLightStats;

int32_t anvil_light_create_context(
    AnvilEngine* engine,
    uint32_t initial_queue_cap,
    void** out_ctx
);

void anvil_light_destroy_context(void* ctx);

int32_t anvil_light_propagate_block_batch(
    void* ctx,
    const AnvilLightBatchConfig* cfg,
    AnvilLightSectionView* sections,
    const int64_t* check_block_positions,
    uint32_t* out_work_count,
    AnvilLightStats* out_stats
);

#endif
