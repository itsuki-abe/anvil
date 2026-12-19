package dev.itsuki.anvil.network;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.channel.ChannelHandlerContext;
import java.nio.ByteBuffer;
import javax.crypto.Cipher;
import javax.crypto.ShortBufferException;

public final class AnvilPacketCipher {
    private AnvilPacketCipher() {}

    public static boolean isFastPathEnabled() {
        return ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.NETWORK_CODEC)
            && !Boolean.getBoolean("anvil.forceJavaFallback");
    }

    public static boolean tryEncipher(Cipher cipher, ByteBuf in, ByteBuf out) throws ShortBufferException {
        int readable = in.readableBytes();
        if (readable == 0) {
            return true;
        }
        if (in.nioBufferCount() != 1 || out.isReadOnly()) {
            return false;
        }
        int outRequired = cipher.getOutputSize(readable);
        out.ensureWritable(outRequired);
        if (out.nioBufferCount() != 1) {
            return false;
        }
        int rIdx = in.readerIndex();
        int wIdx = out.writerIndex();
        ByteBuffer inNio = in.nioBuffer(rIdx, readable);
        int inStartPos = inNio.position();
        ByteBuffer outNio = out.nioBuffer(wIdx, outRequired);
        int written = cipher.update(inNio, outNio);
        int consumed = inNio.position() - inStartPos;
        in.readerIndex(rIdx + consumed);
        out.writerIndex(wIdx + written);
        return true;
    }

    public static ByteBuf tryDecipher(Cipher cipher, ChannelHandlerContext ctx, ByteBuf in) throws ShortBufferException {
        ByteBufAllocator alloc = (ctx != null) ? ctx.alloc() : in.alloc();
        int readable = in.readableBytes();
        if (readable == 0) {
            return alloc.buffer(0);
        }
        if (in.nioBufferCount() != 1) {
            return null;
        }
        int outRequired = cipher.getOutputSize(readable);
        ByteBuf out = alloc.buffer(outRequired);
        boolean success = false;
        try {
            if (out.isReadOnly() || out.nioBufferCount() != 1) {
                return null;
            }
            int rIdx = in.readerIndex();
            int wIdx = out.writerIndex();
            ByteBuffer inNio = in.nioBuffer(rIdx, readable);
            int inStartPos = inNio.position();
            ByteBuffer outNio = out.nioBuffer(wIdx, outRequired);
            int written = cipher.update(inNio, outNio);
            int consumed = inNio.position() - inStartPos;
            in.readerIndex(rIdx + consumed);
            out.writerIndex(wIdx + written);
            success = true;
            return out;
        } finally {
            if (!success) {
                out.release();
            }
        }
    }
}
