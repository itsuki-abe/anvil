package dev.itsuki.anvil.mixin.lightredstone;

import dev.itsuki.anvil.lightredstone.AnvilSkyLightSectionStorageAccess;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(SkyLightSectionStorage.class)
public abstract class SkyLightSectionStorageMixin implements AnvilSkyLightSectionStorageAccess {
    @Shadow
    protected abstract boolean hasLightDataAtOrBelow(int sectionY);

    @Shadow
    protected abstract int getTopSectionY(long zeroNode);

    @Shadow
    protected abstract int getBottomSectionY();

    @Override
    public boolean anvilHasLightDataAtOrBelow(int sectionY) {
        return this.hasLightDataAtOrBelow(sectionY);
    }

    @Override
    public int anvilGetTopSectionY(long zeroNode) {
        return this.getTopSectionY(zeroNode);
    }

    @Override
    public int anvilGetBottomSectionY() {
        return this.getBottomSectionY();
    }
}
