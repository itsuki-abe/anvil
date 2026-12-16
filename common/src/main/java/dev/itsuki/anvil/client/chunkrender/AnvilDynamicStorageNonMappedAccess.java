package dev.itsuki.anvil.client.chunkrender;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;

public interface AnvilDynamicStorageNonMappedAccess {
    GpuBufferSlice anvil$writeRawBlocks(ByteBuffer src, int count);
}
