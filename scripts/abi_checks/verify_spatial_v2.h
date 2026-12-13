#ifndef ANVIL_VERIFY_SPATIAL_V2_ABI_H
#define ANVIL_VERIFY_SPATIAL_V2_ABI_H

static inline void verify_spatial_v2_abi(void) {
    assert(sizeof(AnvilVec3) == 24);
    assert(offsetof(AnvilVec3, x) == 0);
    assert(offsetof(AnvilVec3, y) == 8);
    assert(offsetof(AnvilVec3, z) == 16);

    assert(sizeof(AnvilVoxelSoaView) == 56);
    assert(offsetof(AnvilVoxelSoaView, min_x) == 0);
    assert(offsetof(AnvilVoxelSoaView, min_y) == 8);
    assert(offsetof(AnvilVoxelSoaView, min_z) == 16);
    assert(offsetof(AnvilVoxelSoaView, max_x) == 24);
    assert(offsetof(AnvilVoxelSoaView, max_y) == 32);
    assert(offsetof(AnvilVoxelSoaView, max_z) == 40);
    assert(offsetof(AnvilVoxelSoaView, box_count) == 48);
    assert(offsetof(AnvilVoxelSoaView, capacity) == 52);

    assert(sizeof(AnvilShapeCmd) == 48);
    assert(offsetof(AnvilShapeCmd, multi_soa) == 0);
    assert(offsetof(AnvilShapeCmd, offset_x) == 8);
    assert(offsetof(AnvilShapeCmd, offset_y) == 16);
    assert(offsetof(AnvilShapeCmd, offset_z) == 24);
    assert(offsetof(AnvilShapeCmd, kind) == 32);
    assert(offsetof(AnvilShapeCmd, start_index) == 36);
    assert(offsetof(AnvilShapeCmd, count) == 40);
    assert(offsetof(AnvilShapeCmd, flags) == 44);

    assert(sizeof(AnvilCollideBatch) == 24);
    assert(offsetof(AnvilCollideBatch, single_soa) == 0);
    assert(offsetof(AnvilCollideBatch, cmds) == 8);
    assert(offsetof(AnvilCollideBatch, cmd_count) == 16);
    assert(offsetof(AnvilCollideBatch, fault_mode) == 20);

    assert(sizeof(AnvilSpatialV2Stats) == 48);
    assert(offsetof(AnvilSpatialV2Stats, movements_evaluated) == 0);
    assert(offsetof(AnvilSpatialV2Stats, axis_sweeps_evaluated) == 8);
    assert(offsetof(AnvilSpatialV2Stats, shapes_visited) == 16);
    assert(offsetof(AnvilSpatialV2Stats, boxes_tested) == 24);
    assert(offsetof(AnvilSpatialV2Stats, simd_vectors_evaluated) == 32);
    assert(offsetof(AnvilSpatialV2Stats, active_simd_level) == 40);

    uint32_t hw = anvil_spatial_v2_hardware_simd_level();
    assert(hw <= ANVIL_SIMD_NEON);
    assert(anvil_spatial_v2_simd_level() == hw);
    assert(anvil_spatial_v2_set_simd_override(ANVIL_SIMD_OVERRIDE_FORCE_BASELINE) == ANVIL_OK);
    assert(anvil_spatial_v2_set_simd_override(ANVIL_SIMD_OVERRIDE_AUTO) == ANVIL_OK);
    assert(anvil_spatial_v2_simd_level() == hw);
}

#endif
