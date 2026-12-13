package dev.itsuki.anvil.spatial.v2;

import net.minecraft.world.phys.shapes.VoxelShape;

public interface AnvilCachedVoxelShape {
    VoxelShapeCacheEntry anvilGetOrBuildBaseCacheEntry();

    byte anvilGetMoveState();

    void anvilInitMovedFrom(VoxelShape source, double dx, double dy, double dz);

    void anvilMarkNestedMove();

    boolean anvilStageInto(SpatialV2Dispatcher.Scratch scratch);
}
