package dev.itsuki.anvil.mixin.worldgen.pipeline;

import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelChunkSection.class)
public interface LevelChunkSectionPipelineAccessor {
    @Accessor("nonEmptyBlockCount")
    short anvil$getNonEmptyBlockCount();

    @Accessor("nonEmptyBlockCount")
    void anvil$setNonEmptyBlockCount(short value);

    @Accessor("fluidCount")
    short anvil$getFluidCount();

    @Accessor("fluidCount")
    void anvil$setFluidCount(short value);

    @Accessor("tickingBlockCount")
    short anvil$getTickingBlockCount();

    @Accessor("tickingBlockCount")
    void anvil$setTickingBlockCount(short value);

    @Accessor("tickingFluidCount")
    short anvil$getTickingFluidCount();

    @Accessor("tickingFluidCount")
    void anvil$setTickingFluidCount(short value);
}
