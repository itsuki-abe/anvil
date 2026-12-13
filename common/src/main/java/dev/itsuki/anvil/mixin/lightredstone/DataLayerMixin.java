package dev.itsuki.anvil.mixin.lightredstone;

import dev.itsuki.anvil.lightredstone.AnvilDataLayerAccess;
import net.minecraft.world.level.chunk.DataLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(DataLayer.class)
public abstract class DataLayerMixin implements AnvilDataLayerAccess {
    @Shadow
    protected byte[] data;

    @Shadow
    private int defaultValue;

    @Override
    public byte[] anvilGetRawData() {
        return this.data;
    }

    @Override
    public int anvilGetDefaultValue() {
        return this.defaultValue;
    }
}
