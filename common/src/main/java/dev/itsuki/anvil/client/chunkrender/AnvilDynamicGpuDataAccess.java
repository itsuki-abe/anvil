package dev.itsuki.anvil.client.chunkrender;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;

public interface AnvilDynamicGpuDataAccess {
    GpuBufferSlice anvil$writeChunkSectionsDirect(ByteBuffer src, int count);

    GpuBufferSlice[] anvil$writeChunkSectionCommandsDirect(
        int[][] groupDrawData,
        int[] groupDrawCounts,
        boolean[] groupReverse,
        int groupCount,
        int totalDraws
    );

    default GpuBufferSlice[] anvil$writeChunkSectionCommandsContiguous(
        ByteBuffer contiguousCommands,
        int[] groupDrawCounts,
        int groupCount,
        int totalDraws
    ) {
        return new GpuBufferSlice[0];
    }
}
