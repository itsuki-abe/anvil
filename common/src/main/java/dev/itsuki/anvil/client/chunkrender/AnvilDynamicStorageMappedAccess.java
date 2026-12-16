package dev.itsuki.anvil.client.chunkrender;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;

public interface AnvilDynamicStorageMappedAccess {
    GpuBufferSlice[] anvil$writeIndexedDrawGroups(
        int[][] groupDrawData,
        int[] groupDrawCounts,
        boolean[] groupReverse,
        int groupCount,
        int totalDraws
    );
}
