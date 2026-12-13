#ifndef ANVIL_SPATIAL_V2_H
#define ANVIL_SPATIAL_V2_H

#include <stdint.h>

typedef enum AnvilSimdLevel {
    ANVIL_SIMD_SCALAR_OR_SSE2 = 0,
    ANVIL_SIMD_AVX2 = 1,
    ANVIL_SIMD_NEON = 2,
} AnvilSimdLevel;

typedef enum AnvilSimdOverride {
    ANVIL_SIMD_OVERRIDE_AUTO = 0,
    ANVIL_SIMD_OVERRIDE_FORCE_BASELINE = 1,
    ANVIL_SIMD_OVERRIDE_FORCE_AVX2 = 2,
} AnvilSimdOverride;

typedef enum AnvilSpatialV2FaultMode {
    ANVIL_SPATIAL_V2_FAULT_NONE = 0,
    ANVIL_SPATIAL_V2_FAULT_IGNORE_EPSILON = 1,
    ANVIL_SPATIAL_V2_FAULT_SWAP_XZ_ORDER = 2,
} AnvilSpatialV2FaultMode;

typedef enum AnvilAxis {
    ANVIL_AXIS_X = 0,
    ANVIL_AXIS_Y = 1,
    ANVIL_AXIS_Z = 2,
} AnvilAxis;

typedef enum AnvilShapeCmdKind {
    ANVIL_SHAPE_CMD_EMPTY_RUN = 0,
    ANVIL_SHAPE_CMD_SINGLE_RUN = 1,
    ANVIL_SHAPE_CMD_MULTI_SOA = 2,
} AnvilShapeCmdKind;

typedef enum AnvilShapeFlags {
    ANVIL_SHAPE_FLAG_HAS_OFFSET = 1u,
    ANVIL_SHAPE_FLAG_SEAM_X = 2u,
    ANVIL_SHAPE_FLAG_SEAM_Y = 4u,
    ANVIL_SHAPE_FLAG_SEAM_Z = 8u,
} AnvilShapeFlags;

typedef struct AnvilVec3 {
    double x;
    double y;
    double z;
} AnvilVec3;

typedef struct AnvilVoxelSoaView {
    const double* min_x;
    const double* min_y;
    const double* min_z;
    const double* max_x;
    const double* max_y;
    const double* max_z;
    uint32_t box_count;
    uint32_t capacity;
} AnvilVoxelSoaView;

typedef struct AnvilShapeCmd {
    const AnvilVoxelSoaView* multi_soa;
    double offset_x;
    double offset_y;
    double offset_z;
    uint32_t kind;
    uint32_t start_index;
    uint32_t count;
    uint32_t flags;
} AnvilShapeCmd;

typedef struct AnvilCollideBatch {
    const AnvilVoxelSoaView* single_soa;
    const AnvilShapeCmd* cmds;
    uint32_t cmd_count;
    uint32_t fault_mode;
} AnvilCollideBatch;

typedef struct AnvilSpatialV2Stats {
    uint64_t movements_evaluated;
    uint64_t axis_sweeps_evaluated;
    uint64_t shapes_visited;
    uint64_t boxes_tested;
    uint64_t simd_vectors_evaluated;
    uint64_t active_simd_level;
} AnvilSpatialV2Stats;

uint32_t anvil_spatial_v2_simd_level(void);
uint32_t anvil_spatial_v2_hardware_simd_level(void);
int32_t anvil_spatial_v2_set_simd_override(uint32_t override_mode);

int32_t anvil_spatial_v2_collide_axis(
    uint32_t axis,
    const AnvilAabb* entity_box,
    double delta,
    const AnvilCollideBatch* batch,
    double* out_delta,
    AnvilSpatialV2Stats* out_stats
);

int32_t anvil_spatial_v2_collide_movement(
    const AnvilVec3* movement,
    const AnvilAabb* entity_box,
    const AnvilCollideBatch* batch,
    AnvilVec3* out_movement,
    AnvilSpatialV2Stats* out_stats
);

#endif
