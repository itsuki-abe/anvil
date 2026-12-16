#ifndef ANVIL_MESHER_V4_H
#define ANVIL_MESHER_V4_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define ANVIL_MESH_GRID_DIM 20u
#define ANVIL_MESH_GRID_VOLUME 8000u

#define ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE 1u
#define ANVIL_VOXEL_FLAG_SOLID_RENDER 2u
#define ANVIL_VOXEL_FLAG_COLLISION_FULL_BLOCK 4u
#define ANVIL_VOXEL_FLAG_EMISSIVE 8u
#define ANVIL_VOXEL_OPAQUE_FACE_SHIFT 4u
#define ANVIL_VOXEL_FLAG_LEAVES 1024u
#define ANVIL_VOXEL_FLAG_GLASS_LIKE 2048u

typedef enum AnvilMeshLighterMode {
    ANVIL_MESH_LIGHTER_VANILLA = 0,
    ANVIL_MESH_LIGHTER_NEOFORGE_ENHANCED = 1,
    ANVIL_MESH_LIGHTER_FABRIC_INDIGO = 2,
} AnvilMeshLighterMode;

typedef enum AnvilMeshFaultMode {
    ANVIL_MESH_FAULT_NONE = 0,
    ANVIL_MESH_FAULT_FLAT_FULLBRIGHT_AO = 1,
    ANVIL_MESH_FAULT_CULL_ALL_FACES = 2,
} AnvilMeshFaultMode;

#define ANVIL_QUAD_FLAG_USE_AO 1u
#define ANVIL_QUAD_FLAG_HAS_CULL_DIR 2u
#define ANVIL_QUAD_FLAG_PRECHECKED_VISIBLE 4u
#define ANVIL_QUAD_FLAG_SKIP_FAST_CULL 8u

#define ANVIL_MESH_CFG_FLAG_RAW_LIGHT_MSB 1u
#define ANVIL_MESH_CFG_FLAG_BUCKET_FACES 2u
#define ANVIL_MESH_CFG_FLAG_LIGHTWEIGHT_CULL 4u
#define ANVIL_QUAD_EXT_FLAT_USE_CULL_POS 0x100u
#define ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE 0x200u
#define ANVIL_QUAD_EXT_NO_NOMINAL_DIR 0x400u
#define ANVIL_QUAD_EXT_UNBUCKETED 0x800u
#define ANVIL_QUAD_EXT2_PRELIT_FLUID 0x80000000u
#define ANVIL_MESH_BUCKET_COUNT 7u
#define ANVIL_MESH_EMITTED_BUCKETED_LEN 17u

typedef struct AnvilMeshQuadInput {
    uint8_t local_x;
    uint8_t local_y;
    uint8_t local_z;
    uint8_t nominal_dir;
    uint8_t cull_dir;
    uint8_t shade_dir;
    uint8_t layer_id;
    uint8_t light_emission;
    uint32_t quad_flags;
    uint32_t tint_color_argb;
    uint32_t baked_quad_slot;
    uint32_t pos_x_f32_bits;
    uint32_t pos_y_f32_bits;
    uint32_t pos_z_f32_bits;
    uint32_t vert_xyz_f32_bits[12];
    uint32_t reserved0;
    uint32_t reserved1;
} AnvilMeshQuadInput;

typedef struct AnvilMeshSectionConfig {
    uint32_t lighter_mode;
    uint32_t cardinal_shade_f32_bits[6];
    uint32_t fault_mode;
    uint32_t flags;
    uint32_t quad_count;
    uint32_t max_faces_per_layer[3];
    uint32_t reserved;
} AnvilMeshSectionConfig;

typedef struct AnvilMeshSectionStats {
    uint64_t sections_compiled;
    uint64_t quads_input;
    uint64_t quads_culled;
    uint64_t quads_emitted;
    uint64_t ao_quads_lit;
    uint64_t simd_batches_evaluated;
} AnvilMeshSectionStats;

int32_t anvil_mesh_compile_section_quads(
    const uint16_t* voxel_flags_8000,
    const uint32_t* voxel_shade_f32_bits_8000,
    const uint32_t* voxel_light_u32_8000,
    const AnvilMeshQuadInput* quads_in,
    const AnvilMeshSectionConfig* cfg,
    uint8_t* out_face_buf_solid,
    uint8_t* out_face_buf_cutout,
    uint8_t* out_face_buf_translucent,
    uint32_t* out_unique_quad_slots_solid,
    uint32_t* out_unique_quad_slots_cutout,
    uint32_t* out_unique_quad_slots_translucent,
    int32_t* scratch_dedup_table_3x,
    uint32_t dedup_stride,
    uint32_t* out_emitted_faces_3,
    uint32_t* out_unique_counts_3,
    AnvilMeshSectionStats* out_stats
);

#ifdef __cplusplus
}
#endif

#endif
