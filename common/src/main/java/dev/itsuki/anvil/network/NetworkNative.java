package dev.itsuki.anvil.network;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.network.BandwidthDebugMonitor;
import net.minecraft.network.VarInt;

public final class NetworkNative {
    private static volatile SymbolLookup cachedLookup;
    private static volatile NetworkNative cachedInstance;

    private final MethodHandle deflaterCreate;
    private final MethodHandle deflaterDestroy;
    private final MethodHandle deflaterSetFaultMode;
    private final MethodHandle zlibCompress;
    private final MethodHandle zlibDecompress;
    private final MethodHandle varint21TryFrame;
    private final MethodHandle varint21Write;

    private volatile int globalFaultMode = NetworkLayouts.ANVIL_NET_FAULT_NONE;
    private volatile boolean statsEnabled;

    private final LongAdder framesDecodedAdder = new LongAdder();
    private final LongAdder framesPrependedAdder = new LongAdder();
    private final LongAdder packetsCompressedAdder = new LongAdder();
    private final LongAdder packetsDecompressedAdder = new LongAdder();
    private final LongAdder payloadBytesProcessedAdder = new LongAdder();

    private static final ThreadLocal<ThreadScratch> THREAD_SCRATCH = ThreadLocal.withInitial(ThreadScratch::new);

    public static final class ThreadScratch {
        private final Arena arena = Arena.ofAuto();
        private final MemorySegment controlBlock;
        private final MemorySegment word0Seg;
        private final MemorySegment word1Seg;
        private final MemorySegment statsSeg;
        private final MemorySegment headerPeekSeg;
        private final MemorySegment emptySeg;
        private MemorySegment inScratch = MemorySegment.NULL;
        private int inCap;
        private MemorySegment outScratch = MemorySegment.NULL;
        private int outCap;

