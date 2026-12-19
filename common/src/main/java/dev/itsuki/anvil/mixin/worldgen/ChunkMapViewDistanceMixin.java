package dev.itsuki.anvil.mixin.worldgen;

import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

@Mixin(ChunkMap.class)
public abstract class ChunkMapViewDistanceMixin {
    @ModifyConstant(method = "setServerViewDistance", constant = @Constant(intValue = 32))
    private int anvil$expandServerViewDistanceMax(int originalMax) {
        return Math.max(originalMax, 64);
    }
}
