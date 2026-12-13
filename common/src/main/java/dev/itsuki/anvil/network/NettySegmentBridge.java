package dev.itsuki.anvil.network;

import io.netty.buffer.ByteBuf;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;

public final class NettySegmentBridge {
    private NettySegmentBridge() {}

    public static boolean isDirectSingleReadable(ByteBuf buf) {
        return buf.isDirect() && buf.nioBufferCount() == 1;
    }

    public static boolean isDirectSingleWritable(ByteBuf buf) {
        return buf.isDirect() && !buf.isReadOnly() && buf.nioBufferCount() == 1;
    }

    public static MemorySegment peekHeaderSegment(
        ByteBuf buf,
        int index,
        int peekLen,
        NetworkNative.ThreadScratch scratch
    ) {
        if (peekLen <= 0) {
            return scratch.emptySegment();
        }
        if (isDirectSingleReadable(buf)) {
            ByteBuffer bb = buf.isReadOnly() ? buf.nioBuffer(index, peekLen) : buf.internalNioBuffer(index, peekLen);
            return MemorySegment.ofBuffer(bb);
        }
        MemorySegment hdr = scratch.headerPeekSegment();
        for (int i = 0; i < peekLen; i++) {
            hdr.set(ValueLayout.JAVA_BYTE, i, buf.getByte(index + i));
        }
        return hdr;
    }

    public static MemorySegment readableSegment(
        ByteBuf buf,
        int index,
        int length,
        NetworkNative.ThreadScratch scratch
    ) {
        if (length <= 0) {
            return scratch.emptySegment();
        }
        if (isDirectSingleReadable(buf)) {
            ByteBuffer bb = buf.isReadOnly() ? buf.nioBuffer(index, length) : buf.internalNioBuffer(index, length);
            return MemorySegment.ofBuffer(bb);
        }
        MemorySegment staged = scratch.ensureInCapacity(length);
        if (buf.hasArray()) {
            MemorySegment.copy(buf.array(), buf.arrayOffset() + index, staged, ValueLayout.JAVA_BYTE, 0L, length);
        } else {
            ByteBuffer dstBb = staged.asSlice(0L, length).asByteBuffer();
            buf.getBytes(index, dstBb);
        }
        return staged;
    }

    public static MemorySegment writableDirectSegment(ByteBuf out, int writerIndex, int capacity) {
        return MemorySegment.ofBuffer(out.internalNioBuffer(writerIndex, capacity));
    }

    public static void copyScratchToByteBuf(MemorySegment srcSeg, int length, ByteBuf out) {
        if (length <= 0) {
            return;
        }
        out.ensureWritable(length);
        if (out.hasArray() && !out.isReadOnly()) {
            int wIdx = out.writerIndex();
            MemorySegment.copy(srcSeg, ValueLayout.JAVA_BYTE, 0L, out.array(), out.arrayOffset() + wIdx, length);
            out.writerIndex(wIdx + length);
        } else {
            out.writeBytes(srcSeg.asSlice(0L, length).asByteBuffer());
        }
    }
}
