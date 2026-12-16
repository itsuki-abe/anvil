#ifndef ANVIL_VERIFY_MESHER_V4_ABI_H
#define ANVIL_VERIFY_MESHER_V4_ABI_H

#include <assert.h>
#include <stddef.h>
#include <stdint.h>

_Static_assert(ANVIL_MESH_LIGHTER_VANILLA == 0, "ANVIL_MESH_LIGHTER_VANILLA");
_Static_assert(ANVIL_MESH_LIGHTER_NEOFORGE_ENHANCED == 1, "ANVIL_MESH_LIGHTER_NEOFORGE_ENHANCED");
_Static_assert(ANVIL_MESH_LIGHTER_FABRIC_INDIGO == 2, "ANVIL_MESH_LIGHTER_FABRIC_INDIGO");

_Static_assert(ANVIL_VOXEL_FLAG_LEAVES == 1024u, "ANVIL_VOXEL_FLAG_LEAVES");
_Static_assert(ANVIL_VOXEL_FLAG_GLASS_LIKE == 2048u, "ANVIL_VOXEL_FLAG_GLASS_LIKE");
_Static_assert(ANVIL_MESH_CFG_FLAG_RAW_LIGHT_MSB == 1u, "ANVIL_MESH_CFG_FLAG_RAW_LIGHT_MSB");
_Static_assert(ANVIL_MESH_CFG_FLAG_BUCKET_FACES == 2u, "ANVIL_MESH_CFG_FLAG_BUCKET_FACES");
_Static_assert(ANVIL_MESH_CFG_FLAG_LIGHTWEIGHT_CULL == 4u, "ANVIL_MESH_CFG_FLAG_LIGHTWEIGHT_CULL");
_Static_assert(ANVIL_QUAD_EXT_UNBUCKETED == 0x800u, "ANVIL_QUAD_EXT_UNBUCKETED");
_Static_assert(ANVIL_MESH_BUCKET_COUNT == 7u, "ANVIL_MESH_BUCKET_COUNT");
_Static_assert(ANVIL_MESH_EMITTED_BUCKETED_LEN == 17u, "ANVIL_MESH_EMITTED_BUCKETED_LEN");
_Static_assert(ANVIL_QUAD_EXT_FLAT_USE_CULL_POS == 0x100u, "ANVIL_QUAD_EXT_FLAT_USE_CULL_POS");
_Static_assert(ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE == 0x200u, "ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE");
_Static_assert(ANVIL_QUAD_EXT_NO_NOMINAL_DIR == 0x400u, "ANVIL_QUAD_EXT_NO_NOMINAL_DIR");
_Static_assert(ANVIL_QUAD_EXT2_PRELIT_FLUID == 0x80000000u, "ANVIL_QUAD_EXT2_PRELIT_FLUID");

_Static_assert(sizeof(AnvilMeshQuadInput) == 88, "AnvilMeshQuadInput size");
_Static_assert(_Alignof(AnvilMeshQuadInput) == 4, "AnvilMeshQuadInput align");
_Static_assert(offsetof(AnvilMeshQuadInput, local_x) == 0, "AnvilMeshQuadInput.local_x");
_Static_assert(offsetof(AnvilMeshQuadInput, local_y) == 1, "AnvilMeshQuadInput.local_y");
_Static_assert(offsetof(AnvilMeshQuadInput, local_z) == 2, "AnvilMeshQuadInput.local_z");
_Static_assert(offsetof(AnvilMeshQuadInput, nominal_dir) == 3, "AnvilMeshQuadInput.nominal_dir");
_Static_assert(offsetof(AnvilMeshQuadInput, cull_dir) == 4, "AnvilMeshQuadInput.cull_dir");
_Static_assert(offsetof(AnvilMeshQuadInput, shade_dir) == 5, "AnvilMeshQuadInput.shade_dir");
_Static_assert(offsetof(AnvilMeshQuadInput, layer_id) == 6, "AnvilMeshQuadInput.layer_id");
_Static_assert(offsetof(AnvilMeshQuadInput, light_emission) == 7, "AnvilMeshQuadInput.light_emission");
_Static_assert(offsetof(AnvilMeshQuadInput, quad_flags) == 8, "AnvilMeshQuadInput.quad_flags");
_Static_assert(offsetof(AnvilMeshQuadInput, tint_color_argb) == 12, "AnvilMeshQuadInput.tint_color_argb");
_Static_assert(offsetof(AnvilMeshQuadInput, baked_quad_slot) == 16, "AnvilMeshQuadInput.baked_quad_slot");
_Static_assert(offsetof(AnvilMeshQuadInput, pos_x_f32_bits) == 20, "AnvilMeshQuadInput.pos_x_f32_bits");
_Static_assert(offsetof(AnvilMeshQuadInput, pos_y_f32_bits) == 24, "AnvilMeshQuadInput.pos_y_f32_bits");
_Static_assert(offsetof(AnvilMeshQuadInput, pos_z_f32_bits) == 28, "AnvilMeshQuadInput.pos_z_f32_bits");
_Static_assert(offsetof(AnvilMeshQuadInput, vert_xyz_f32_bits) == 32, "AnvilMeshQuadInput.vert_xyz_f32_bits");
_Static_assert(offsetof(AnvilMeshQuadInput, reserved0) == 80, "AnvilMeshQuadInput.reserved0");
_Static_assert(offsetof(AnvilMeshQuadInput, reserved1) == 84, "AnvilMeshQuadInput.reserved1");

