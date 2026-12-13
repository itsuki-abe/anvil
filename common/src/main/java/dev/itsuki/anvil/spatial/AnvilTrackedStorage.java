package dev.itsuki.anvil.spatial;

import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;

public interface AnvilTrackedStorage {
    AnvilWorldBridge anvilGetBridge();

    AnvilWorldBridge anvilEnsureBridge();

    List<Entity> anvilQueryVanillaReference(EntityTypeTest<Entity, ?> typeTest, AABB box);

    void anvilCloseBridge();
}
