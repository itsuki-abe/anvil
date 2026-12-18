package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.itsuki.anvil.client.chunkrender.AnvilDynamicStorageMappedAccess;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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

    @Override
    public GpuBufferSlice[] anvil$writeIndexedDrawGroups(
        int[][] groupDrawData,
        int[] groupDrawCounts,
        boolean[] groupReverse,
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
        GpuBuffer currentBuffer = this.ringBuffer.currentBuffer();
        GpuBufferSlice[] slices = new GpuBufferSlice[groupCount];
        try (GpuBufferSlice.MappedView view = currentBuffer.slice(baseByteOffset, (long) totalDraws * stride).map(false, true)) {
            ByteBuffer mapped = view.data();
            int sliceByteOffset = baseByteOffset;
            if (mapped.isDirect() && stride == 20) {
                long dstAddr = MemoryUtil.memAddress(mapped);
                long dstOffset = 0L;
                boolean sameOrder = mapped.order() == ByteOrder.nativeOrder();
                for (int g = 0; g < groupCount; g++) {
                    int draws = groupDrawCounts[g];
                    int groupBytes = draws * 20;
                    slices[g] = currentBuffer.slice(sliceByteOffset, groupBytes);
                    sliceByteOffset += groupBytes;
                    int[] data = groupDrawData[g];
                    if (!groupReverse[g]) {
                        if (draws > 0) {
                            if (sameOrder) {
                                MemorySegment.copy(
                                    data,
                                    0,
                                    MemorySegment.ofAddress(dstAddr + dstOffset).reinterpret((long) groupBytes),
                                    ValueLayout.JAVA_INT,
                                    0L,
                                    draws * 5
                                );
                                dstOffset += (long) groupBytes;
                            } else {
                                int limit = draws * 5;
                                for (int i = 0; i < limit; i += 5) {
                                    MemoryUtil.memPutInt(dstAddr + dstOffset, data[i]);
                                    MemoryUtil.memPutInt(dstAddr + dstOffset + 4L, data[i + 1]);
                                    MemoryUtil.memPutInt(dstAddr + dstOffset + 8L, data[i + 2]);
                                    MemoryUtil.memPutInt(dstAddr + dstOffset + 12L, data[i + 3]);
                                    MemoryUtil.memPutInt(dstAddr + dstOffset + 16L, data[i + 4]);
                                    dstOffset += 20L;
                                }
                            }
                        }
                    } else {
                        for (int d = draws - 1; d >= 0; d--) {
                            int i = d * 5;
                            MemoryUtil.memPutInt(dstAddr + dstOffset, data[i]);
                            MemoryUtil.memPutInt(dstAddr + dstOffset + 4L, data[i + 1]);
                            MemoryUtil.memPutInt(dstAddr + dstOffset + 8L, data[i + 2]);
                            MemoryUtil.memPutInt(dstAddr + dstOffset + 12L, data[i + 3]);
                            MemoryUtil.memPutInt(dstAddr + dstOffset + 16L, data[i + 4]);
                            dstOffset += 20L;
                        }
                    }
                }
            } else {
                int dstPos = 0;
                for (int g = 0; g < groupCount; g++) {
                    int draws = groupDrawCounts[g];
                    int groupBytes = draws * stride;
                    slices[g] = currentBuffer.slice(sliceByteOffset, groupBytes);
                    sliceByteOffset += groupBytes;
                    int[] data = groupDrawData[g];
                    if (!groupReverse[g]) {
                        for (int d = 0; d < draws; d++) {
                            int i = d * 5;
                            mapped.position(dstPos);
                            mapped.putInt(data[i]);
                            mapped.putInt(data[i + 1]);
                            mapped.putInt(data[i + 2]);
                            mapped.putInt(data[i + 3]);
                            mapped.putInt(data[i + 4]);
                            dstPos += stride;
                        }
                    } else {
                        for (int d = draws - 1; d >= 0; d--) {
                            int i = d * 5;
                            mapped.position(dstPos);
                            mapped.putInt(data[i]);
                            mapped.putInt(data[i + 1]);
                            mapped.putInt(data[i + 2]);
                            mapped.putInt(data[i + 3]);
                            mapped.putInt(data[i + 4]);
                            dstPos += stride;
                        }
                    }
                }
            }
        }
        this.nextBlock += totalDraws;
        this.lastData = null;
        return slices;
    }
}
