package dev.itsuki.anvil.mixin.worldgen.pipeline;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.worldgen.pipeline.DirectPaletteSectionWriter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.ChunkTerrainBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkTerrainBuilder.class)
public abstract class ChunkTerrainBuilderMixin {
    @Inject(
        method = "setBlock(Lnet/minecraft/world/level/chunk/ChunkAccess;IIILnet/minecraft/world/level/block/state/BlockState;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void anvil$setBlockDirect(
        ChunkAccess chunk,
        int x,
        int y,
        int z,
        BlockState state,
        CallbackInfo ci
    ) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.WORLDGEN_IO) || !AnvilConfigHolder.get().directPaletteWorldgen()) {
            return;
        }
        DirectPaletteSectionWriter.setBlockFromChunkTerrain(chunk, x, y, z, state);
        ci.cancel();
    }
}
