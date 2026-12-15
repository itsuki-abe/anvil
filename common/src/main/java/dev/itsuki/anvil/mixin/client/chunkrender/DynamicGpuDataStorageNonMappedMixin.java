package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.itsuki.anvil.client.chunkrender.AnvilDynamicStorageNonMappedAccess;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.DynamicGpuDataStorageNonMapped;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(DynamicGpuDataStorageNonMapped.class)
public abstract class DynamicGpuDataStorageNonMappedMixin implements AnvilDynamicStorageNonMappedAccess {
    @Shadow
    @Final
    private int blockSize;

    @Shadow
    private GpuBuffer gpuBuffer;

    @Shadow
    private int nextBlock;

    @Shadow
    private int capacity;

    @Shadow
    private void resizeBuffers(int newCapacity) {
        throw new AssertionError();
    }

    @Override
    public GpuBufferSlice anvil$writeRawBlocks(ByteBuffer src, int count) {
        if (count <= 0) {
            return this.gpuBuffer.slice(0L, 0L);
        }
        if (this.nextBlock + count > this.capacity) {
            int newCapacity = Mth.smallestEncompassingPowerOfTwo(Math.max(this.capacity + 1, count));
            this.resizeBuffers(newCapacity);
        }
        int byteOffset = this.nextBlock * this.blockSize;
        int byteLength = count * this.blockSize;
        ByteBuffer srcSlice = src.slice(0, byteLength);
        GpuBufferSlice gpuSlice = this.gpuBuffer.slice(byteOffset, byteLength);
        RenderSystem.getDevice().createCommandEncoder().writeToBuffer(gpuSlice, srcSlice);
        this.nextBlock += count;
        return gpuSlice;
    }
}
