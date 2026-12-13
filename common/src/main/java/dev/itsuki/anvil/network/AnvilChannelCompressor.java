package dev.itsuki.anvil.network;

import io.netty.buffer.ByteBuf;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Cleaner;
import net.minecraft.network.VarInt;

public final class AnvilChannelCompressor implements AutoCloseable {
    private static final Cleaner CLEANER = Cleaner.create();

    private static final class NativeDeflaterState implements Runnable {
        final Object lock = new Object();
        NetworkNative boundApi;
        long boundEngineAddress;
        long handle;
        int appliedFaultMode;

        long ensureHandleLocked(NetworkNative api, long engineAddress, int desiredFaultMode) {
            if (handle != 0L && (boundApi != api || boundEngineAddress != engineAddress)) {
                releaseLocked();
            }
            if (handle == 0L) {
                MemorySegment created = api.createDeflater(MemorySegment.ofAddress(engineAddress), desiredFaultMode);
                handle = created.address();
                boundApi = api;
                boundEngineAddress = engineAddress;
                appliedFaultMode = desiredFaultMode;
            } else if (appliedFaultMode != desiredFaultMode) {
                api.setDeflaterFaultMode(MemorySegment.ofAddress(handle), desiredFaultMode);
                appliedFaultMode = desiredFaultMode;
            }
            return handle;
        }

        void releaseLocked() {
            if (handle != 0L) {
                long h = handle;
                NetworkNative a = boundApi;
                handle = 0L;
                boundApi = null;
                boundEngineAddress = 0L;
                appliedFaultMode = NetworkLayouts.ANVIL_NET_FAULT_NONE;
                if (a != null) {
                    a.destroyDeflater(MemorySegment.ofAddress(h));
                }
            }
        }

        @Override
        public void run() {
            synchronized (lock) {
                releaseLocked();
            }
        }
    }

    private final NativeDeflaterState state;
    private final Cleaner.Cleanable cleanable;

    public AnvilChannelCompressor() {
        this.state = new NativeDeflaterState();
        this.cleanable = CLEANER.register(this, state);
    }

    public boolean encode(
        NetworkNative api,
        long engineAddress,
        ByteBuf uncompressed,
        int threshold,
        ByteBuf out
    ) {
        if (api == null || engineAddress == 0L) {
            return false;
        }

        int uncompressedLength = uncompressed.readableBytes();
        if (uncompressedLength > NetworkLayouts.ANVIL_NET_MAX_UNCOMPRESSED_LEN) {
            throw new IllegalArgumentException(
                "Packet too big (is " + uncompressedLength + ", should be less than 8388608)"
            );
        }

        if (uncompressedLength < threshold) {
            out.ensureWritable(1 + uncompressedLength);
            out.writeByte(0);
            out.writeBytes(uncompressed);
            return true;
        }

        NetworkNative.ThreadScratch scratch = NetworkNative.threadScratch();
        int desiredFault = api.getGlobalFaultMode();
        int varintBytes = VarInt.getByteSize(uncompressedLength);
        int maxCompressed = NetworkNative.maxCompressedBound(uncompressedLength);
        int totalCap = varintBytes + maxCompressed;

        synchronized (state.lock) {
            long handle = state.ensureHandleLocked(api, engineAddress, desiredFault);
            MemorySegment deflaterPtr = MemorySegment.ofAddress(handle);
            MemorySegment srcSeg = NettySegmentBridge.readableSegment(
                uncompressed,
                uncompressed.readerIndex(),
                uncompressedLength,
                scratch
            );

            out.ensureWritable(totalCap);
            if (NettySegmentBridge.isDirectSingleWritable(out)) {
                int wIdx = out.writerIndex();
                MemorySegment dstTotal = NettySegmentBridge.writableDirectSegment(out, wIdx, totalCap);
                int hdrWritten = writeUnsignedVarInt(dstTotal, uncompressedLength);
                int compWritten = api.zlibCompressRaw(
                    deflaterPtr,
                    srcSeg,
                    uncompressedLength,
                    dstTotal.asSlice(hdrWritten, maxCompressed),
                    maxCompressed,
                    scratch
                );
                uncompressed.skipBytes(uncompressedLength);
                out.writerIndex(wIdx + hdrWritten + compWritten);
            } else {
                VarInt.write(out, uncompressedLength);
                MemorySegment dstScratch = scratch.ensureOutCapacity(maxCompressed);
                int compWritten = api.zlibCompressRaw(
                    deflaterPtr,
                    srcSeg,
                    uncompressedLength,
                    dstScratch,
                    maxCompressed,
                    scratch
                );
                uncompressed.skipBytes(uncompressedLength);
                NettySegmentBridge.copyScratchToByteBuf(dstScratch, compWritten, out);
            }
        }
        return true;
    }

    private static int writeUnsignedVarInt(MemorySegment dst, int value) {
        int v = value;
        int pos = 0;
        while ((v & ~0x7F) != 0) {
            dst.set(ValueLayout.JAVA_BYTE, pos++, (byte) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        dst.set(ValueLayout.JAVA_BYTE, pos++, (byte) v);
        return pos;
    }

    public void releaseChannelResources() {
        state.run();
    }

    @Override
    public void close() {
        cleanable.clean();
    }
}
