package dev.itsuki.anvil.mixin;

import dev.itsuki.anvil.spatial.AnvilSectionGetterAccess;
import dev.itsuki.anvil.spatial.AnvilTrackedStorage;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.LevelEntityGetterAdapter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(LevelEntityGetterAdapter.class)
public abstract class LevelEntityGetterAdapterMixin<T extends EntityAccess> implements AnvilSectionGetterAccess {
    @Shadow
    @Final
    private EntitySectionStorage<T> sectionStorage;

    @Override
    public AnvilTrackedStorage anvilGetTrackedStorage() {
        return (this.sectionStorage instanceof AnvilTrackedStorage tracked) ? tracked : null;
    }
}
