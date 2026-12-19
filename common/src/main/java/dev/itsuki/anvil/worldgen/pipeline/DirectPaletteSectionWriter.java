package dev.itsuki.anvil.worldgen.pipeline;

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
        if (states.get(x, ry, z) == state) {
            DIRECT_WRITES.increment();
            return;
        }
        section.setBlockState(x, ry, z, state, false);
        DIRECT_WRITES.increment();
    }

    public static SectionCounters populateSectionDirect(LevelChunkSection section, BlockState[] flat4096) {
        if (flat4096.length != 4096) {
            throw new IllegalArgumentException("Expected 4096 block states, got " + flat4096.length);
        }
        PalettedContainer<BlockState> states = section.getStates();
        SectionCounters counters = new SectionCounters();
        int idx = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState next = flat4096[idx++];
                    states.getAndSetUnchecked(x, y, z, next);
                    if (!next.isAir()) {
                        counters.nonEmptyBlockCount++;
                        if (next.isRandomlyTicking()) {
                            counters.tickingBlockCount++;
                        }
                        FluidState fs = next.getFluidState();
                        if (!fs.isEmpty()) {
                            counters.fluidCount++;
                            if (fs.isRandomlyTicking()) {
                                counters.tickingFluidCount++;
                            }
                        }
                    }
                }
            }
        }
        section.recalcBlockCounts();
        DIRECT_WRITES.add(4096L);
        return counters;
    }

    public static long directWritesCount() {
        return DIRECT_WRITES.sum();
    }

    private DirectPaletteSectionWriter() {}
}
