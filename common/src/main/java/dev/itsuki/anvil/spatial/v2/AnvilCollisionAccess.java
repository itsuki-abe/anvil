package dev.itsuki.anvil.spatial.v2;

import java.util.List;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

public interface AnvilCollisionAccess {
    Vec3 anvilCollideWithShapes(Vec3 movement, AABB entityBox, List<VoxelShape> shapes);
}
