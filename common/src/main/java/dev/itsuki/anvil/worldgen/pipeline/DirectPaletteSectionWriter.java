package dev.itsuki.anvil.worldgen.pipeline;

import dev.itsuki.anvil.mixin.worldgen.pipeline.LevelChunkSectionPipelineAccessor;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.FluidState;

public final class DirectPaletteSectionWriter {
    public static final class SectionCounters {
        public int nonEmptyBlockCount;
        public int fluidCount;
        public int tickingBlockCount;
        public int tickingFluidCount;

        public void applyUpdate(BlockState previous, BlockState next) {
            if (previous == next) {
                return;
            }
            if (!previous.isAir()) {
                nonEmptyBlockCount--;
                if (previous.isRandomlyTicking()) {
                    tickingBlockCount--;
                }
                FluidState prevFluid = previous.getFluidState();
                if (!prevFluid.isEmpty()) {
                    fluidCount--;
                    if (prevFluid.isRandomlyTicking()) {
                        tickingFluidCount--;
                    }
                }
            }
            if (!next.isAir()) {
                nonEmptyBlockCount++;
                if (next.isRandomlyTicking()) {
                    tickingBlockCount++;
                }
                FluidState nextFluid = next.getFluidState();
                if (!nextFluid.isEmpty()) {
                    fluidCount++;
                    if (nextFluid.isRandomlyTicking()) {
                        tickingFluidCount++;
                    }
                }
            }
        }
    }

    private static final LongAdder DIRECT_WRITES = new LongAdder();

    public static void setBlockFromChunkTerrain(ChunkAccess chunk, int x, int y, int z, BlockState state) {
        LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
        int ry = SectionPos.sectionRelative(y);
        PalettedContainer<BlockState> states = section.getStates();
        BlockState previous = states.getAndSetUnchecked(x, ry, z, state);
        if (previous == state) {
            DIRECT_WRITES.increment();
            return;
        }
        LevelChunkSectionPipelineAccessor acc = (LevelChunkSectionPipelineAccessor) section;
        if (!previous.isAir()) {
            acc.anvil$setNonEmptyBlockCount((short) (acc.anvil$getNonEmptyBlockCount() - 1));
            if (previous.isRandomlyTicking()) {
                acc.anvil$setTickingBlockCount((short) (acc.anvil$getTickingBlockCount() - 1));
            }
            FluidState prevFluid = previous.getFluidState();
            if (!prevFluid.isEmpty()) {
                acc.anvil$setFluidCount((short) (acc.anvil$getFluidCount() - 1));
                if (prevFluid.isRandomlyTicking()) {
                    acc.anvil$setTickingFluidCount((short) (acc.anvil$getTickingFluidCount() - 1));
                }
            }
        }
        if (!state.isAir()) {
            acc.anvil$setNonEmptyBlockCount((short) (acc.anvil$getNonEmptyBlockCount() + 1));
            if (state.isRandomlyTicking()) {
                acc.anvil$setTickingBlockCount((short) (acc.anvil$getTickingBlockCount() + 1));
            }
            FluidState nextFluid = state.getFluidState();
            if (!nextFluid.isEmpty()) {
                acc.anvil$setFluidCount((short) (acc.anvil$getFluidCount() + 1));
                if (nextFluid.isRandomlyTicking()) {
                    acc.anvil$setTickingFluidCount((short) (acc.anvil$getTickingFluidCount() + 1));
                }
            }
        }
        DIRECT_WRITES.increment();
    }

    public static long directWritesCount() {
        return DIRECT_WRITES.sum();
    }

    private DirectPaletteSectionWriter() {}
}
