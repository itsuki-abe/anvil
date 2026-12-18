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

typedef struct AnvilSkyCheckNode {
    int64_t block_pos;
    int32_t lowest_source_y;
    int32_t max_neighbor_lowest_y;
    int32_t top_section_y;
    int32_t bottom_section_y;
} AnvilSkyCheckNode;

typedef struct AnvilLightStats {
    uint64_t batches_executed;
    uint64_t nodes_checked;
    uint64_t decrease_steps;
    uint64_t increase_steps;
    uint64_t nibbles_written;
} AnvilLightStats;

typedef enum AnvilRedstoneFaultMode {
    ANVIL_REDSTONE_FAULT_NONE = 0,
    ANVIL_REDSTONE_FAULT_DECAY_BY_TWO = 1,
} AnvilRedstoneFaultMode;

#define ANVIL_REDSTONE_MAX_WIRES 2048u
#define ANVIL_REDSTONE_MAX_NEIGHBORS 12u

typedef struct AnvilRedstoneWireNode {
    uint8_t current_power;
    uint8_t ext_power;
    uint8_t neighbor_count;
    uint8_t reserved_u8;
    uint16_t neighbor_indices[12];
    uint32_t reserved_u32;
} AnvilRedstoneWireNode;

typedef struct AnvilRedstoneBatchConfig {
    uint32_t node_count;
    uint32_t fault_mode;
    uint32_t flags;
    uint32_t reserved;
} AnvilRedstoneBatchConfig;

typedef struct AnvilRedstoneStats {
    uint64_t networks_solved;
    uint64_t wires_evaluated;
    uint64_t edges_relaxed;
    uint64_t wires_changed;
} AnvilRedstoneStats;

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

int32_t anvil_light_propagate_sky_batch(
    void* ctx,
    const AnvilLightBatchConfig* cfg,
    AnvilLightSectionView* sections,
    const AnvilSkyCheckNode* check_nodes,
    uint32_t* out_work_count,
    AnvilLightStats* out_stats
);

int32_t anvil_redstone_solve_wire_network(
    const AnvilRedstoneBatchConfig* cfg,
    const AnvilRedstoneWireNode* nodes,
    uint8_t* out_powers,
    uint16_t* out_changed_indices,
    uint32_t* out_changed_count,
    AnvilRedstoneStats* out_stats
);

#endif
