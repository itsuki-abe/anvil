#ifndef ANVIL_H
#define ANVIL_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define ANVIL_ABI_VERSION 4u

typedef struct AnvilEngine AnvilEngine;
typedef struct AnvilWorld AnvilWorld;

typedef enum AnvilErrorCode {
    ANVIL_OK = 0,
    ANVIL_ERR_INVALID_ARG = 1,
    ANVIL_ERR_ABI_MISMATCH = 2,
    ANVIL_ERR_OUT_OF_MEMORY = 3,
    ANVIL_ERR_BUFFER_TOO_SMALL = 4,
    ANVIL_ERR_FALLBACK_REQUIRED = 5,
} AnvilErrorCode;

typedef enum AnvilFaultMode {
    ANVIL_FAULT_NONE = 0,
    ANVIL_FAULT_INCLUSIVE_MAX_X = 1,
    ANVIL_FAULT_REVERSE_SECTION_ORDER = 2,
    ANVIL_FAULT_SKIP_SCALAR_TAIL = 3,
} AnvilFaultMode;

typedef struct AnvilEngineConfig {
    uint32_t abi_version;
    uint32_t flags;
    uint64_t mem_budget_bytes;
} AnvilEngineConfig;

typedef struct AnvilWorldConfig {
    uint32_t initial_entity_cap;
    uint32_t initial_section_cap;
} AnvilWorldConfig;

typedef struct AnvilControlHeader {
    uint32_t dirty_flag;
    uint32_t fault_mode;
    uint64_t reserved[7];
} AnvilControlHeader;

typedef struct AnvilSoaView {
    AnvilControlHeader* control;
    uint64_t* dirty_words;
    const double* min_x;
    const double* min_y;
    const double* min_z;
    const double* max_x;
    const double* max_y;
    const double* max_z;
    const uint64_t* type_mask;
    uint32_t capacity;
    uint32_t dirty_words_len;
} AnvilSoaView;

typedef struct AnvilAabb {
    double min_x;
    double min_y;
    double min_z;
    double max_x;
    double max_y;
    double max_z;
} AnvilAabb;

typedef struct AnvilQueryStats {
    uint64_t queries_executed;
    uint64_t dirty_slots_flushed;
    uint64_t sections_visited;
    uint64_t simd_vectors_evaluated;
    uint64_t entities_tested;
    uint64_t intersections_emitted;
} AnvilQueryStats;

uint32_t anvil_abi_version(void);
uint32_t anvil_target_info(void);

int32_t anvil_engine_create(const AnvilEngineConfig* cfg, AnvilEngine** out_engine);
void anvil_engine_destroy(AnvilEngine* engine);
uint64_t anvil_engine_allocated_bytes(const AnvilEngine* engine);

int32_t anvil_world_create(AnvilEngine* engine, const AnvilWorldConfig* cfg, AnvilWorld** out_world);
void anvil_world_destroy(AnvilWorld* world);
int32_t anvil_world_clear(AnvilWorld* world);
int32_t anvil_world_bind_soa(AnvilWorld* world, const AnvilSoaView* view);

int32_t anvil_world_section_set_status(AnvilWorld* world, int64_t section_key, uint32_t is_accessible);
int32_t anvil_world_section_remove_key(AnvilWorld* world, int64_t section_key);
int32_t anvil_world_section_add_entity(AnvilWorld* world, int64_t section_key, uint32_t is_accessible, uint32_t slot_id);
int32_t anvil_world_section_remove_entity(AnvilWorld* world, int64_t section_key, uint32_t slot_id);

int32_t anvil_world_query_aabb(
    AnvilWorld* world,
    const AnvilAabb* query_box,
    uint64_t required_type_mask,
    uint32_t* out_slots,
    uint32_t out_capacity,
    uint32_t* out_count,
    AnvilQueryStats* out_stats
);

#include "anvil_worldgen.h"
#include "anvil_lightredstone.h"
#include "anvil_asset.h"
#include "anvil_network.h"
#include "anvil_spatial_v2.h"
#include "anvil_chunkrender.h"
#include "anvil_culling.h"
#include "anvil_batch.h"
#include "anvil_shader.h"
#include "anvil_mesher_v4.h"
#include "anvil_occlusion_v4.h"
#include "anvil_shader_v4.h"
#include "anvil_explosion_v4.h"
#include "anvil_aquifer_v4.h"

#ifdef __cplusplus
}
#endif

#endif