_Static_assert(sizeof(AnvilMeshSectionConfig) == 56, "AnvilMeshSectionConfig size");
_Static_assert(_Alignof(AnvilMeshSectionConfig) == 4, "AnvilMeshSectionConfig align");
_Static_assert(offsetof(AnvilMeshSectionConfig, lighter_mode) == 0, "AnvilMeshSectionConfig.lighter_mode");
_Static_assert(offsetof(AnvilMeshSectionConfig, cardinal_shade_f32_bits) == 4, "AnvilMeshSectionConfig.cardinal_shade_f32_bits");
_Static_assert(offsetof(AnvilMeshSectionConfig, fault_mode) == 28, "AnvilMeshSectionConfig.fault_mode");
_Static_assert(offsetof(AnvilMeshSectionConfig, flags) == 32, "AnvilMeshSectionConfig.flags");
_Static_assert(offsetof(AnvilMeshSectionConfig, quad_count) == 36, "AnvilMeshSectionConfig.quad_count");
_Static_assert(offsetof(AnvilMeshSectionConfig, max_faces_per_layer) == 40, "AnvilMeshSectionConfig.max_faces_per_layer");
_Static_assert(offsetof(AnvilMeshSectionConfig, reserved) == 52, "AnvilMeshSectionConfig.reserved");

_Static_assert(sizeof(AnvilMeshSectionStats) == 48, "AnvilMeshSectionStats size");
_Static_assert(_Alignof(AnvilMeshSectionStats) == 8, "AnvilMeshSectionStats align");
_Static_assert(offsetof(AnvilMeshSectionStats, sections_compiled) == 0, "AnvilMeshSectionStats.sections_compiled");
_Static_assert(offsetof(AnvilMeshSectionStats, quads_input) == 8, "AnvilMeshSectionStats.quads_input");
_Static_assert(offsetof(AnvilMeshSectionStats, quads_culled) == 16, "AnvilMeshSectionStats.quads_culled");
_Static_assert(offsetof(AnvilMeshSectionStats, quads_emitted) == 24, "AnvilMeshSectionStats.quads_emitted");
_Static_assert(offsetof(AnvilMeshSectionStats, ao_quads_lit) == 32, "AnvilMeshSectionStats.ao_quads_lit");
_Static_assert(offsetof(AnvilMeshSectionStats, simd_batches_evaluated) == 40, "AnvilMeshSectionStats.simd_batches_evaluated");

static inline void verify_mesher_v4_abi(void) {
    assert(ANVIL_MESH_GRID_DIM == 20u);
    assert(ANVIL_MESH_GRID_VOLUME == 8000u);
    assert(ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE == 1u);
    assert(ANVIL_VOXEL_FLAG_SOLID_RENDER == 2u);
    assert(ANVIL_VOXEL_FLAG_COLLISION_FULL_BLOCK == 4u);
    assert(ANVIL_VOXEL_FLAG_EMISSIVE == 8u);
    assert(ANVIL_VOXEL_OPAQUE_FACE_SHIFT == 4u);
    assert(ANVIL_MESH_LIGHTER_VANILLA == 0);
    assert(ANVIL_MESH_LIGHTER_NEOFORGE_ENHANCED == 1);
    assert(ANVIL_MESH_LIGHTER_FABRIC_INDIGO == 2);
    assert(ANVIL_MESH_FAULT_NONE == 0);
    assert(ANVIL_MESH_FAULT_FLAT_FULLBRIGHT_AO == 1);
    assert(ANVIL_MESH_FAULT_CULL_ALL_FACES == 2);
    assert(ANVIL_QUAD_FLAG_USE_AO == 1u);
    assert(ANVIL_QUAD_FLAG_HAS_CULL_DIR == 2u);
    assert(ANVIL_QUAD_FLAG_PRECHECKED_VISIBLE == 4u);
    assert(ANVIL_QUAD_FLAG_SKIP_FAST_CULL == 8u);
    assert(ANVIL_MESH_CFG_FLAG_RAW_LIGHT_MSB == 1u);
    assert(ANVIL_QUAD_EXT_FLAT_USE_CULL_POS == 0x100u);
    assert(ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE == 0x200u);
    assert(ANVIL_QUAD_EXT_NO_NOMINAL_DIR == 0x400u);
    assert(ANVIL_QUAD_EXT2_PRELIT_FLUID == 0x80000000u);
    assert(anvil_mesh_compile_section_quads(NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, 0u, NULL, NULL, NULL) == ANVIL_ERR_INVALID_ARG);
}

#endif
