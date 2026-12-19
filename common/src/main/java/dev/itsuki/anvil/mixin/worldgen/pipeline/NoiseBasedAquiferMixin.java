package dev.itsuki.anvil.mixin.worldgen.pipeline;

import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.worldgen.pipeline.AquiferLayouts;
import dev.itsuki.anvil.worldgen.pipeline.AquiferNative;
import net.minecraft.world.level.levelgen.Aquifer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(Aquifer.NoiseBasedAquifer.class)
public abstract class NoiseBasedAquiferMixin {
    @Shadow
    @Final
    private int minGridX;

    @Shadow
    @Final
    private int minGridY;

    @Shadow
    @Final
    private int minGridZ;

    @Shadow
    @Final
    private int gridSizeX;

    @Shadow
    @Final
    private int gridSizeZ;

    @Shadow
    @Final
    private long[] aquiferLocationCache;

    @Unique
    public AquiferNative.Nearest4 anvil$tryFindNearest4Native(AquiferNative api, int x, int y, int z) {
        if (api == null || !AnvilConfigHolder.get().nativeAquifer()) {
            return null;
        }
        int denom = this.gridSizeX * this.gridSizeZ;
        if (denom <= 0) {
            return null;
        }
        int gridSizeY = this.aquiferLocationCache.length / denom;
        return api.findNearest4(
            this.minGridX,
            this.minGridY,
            this.minGridZ,
            this.gridSizeX,
            gridSizeY,
            this.gridSizeZ,
            this.aquiferLocationCache,
            x,
            y,
            z,
            AquiferLayouts.ANVIL_AQUIFER_FAULT_NONE
        );
    }
}