        ThreadScratch() {
            this.controlBlock = arena.allocate(128L, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            this.word0Seg = controlBlock.asSlice(0L, 4L);
            this.word1Seg = controlBlock.asSlice(4L, 4L);
            this.statsSeg = controlBlock.asSlice(8L, NetworkLayouts.NETWORK_STATS_LAYOUT.byteSize());
            this.headerPeekSeg = controlBlock.asSlice(48L, 8L);
            this.emptySeg = controlBlock.asSlice(56L, 8L);
        }

        public MemorySegment word0Segment() {
            return word0Seg;
        }

        public MemorySegment word1Segment() {
            return word1Seg;
        }

        public int word0() {
            return word0Seg.get(ValueLayout.JAVA_INT, 0L);
        }

        public int word1() {
            return word1Seg.get(ValueLayout.JAVA_INT, 0L);
        }

        public MemorySegment zeroedStatsSegment() {
            statsSeg.fill((byte) 0);
            return statsSeg;
        }

        public MemorySegment headerPeekSegment() {
            return headerPeekSeg;
        }

        public MemorySegment emptySegment() {
            return emptySeg;
        }

        public MemorySegment ensureInCapacity(int required) {
            if (required <= inCap) {
                return inScratch;
            }
            int nextCap = Math.max(4096, Integer.highestOneBit(Math.max(1, required - 1)) << 1);
            if (nextCap < required) {
                nextCap = required;
            }
            inScratch = arena.allocate(nextCap, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            inCap = nextCap;
            return inScratch;
        }

        public MemorySegment ensureOutCapacity(int required) {
            if (required <= outCap) {
                return outScratch;
            }
            int nextCap = Math.max(4096, Integer.highestOneBit(Math.max(1, required - 1)) << 1);
            if (nextCap < required) {
                nextCap = required;
            }
            outScratch = arena.allocate(nextCap, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            outCap = nextCap;
            return outScratch;
        }
    }

    private NetworkNative(SymbolLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        NetworkLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.deflaterCreate = downcall(linker, lookup, "anvil_net_deflater_create", NetworkLayouts.FN_NET_DEFLATER_CREATE);
        this.deflaterDestroy = downcall(linker, lookup, "anvil_net_deflater_destroy", NetworkLayouts.FN_NET_DEFLATER_DESTROY);
        this.deflaterSetFaultMode = downcall(
            linker,
            lookup,
            "anvil_net_deflater_set_fault_mode",
            NetworkLayouts.FN_NET_DEFLATER_SET_FAULT_MODE
        );
        this.zlibCompress = downcall(linker, lookup, "anvil_net_zlib_compress", NetworkLayouts.FN_NET_ZLIB_COMPRESS);
        this.zlibDecompress = downcall(linker, lookup, "anvil_net_zlib_decompress", NetworkLayouts.FN_NET_ZLIB_DECOMPRESS);
        this.varint21TryFrame = downcall(
            linker,
            lookup,
            "anvil_net_varint21_try_frame",
            NetworkLayouts.FN_NET_VARINT21_TRY_FRAME
        );
        this.varint21Write = downcall(linker, lookup, "anvil_net_varint21_write", NetworkLayouts.FN_NET_VARINT21_WRITE);
    }

    public static NetworkNative bind(SymbolLookup lookup) {
        return new NetworkNative(lookup);
    }

    public static NetworkNative global() {
        SymbolLookup lookup = AnvilBootstrap.symbolLookup();
        if (lookup == null) {
            return null;
        }
        NetworkNative cur = cachedInstance;
        if (cur != null && cachedLookup == lookup) {
            return cur;
        }
        synchronized (NetworkNative.class) {
            lookup = AnvilBootstrap.symbolLookup();
            if (lookup == null) {
                return null;
            }
            if (cachedInstance == null || cachedLookup != lookup) {
                cachedInstance = new NetworkNative(lookup);
                cachedLookup = lookup;
            }
            return cachedInstance;
        }
    }

    public static ThreadScratch threadScratch() {
        return THREAD_SCRATCH.get();
    }

    public static int maxCompressedBound(int uncompressedLen) {
        int blocks = Math.max(1, (uncompressedLen + 65534) / 65535);
        return 2 + (blocks * 5) + uncompressedLen + 16;
    }

    private static MethodHandle downcall(
        Linker linker,
        SymbolLookup lookup,
        String symbol,
        FunctionDescriptor descriptor
    ) {
        MemorySegment addr = lookup.find(symbol)
            .orElseThrow(() -> new IllegalStateException("Missing native network symbol: " + symbol));
        return linker.downcallHandle(addr, descriptor);
    }

    public void setGlobalFaultMode(int faultMode) {
        if (faultMode < NetworkLayouts.ANVIL_NET_FAULT_NONE || faultMode > NetworkLayouts.ANVIL_NET_FAULT_TRUNCATE_VARINT) {
            throw new IllegalArgumentException("Invalid network fault mode: " + faultMode);
        }
        this.globalFaultMode = faultMode;
    }

    public void resetGlobalFaultMode() {
        this.globalFaultMode = NetworkLayouts.ANVIL_NET_FAULT_NONE;
    }

    public int getGlobalFaultMode() {
        return this.globalFaultMode;
    }

    public void setAccumulateStatsEnabled(boolean enabled) {
        this.statsEnabled = enabled;
    }

    public void resetAccumulatedStats() {
        framesDecodedAdder.reset();
        framesPrependedAdder.reset();
        packetsCompressedAdder.reset();
        packetsDecompressedAdder.reset();
        payloadBytesProcessedAdder.reset();
    }

    public AnvilNetworkStatsSnapshot accumulatedStats() {
        return new AnvilNetworkStatsSnapshot(
            framesDecodedAdder.sum(),
            framesPrependedAdder.sum(),
            packetsCompressedAdder.sum(),
            packetsDecompressedAdder.sum(),
            payloadBytesProcessedAdder.sum()
        );
    }

    private void foldStats(MemorySegment statsSeg) {
        long fd = statsSeg.get(ValueLayout.JAVA_LONG, 0L);
        long fp = statsSeg.get(ValueLayout.JAVA_LONG, 8L);
        long pc = statsSeg.get(ValueLayout.JAVA_LONG, 16L);
        long pd = statsSeg.get(ValueLayout.JAVA_LONG, 24L);
        long pb = statsSeg.get(ValueLayout.JAVA_LONG, 32L);
        if (fd != 0L) {
            framesDecodedAdder.add(fd);
        }
        if (fp != 0L) {
            framesPrependedAdder.add(fp);
        }
        if (pc != 0L) {
            packetsCompressedAdder.add(pc);
        }
        if (pd != 0L) {
            packetsDecompressedAdder.add(pd);
        }
        if (pb != 0L) {
            payloadBytesProcessedAdder.add(pb);
        }
    }

    public MemorySegment createDeflater(MemorySegment enginePtr, int faultMode) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment outPtr = arena.allocate(ValueLayout.ADDRESS);
            int rc = (int) deflaterCreate.invokeExact(enginePtr, faultMode, outPtr);
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new AnvilNative.AnvilNativeException("anvil_net_deflater_create", rc);
            }
            return outPtr.get(ValueLayout.ADDRESS, 0L);
        } catch (AnvilNative.AnvilNativeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void destroyDeflater(MemorySegment deflaterPtr) {
        if (deflaterPtr == null || MemorySegment.NULL.equals(deflaterPtr)) {
            return;
        }
        try {
            deflaterDestroy.invokeExact(deflaterPtr);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void setDeflaterFaultMode(MemorySegment deflaterPtr, int faultMode) {
        try {
            int rc = (int) deflaterSetFaultMode.invokeExact(deflaterPtr, faultMode);
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new AnvilNative.AnvilNativeException("anvil_net_deflater_set_fault_mode", rc);
            }
        } catch (AnvilNative.AnvilNativeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int zlibCompressRaw(
        MemorySegment deflaterPtr,
        MemorySegment srcSeg,
        int srcLen,
        MemorySegment dstSeg,
        int dstCap,
        ThreadScratch scratch
    ) {
        return zlibCompressRaw(deflaterPtr, srcSeg, srcLen, dstSeg, dstCap, scratch, this.statsEnabled);
    }

    public int zlibCompressRaw(
        MemorySegment deflaterPtr,
        MemorySegment srcSeg,
        int srcLen,
        MemorySegment dstSeg,
        int dstCap,
        ThreadScratch scratch,
        boolean recordStats
    ) {
        MemorySegment statsArg = recordStats ? scratch.zeroedStatsSegment() : MemorySegment.NULL;
        try {
            int rc = (int) zlibCompress.invokeExact(
                deflaterPtr,
                srcSeg,
                srcLen,
                dstSeg,
                dstCap,
                scratch.word0Segment(),
                statsArg
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new AnvilNative.AnvilNativeException("anvil_net_zlib_compress", rc);
            }
            if (recordStats) {
                foldStats(statsArg);
            }
            return scratch.word0();
        } catch (AnvilNative.AnvilNativeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int zlibDecompressRaw(
        MemorySegment srcSeg,
        int srcLen,
        MemorySegment dstSeg,
        int expectedUncompressedLen,
        int faultMode,
        ThreadScratch scratch
    ) {
        boolean recordStats = this.statsEnabled;
        MemorySegment statsArg = recordStats ? scratch.zeroedStatsSegment() : MemorySegment.NULL;
        try {
            int rc = (int) zlibDecompress.invokeExact(
                srcSeg,
                srcLen,
                dstSeg,
                expectedUncompressedLen,
                faultMode,
                statsArg
            );
            if (rc == AnvilLayouts.ANVIL_OK && recordStats) {
                foldStats(statsArg);
            }
            return rc;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void prependVarint21Frame(ByteBuf msg, ByteBuf out) {
        int bodyLength = msg.readableBytes();
        int headerLength = VarInt.getByteSize(bodyLength);
        if (headerLength > NetworkLayouts.ANVIL_NET_MAX_VARINT21_BYTES || bodyLength < 0) {
            throw new EncoderException("Packet too large: size " + bodyLength + " is over 8");
        }

        ThreadScratch scratch = THREAD_SCRATCH.get();
        boolean recordStats = this.statsEnabled;
        MemorySegment statsArg = recordStats ? scratch.zeroedStatsSegment() : MemorySegment.NULL;

        out.ensureWritable(headerLength + bodyLength);
        if (NettySegmentBridge.isDirectSingleWritable(out)) {
            int wIdx = out.writerIndex();
            MemorySegment dstSeg = NettySegmentBridge.writableDirectSegment(out, wIdx, headerLength);
            int rc = invokeVarint21Write(bodyLength, dstSeg, headerLength, scratch.word0Segment(), statsArg);
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new EncoderException("Packet too large: size " + bodyLength + " is over 8");
            }
            int written = scratch.word0();
            out.writerIndex(wIdx + written);
        } else {
            MemorySegment hdrScratch = scratch.headerPeekSegment();
            int rc = invokeVarint21Write(bodyLength, hdrScratch, 8, scratch.word0Segment(), statsArg);
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new EncoderException("Packet too large: size " + bodyLength + " is over 8");
            }
            int written = scratch.word0();
            for (int i = 0; i < written; i++) {
                out.writeByte(hdrScratch.get(ValueLayout.JAVA_BYTE, i) & 0xFF);
            }
        }

        if (recordStats) {
            foldStats(statsArg);
        }
        out.writeBytes(msg, msg.readerIndex(), bodyLength);
    }

    private int invokeVarint21Write(
        int value,
        MemorySegment dstSeg,
        int dstCap,
        MemorySegment outWrittenSeg,
        MemorySegment statsArg
    ) {
        try {
            return (int) varint21Write.invokeExact(value, dstSeg, dstCap, outWrittenSeg, statsArg);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void tryDecodeVarint21Frame(ByteBuf in, BandwidthDebugMonitor monitor, List<Object> out) {
        int readable = in.readableBytes();
        if (readable <= 0) {
            return;
        }
        ThreadScratch scratch = THREAD_SCRATCH.get();
        int peekLen = Math.min(readable, NetworkLayouts.ANVIL_NET_MAX_VARINT21_BYTES);
        MemorySegment peekSeg = NettySegmentBridge.peekHeaderSegment(in, in.readerIndex(), peekLen, scratch);

        boolean recordStats = this.statsEnabled;
        MemorySegment statsArg = recordStats ? scratch.zeroedStatsSegment() : MemorySegment.NULL;
        int rc;
        try {
            rc = (int) varint21TryFrame.invokeExact(
                peekSeg,
                readable,
                this.globalFaultMode,
                scratch.word0Segment(),
                scratch.word1Segment(),
                statsArg
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }

        if (rc == NetworkLayouts.ANVIL_NET_FRAME_INCOMPLETE) {
            return;
        }
        if (rc == NetworkLayouts.ANVIL_NET_ERR_VARINT_TOO_WIDE) {
            in.skipBytes(Math.min(readable, Math.max(0, scratch.word0())));
            throw new CorruptedFrameException("length wider than 21-bit");
        }
        if (rc == NetworkLayouts.ANVIL_NET_ERR_ZERO_FRAME) {
            in.skipBytes(Math.min(readable, Math.max(0, scratch.word0())));
            throw new CorruptedFrameException("Frame length cannot be zero");
        }
        if (rc != AnvilLayouts.ANVIL_OK) {
            throw new CorruptedFrameException("Corrupted VarInt21 frame (rc=" + rc + ")");
        }

        if (recordStats) {
            foldStats(statsArg);
        }

        int headerBytes = scratch.word0();
        int payloadLen = scratch.word1();
        in.skipBytes(headerBytes);
        if (monitor != null) {
            monitor.onReceive(payloadLen + VarInt.getByteSize(payloadLen));
        }
        out.add(in.readBytes(payloadLen));
    }

    public boolean decodeCompressedPacket(
        ChannelHandlerContext ctx,
        ByteBuf in,
        int threshold,
        boolean validateDecompressed,
        List<Object> out
    ) {
        int savedReaderIndex = in.readerIndex();
        int uncompressedLength = VarInt.read(in);
        if (uncompressedLength == 0) {
            out.add(in.readBytes(in.readableBytes()));
            return true;
        }

        if (validateDecompressed) {
            if (uncompressedLength < threshold) {
                throw new DecoderException(
                    "Badly compressed packet - size of " + uncompressedLength + " is below server threshold of " + threshold
                );
            }
            if (uncompressedLength > NetworkLayouts.ANVIL_NET_MAX_UNCOMPRESSED_LEN) {
                throw new DecoderException(
                    "Badly compressed packet - size of " + uncompressedLength + " is larger than protocol maximum of 8388608"
                );
            }
        } else {
            if (uncompressedLength < 0) {
                throw new DecoderException("Badly compressed packet - negative size " + uncompressedLength);
            }
            if (uncompressedLength > NetworkLayouts.ANVIL_NET_MAX_UNCOMPRESSED_LEN) {
                in.readerIndex(savedReaderIndex);
                return false;
            }
        }

        int compressedLen = in.readableBytes();
        ThreadScratch scratch = THREAD_SCRATCH.get();
        ByteBuf output = (ctx != null ? ctx.alloc() : in.alloc()).directBuffer(uncompressedLength);
        try {
            MemorySegment srcSeg = NettySegmentBridge.readableSegment(in, in.readerIndex(), compressedLen, scratch);
            in.skipBytes(compressedLen);

            int rc;
            if (NettySegmentBridge.isDirectSingleWritable(output)) {
                int wIdx = output.writerIndex();
                MemorySegment dstSeg = NettySegmentBridge.writableDirectSegment(output, wIdx, uncompressedLength);
                rc = zlibDecompressRaw(srcSeg, compressedLen, dstSeg, uncompressedLength, this.globalFaultMode, scratch);
                if (rc != AnvilLayouts.ANVIL_OK) {
                    throw new DecoderException(
                        "Badly compressed packet - native zlib decode failed (rc=" + rc + ", declared=" + uncompressedLength + ")"
                    );
                }
                output.writerIndex(wIdx + uncompressedLength);
            } else {
                MemorySegment dstScratch = scratch.ensureOutCapacity(uncompressedLength);
                rc = zlibDecompressRaw(srcSeg, compressedLen, dstScratch, uncompressedLength, this.globalFaultMode, scratch);
                if (rc != AnvilLayouts.ANVIL_OK) {
                    throw new DecoderException(
                        "Badly compressed packet - native zlib decode failed (rc=" + rc + ", declared=" + uncompressedLength + ")"
                    );
                }
                NettySegmentBridge.copyScratchToByteBuf(dstScratch, uncompressedLength, output);
            }

            out.add(output);
            return true;
        } catch (Throwable t) {
            output.release();
            if (t instanceof RuntimeException re) {
                throw re;
            }
            if (t instanceof Error err) {
                throw err;
            }
            throw new DecoderException(t);
        }
    }
}
