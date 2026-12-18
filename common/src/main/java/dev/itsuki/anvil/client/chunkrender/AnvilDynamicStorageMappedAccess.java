package dev.itsuki.anvil.client.chunkrender;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;

public interface AnvilDynamicStorageMappedAccess {
    GpuBufferSlice[] anvil$writeIndexedDrawGroups(
        int[][] groupDrawData,
        int[] groupDrawCounts,
        boolean[] groupReverse,
        int groupCount,
        int totalDraws
    );

    default GpuBufferSlice[] anvil$writeContiguousDrawGroups(
        ByteBuffer contiguousCommands,
        int[] groupDrawCounts,
        int groupCount,
        int totalDraws
    ) {
        return new GpuBufferSlice[0];
    }
}
