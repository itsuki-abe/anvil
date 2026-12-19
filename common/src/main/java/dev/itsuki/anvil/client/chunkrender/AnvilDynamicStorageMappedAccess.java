package dev.itsuki.anvil.client.chunkrender;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;

public interface AnvilDynamicStorageMappedAccess {
    GpuBufferSlice[] anvil$writeContiguousDrawGroups(
        ByteBuffer contiguousCommands,
        int[] groupDrawCounts,
        int groupCount,
        int totalDraws
    );
}
