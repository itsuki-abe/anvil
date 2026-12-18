package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.itsuki.anvil.client.chunkrender.AnvilDynamicStorageMappedAccess;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.DynamicGpuDataStorage;
import net.minecraft.client.renderer.DynamicGpuDataStorageMapped;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.util.Mth;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(DynamicGpuDataStorageMapped.class)
public abstract class DynamicGpuDataStorageMappedMixin implements AnvilDynamicStorageMappedAccess {
    @Shadow
    @Final
    private int blockSize;

    @Shadow
    private MappableRingBuffer ringBuffer;

    @Shadow
    private int nextBlock;

    @Shadow
    private int capacity;

    @Shadow
    private DynamicGpuDataStorage.DynamicGpuData lastData;

    @Shadow
    private void resizeBuffers(int newCapacity) {
        throw new AssertionError();
    }

    @Override
    public GpuBufferSlice[] anvil$writeContiguousDrawGroups(
        ByteBuffer contiguousCommands,
        int[] groupDrawCounts,
        int groupCount,
        int totalDraws
    ) {
        if (groupCount <= 0 || totalDraws <= 0) {
            return new GpuBufferSlice[0];
        }
        if (this.nextBlock + totalDraws > this.capacity) {
            int newCapacity = Mth.smallestEncompassingPowerOfTwo(Math.max(this.capacity + 1, totalDraws));
            this.resizeBuffers(newCapacity);
        }
        int stride = this.blockSize;
        int baseByteOffset = this.nextBlock * stride;
        long totalBytes = (long) totalDraws * (long) stride;
        GpuBuffer currentBuffer = this.ringBuffer.currentBuffer();
        GpuBufferSlice[] slices = new GpuBufferSlice[groupCount];
        try (GpuBufferSlice.MappedView view = currentBuffer.slice(baseByteOffset, totalBytes).map(false, true)) {
            ByteBuffer mapped = view.data();
            int sliceByteOffset = baseByteOffset;
            for (int g = 0; g < groupCount; g++) {
                int groupBytes = groupDrawCounts[g] * stride;
                slices[g] = currentBuffer.slice(sliceByteOffset, groupBytes);
                sliceByteOffset += groupBytes;
            }
            if (mapped.isDirect() && contiguousCommands.isDirect() && stride == 20) {
                MemoryUtil.memCopy(
                    MemoryUtil.memAddress(contiguousCommands),
                    MemoryUtil.memAddress(mapped),
                    totalBytes
                );
            } else {
                ByteBuffer srcSlice = contiguousCommands.slice(0, (int) totalBytes);
                mapped.position(0);
                mapped.put(srcSlice);
            }
        }
        this.nextBlock += totalDraws;
        this.lastData = null;
        return slices;
    }
}
