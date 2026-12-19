package dev.itsuki.anvil.network;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import io.netty.buffer.AbstractByteBufAllocator;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.handler.codec.MessageToMessageDecoder;
import java.nio.ByteBuffer;
import java.security.AlgorithmParameters;
import java.security.Key;
import java.security.SecureRandom;
import java.security.spec.AlgorithmParameterSpec;
import javax.crypto.Cipher;
import javax.crypto.CipherSpi;
import javax.crypto.ShortBufferException;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import net.minecraft.network.CipherBase;
import net.minecraft.network.CipherDecoder;
import net.minecraft.network.CipherEncoder;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import io.netty.handler.codec.MessageToByteEncoder;
import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.network.BandwidthDebugMonitor;
import net.minecraft.network.CompressionDecoder;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.Varint21FrameDecoder;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.util.debugchart.LocalSampleLogger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NetworkCodecFfmTest {
    private static final class NativePrependerHandler extends MessageToByteEncoder<ByteBuf> {
        private final NetworkNative api;

        NativePrependerHandler(NetworkNative api) {
            this.api = api;
        }

        @Override
        protected void encode(ChannelHandlerContext ctx, ByteBuf msg, ByteBuf out) {
            api.prependVarint21Frame(msg, out);
        }
    }

    private static final class NativeFrameDecoderHandler extends ByteToMessageDecoder {
        private final NetworkNative api;
        private final BandwidthDebugMonitor monitor;

        NativeFrameDecoderHandler(NetworkNative api, BandwidthDebugMonitor monitor) {
            this.api = api;
            this.monitor = monitor;
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
            api.tryDecodeVarint21Frame(in, monitor, out);
        }
    }

    private static final class NativeCompressEncoderHandler extends MessageToByteEncoder<ByteBuf> {
        private final NetworkNative api;
        private final long engineAddr;
        private final int threshold;
        private final AnvilChannelCompressor compressor = new AnvilChannelCompressor();

        NativeCompressEncoderHandler(NetworkNative api, long engineAddr, int threshold) {
            this.api = api;
            this.engineAddr = engineAddr;
            this.threshold = threshold;
        }

        @Override
        protected void encode(ChannelHandlerContext ctx, ByteBuf msg, ByteBuf out) {
            compressor.encode(api, engineAddr, msg, threshold, out);
        }

        @Override
        public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
            compressor.close();
            super.handlerRemoved(ctx);
        }
    }

    private static final class NativeCompressDecoderHandler extends ByteToMessageDecoder {
        private final NetworkNative api;
        private final int threshold;
        private final boolean validate;

        NativeCompressDecoderHandler(NetworkNative api, int threshold, boolean validate) {
            this.api = api;
            this.threshold = threshold;
            this.validate = validate;
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
            api.decodeCompressedPacket(ctx, in, threshold, validate, out);
        }
    }

    @Test
    void crossCompatibilityVarintBoundariesFragmentationFaultsAndMultiThreadedChannels(@TempDir Path tempDir) throws Exception {
        NetworkLayouts.verifyLayouts();
        NativeLoadResult loaded = NativeLoader.load(tempDir, NetworkCodecFfmTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        AnvilNative coreNative = AnvilNative.bind(loaded.lookup());
        NetworkNative netApi = NetworkNative.bind(loaded.lookup());
        MemorySegment engine = coreNative.createEngine(0L);
        long baselineBytes = coreNative.allocatedBytes(engine);

        try {
            netApi.resetGlobalFaultMode();
            netApi.resetAccumulatedStats();
            netApi.setAccumulateStatsEnabled(true);

            int[] sizes = {0, 1, 64, 127, 128, 255, 256, 300, 1024, 16383, 16384, 65536};
            for (int sz : sizes) {
                byte[] payload = makePayload(sz, 0x2604 + sz);
                if (sz > 0) {
                    assertArrayEquals(payload, roundtripZigToVanilla(netApi, engine.address(), payload, 256));
                    assertArrayEquals(payload, roundtripVanillaToZig(netApi, payload, 256));
                    assertArrayEquals(payload, roundtripZigToZig(netApi, engine.address(), payload, 256, false));
                    assertArrayEquals(payload, roundtripZigToZig(netApi, engine.address(), payload, 256, true));
                }
            }

            verifyVarint21BoundariesAndBandwidthMonitor(netApi);
            verifyOneByteFragmentedReassembly(netApi, engine.address());
            verifyProtocolExceptionParity(netApi, engine.address());
            verifyFaultControlsAndCleanReset(netApi, engine.address());
            verifyDerivedReadOnlyAndOffsetBuffers(netApi, engine.address());
            verifyEngineDestroyedBeforeCompressorCloseUafSafety(coreNative, netApi);
            verifyMultiThreadedChannels(netApi, engine.address());
            verifyDynamicHuffmanWireSizeParity(netApi, engine.address());
            verifyZeroCopyAesCfb8CipherAndFullEncryptedPipeline(netApi, engine.address());

            AnvilNetworkStatsSnapshot snap = netApi.accumulatedStats();
            assertTrue(snap.framesDecoded() > 0L);
            assertTrue(snap.framesPrepended() > 0L);
            assertTrue(snap.packetsCompressed() > 0L);
            assertTrue(snap.packetsDecompressed() > 0L);
            assertTrue(snap.payloadBytesProcessed() > 0L);
            netApi.setAccumulateStatsEnabled(false);

            assertEquals(baselineBytes, coreNative.allocatedBytes(engine));
        } finally {
            netApi.resetGlobalFaultMode();
            netApi.setAccumulateStatsEnabled(false);
            coreNative.destroyEngine(engine);
        }
    }

    private static byte[] makePayload(int size, long seed) {
        byte[] out = new byte[size];
        Random rng = new Random(seed);
        for (int i = 0; i < size; i++) {
            out[i] = (byte) switch (i % 10) {
                case 0, 1, 2 -> (i / 10) & 0x7F;
                case 3, 4, 5 -> "minecraft:entity".charAt(i % 16);
                default -> rng.nextInt(256);
            };
        }
        return out;
    }

    private static byte[] roundtripZigToVanilla(NetworkNative api, long engineAddr, byte[] payload, int threshold) {
        EmbeddedChannel outbound = new EmbeddedChannel(
            new NativePrependerHandler(api),
            new NativeCompressEncoderHandler(api, engineAddr, threshold)
        );
        EmbeddedChannel inbound = new EmbeddedChannel(
            new Varint21FrameDecoder(null),
            new CompressionDecoder(threshold, true)
        );
        try {
            ByteBuf src = Unpooled.directBuffer(payload.length);
            src.writeBytes(payload);
            assertTrue(outbound.writeOutbound(src));
            ByteBuf wire = outbound.readOutbound();
            assertTrue(inbound.writeInbound(wire));
            ByteBuf decoded = inbound.readInbound();
            byte[] actual = new byte[decoded.readableBytes()];
            decoded.readBytes(actual);
            decoded.release();
            return actual;
        } finally {
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }

    private static byte[] roundtripVanillaToZig(NetworkNative api, byte[] payload, int threshold) {
        EmbeddedChannel outbound = new EmbeddedChannel(
            new Varint21LengthFieldPrepender(),
            new CompressionEncoder(threshold)
        );
        EmbeddedChannel inbound = new EmbeddedChannel(
            new NativeFrameDecoderHandler(api, null),
            new NativeCompressDecoderHandler(api, threshold, true)
        );
        try {
            ByteBuf src = Unpooled.directBuffer(payload.length);
            src.writeBytes(payload);
            assertTrue(outbound.writeOutbound(src));
            ByteBuf wire = outbound.readOutbound();
            assertTrue(inbound.writeInbound(wire));
            ByteBuf decoded = inbound.readInbound();
            byte[] actual = new byte[decoded.readableBytes()];
            decoded.readBytes(actual);
            decoded.release();
            return actual;
        } finally {
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }

    private static byte[] roundtripZigToZig(
        NetworkNative api,
        long engineAddr,
        byte[] payload,
        int threshold,
        boolean compositeHeapInput
    ) {
        EmbeddedChannel outbound = new EmbeddedChannel(
            new NativePrependerHandler(api),
            new NativeCompressEncoderHandler(api, engineAddr, threshold)
        );
        EmbeddedChannel inbound = new EmbeddedChannel(
            new NativeFrameDecoderHandler(api, null),
            new NativeCompressDecoderHandler(api, threshold, true)
        );
        try {
            ByteBuf src;
            if (compositeHeapInput && payload.length >= 4) {
                int split = payload.length / 2;
                CompositeByteBuf comp = Unpooled.compositeBuffer();
                comp.addComponent(true, Unpooled.wrappedBuffer(payload, 0, split));
                comp.addComponent(true, Unpooled.wrappedBuffer(payload, split, payload.length - split));
                src = comp;
            } else {
                src = Unpooled.directBuffer(payload.length);
                src.writeBytes(payload);
            }
            assertTrue(outbound.writeOutbound(src));
            ByteBuf wire = outbound.readOutbound();
            assertTrue(inbound.writeInbound(wire));
            ByteBuf decoded = inbound.readInbound();
            byte[] actual = new byte[decoded.readableBytes()];
            decoded.readBytes(actual);
            decoded.release();
            return actual;
        } finally {
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }

    private static void verifyVarint21BoundariesAndBandwidthMonitor(NetworkNative api) {
        AtomicLong vanillaMonitorSum = new AtomicLong();
        AtomicLong nativeMonitorSum = new AtomicLong();

        LocalSampleLogger vanillaLogger = new LocalSampleLogger(1) {
            @Override
            public void logSample(long sample) {
                vanillaMonitorSum.addAndGet(sample);
            }
        };
        LocalSampleLogger nativeLogger = new LocalSampleLogger(1) {
            @Override
            public void logSample(long sample) {
                nativeMonitorSum.addAndGet(sample);
            }
        };
        BandwidthDebugMonitor vanillaMonitor = new BandwidthDebugMonitor(vanillaLogger);
        BandwidthDebugMonitor nativeMonitor = new BandwidthDebugMonitor(nativeLogger);

        int[] boundaryLengths = {1, 127, 128, 16383, 16384, 2097151};
        for (int len : boundaryLengths) {
            EmbeddedChannel vOut = new EmbeddedChannel(new Varint21LengthFieldPrepender());
            EmbeddedChannel nOut = new EmbeddedChannel(new NativePrependerHandler(api));
            EmbeddedChannel vIn = new EmbeddedChannel(new Varint21FrameDecoder(vanillaMonitor));
            EmbeddedChannel nIn = new EmbeddedChannel(new NativeFrameDecoderHandler(api, nativeMonitor));
            try {
                ByteBuf b1 = Unpooled.directBuffer(len);
                b1.writeZero(len);
                b1.setByte(0, 0x5A);
                b1.setByte(len - 1, 0xA5);

                ByteBuf b2 = b1.retainedDuplicate();
                assertTrue(vOut.writeOutbound(b1));
                assertTrue(nOut.writeOutbound(b2));

                ByteBuf vWire = vOut.readOutbound();
                ByteBuf nWire = nOut.readOutbound();
                assertEquals(vWire.readableBytes(), nWire.readableBytes());

                assertTrue(vIn.writeInbound(vWire));
                assertTrue(nIn.writeInbound(nWire));

                ByteBuf vDec = vIn.readInbound();
                ByteBuf nDec = nIn.readInbound();
                assertEquals(len, vDec.readableBytes());
                assertEquals(len, nDec.readableBytes());
                assertEquals(vDec.getByte(0), nDec.getByte(0));
                assertEquals(vDec.getByte(len - 1), nDec.getByte(len - 1));
                vDec.release();
                nDec.release();
            } finally {
                closeQuietly(vOut);
                closeQuietly(nOut);
                closeQuietly(vIn);
                closeQuietly(nIn);
            }
        }

        vanillaMonitor.tick();
        nativeMonitor.tick();
        assertTrue(nativeMonitorSum.get() > 0L);
        assertEquals(vanillaMonitorSum.get(), nativeMonitorSum.get());

        EmbeddedChannel zeroDecode = new EmbeddedChannel(new NativeFrameDecoderHandler(api, null));
        try {
            ByteBuf zeroFrame = Unpooled.directBuffer(1).writeByte(0);
            DecoderException ex = assertThrows(DecoderException.class, () -> zeroDecode.writeInbound(zeroFrame));
            assertTrue(ex.getCause() instanceof CorruptedFrameException || ex instanceof CorruptedFrameException);
        } finally {
            closeQuietly(zeroDecode);
        }

        EmbeddedChannel oversizePrepend = new EmbeddedChannel(new NativePrependerHandler(api));
        try {
            ByteBuf tooBig = Unpooled.directBuffer(2097152);
            tooBig.writeZero(2097152);
            assertThrows(EncoderException.class, () -> oversizePrepend.writeOutbound(tooBig));
        } finally {
            closeQuietly(oversizePrepend);
        }

        EmbeddedChannel wideDecode = new EmbeddedChannel(new NativeFrameDecoderHandler(api, null));
        try {
            ByteBuf wide = Unpooled.directBuffer(4).writeBytes(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01});
            DecoderException ex = assertThrows(DecoderException.class, () -> wideDecode.writeInbound(wide));
            assertTrue(ex.getCause() instanceof CorruptedFrameException || ex instanceof CorruptedFrameException);
        } finally {
            closeQuietly(wideDecode);
        }
    }

    private static void verifyOneByteFragmentedReassembly(NetworkNative api, long engineAddr) {
        EmbeddedChannel outbound = new EmbeddedChannel(
            new NativePrependerHandler(api),
            new NativeCompressEncoderHandler(api, engineAddr, 256)
        );
        EmbeddedChannel inbound = new EmbeddedChannel(
            new NativeFrameDecoderHandler(api, null),
            new NativeCompressDecoderHandler(api, 256, true)
        );
        try {
            byte[] p1 = makePayload(120, 101L);
            byte[] p2 = makePayload(600, 202L);
            byte[] p3 = makePayload(17000, 303L);

            ByteBuf stream = Unpooled.directBuffer();
            try {
                for (byte[] p : List.of(p1, p2, p3)) {
                    ByteBuf msg = Unpooled.directBuffer(p.length).writeBytes(p);
                    assertTrue(outbound.writeOutbound(msg));
                    ByteBuf framed = outbound.readOutbound();
                    stream.writeBytes(framed);
                    framed.release();
                }

                while (stream.isReadable()) {
                    ByteBuf oneByte = Unpooled.directBuffer(1).writeByte(stream.readByte());
                    inbound.writeInbound(oneByte);
                }
            } finally {
                stream.release();
            }

            for (byte[] expected : List.of(p1, p2, p3)) {
                ByteBuf got = inbound.readInbound();
                byte[] actual = new byte[got.readableBytes()];
                got.readBytes(actual);
                got.release();
                assertArrayEquals(expected, actual);
            }
        } finally {
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }

    private static void verifyProtocolExceptionParity(NetworkNative api, long engineAddr) {
        EmbeddedChannel encTooBig = new EmbeddedChannel(new NativeCompressEncoderHandler(api, engineAddr, 256));
        try {
            ByteBuf huge = Unpooled.directBuffer(8388609);
            huge.writeZero(8388609);
            EncoderException ex = assertThrows(EncoderException.class, () -> encTooBig.writeOutbound(huge));
            assertTrue(ex.getCause() instanceof IllegalArgumentException);
        } finally {
            closeQuietly(encTooBig);
        }

        EmbeddedChannel belowThreshDec = new EmbeddedChannel(new NativeCompressDecoderHandler(api, 256, true));
        try {
            ByteBuf bogus = Unpooled.directBuffer(16);
            net.minecraft.network.VarInt.write(bogus, 100);
            bogus.writeBytes(new byte[]{0x78, 0x01, 0x03, 0x00, 0x00, 0x00, 0x00, 0x01});
            assertThrows(DecoderException.class, () -> belowThreshDec.writeInbound(bogus));
        } finally {
            closeQuietly(belowThreshDec);
        }

        EmbeddedChannel aboveMaxDec = new EmbeddedChannel(new NativeCompressDecoderHandler(api, 256, true));
        try {
            ByteBuf bogus = Unpooled.directBuffer(16);
            net.minecraft.network.VarInt.write(bogus, 8388609);
            bogus.writeBytes(new byte[]{0x78, 0x01, 0x03, 0x00, 0x00, 0x00, 0x00, 0x01});
            assertThrows(DecoderException.class, () -> aboveMaxDec.writeInbound(bogus));
        } finally {
            closeQuietly(aboveMaxDec);
        }
    }

    private static void verifyFaultControlsAndCleanReset(NetworkNative api, long engineAddr) {
        byte[] sample = makePayload(1024, 777L);

        api.setGlobalFaultMode(NetworkLayouts.ANVIL_NET_FAULT_CORRUPT_ADLER32);
        try {
            assertThrows(DecoderException.class, () -> roundtripZigToVanilla(api, engineAddr, sample, 256));
            assertThrows(DecoderException.class, () -> roundtripZigToZig(api, engineAddr, sample, 256, false));
        } finally {
            api.resetGlobalFaultMode();
        }
        assertArrayEquals(sample, roundtripZigToVanilla(api, engineAddr, sample, 256));

        api.setGlobalFaultMode(NetworkLayouts.ANVIL_NET_FAULT_TRUNCATE_VARINT);
        try {
            assertThrows(DecoderException.class, () -> roundtripVanillaToZig(api, sample, 256));
        } finally {
            api.resetGlobalFaultMode();
        }
        assertArrayEquals(sample, roundtripVanillaToZig(api, sample, 256));
    }

    private static void verifyMultiThreadedChannels(NetworkNative api, long engineAddr) throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<Void>> tasks = new ArrayList<>(threads);
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                tasks.add(() -> {
                    EmbeddedChannel out = new EmbeddedChannel(
                        new NativePrependerHandler(api),
                        new NativeCompressEncoderHandler(api, engineAddr, 256)
                    );
                    EmbeddedChannel in = new EmbeddedChannel(
                        new NativeFrameDecoderHandler(api, null),
                        new NativeCompressDecoderHandler(api, 256, true)
                    );
                    try {
                        for (int iter = 0; iter < 64; iter++) {
                            int sz = (iter % 3 == 0) ? 96 : (256 + ((tid * 131 + iter * 257) & 4095));
                            byte[] expected = makePayload(sz, (tid << 16) ^ iter);
                            ByteBuf src = Unpooled.directBuffer(sz).writeBytes(expected);
                            assertTrue(out.writeOutbound(src));
                            ByteBuf wire = out.readOutbound();
                            assertTrue(in.writeInbound(wire));
                            ByteBuf dec = in.readInbound();
                            byte[] actual = new byte[dec.readableBytes()];
                            dec.readBytes(actual);
                            dec.release();
                            assertArrayEquals(expected, actual);
                        }
                    } finally {
                        closeQuietly(out);
                        closeQuietly(in);
                    }
                    return null;
                });
            }
            for (Future<Void> f : pool.invokeAll(tasks)) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static void closeQuietly(EmbeddedChannel ch) {
        try {
            ch.finishAndReleaseAll();
        } catch (RuntimeException ignored) {
            ch.releaseInbound();
            ch.releaseOutbound();
        }
    }

    private static void verifyDerivedReadOnlyAndOffsetBuffers(NetworkNative api, long engineAddr) {
        byte[] raw = makePayload(2048, 0xABCDL);
        ByteBuf paddedDirect = Unpooled.directBuffer(raw.length + 32);
        paddedDirect.writeZero(11);
        paddedDirect.writeBytes(raw);
        paddedDirect.writeZero(9);

        ByteBuf slicedReadOnly = paddedDirect.slice(11, raw.length).asReadOnly().retain();
        EmbeddedChannel outbound = new EmbeddedChannel(
            new NativePrependerHandler(api),
            new NativeCompressEncoderHandler(api, engineAddr, 256)
        );
        EmbeddedChannel inbound = new EmbeddedChannel(
            new NativeFrameDecoderHandler(api, null),
            new NativeCompressDecoderHandler(api, 256, true)
        );
        try {
            assertTrue(outbound.writeOutbound(slicedReadOnly));
            ByteBuf wire = outbound.readOutbound();

            byte[] wireBytes = new byte[wire.readableBytes() + 14];
            wire.getBytes(wire.readerIndex(), wireBytes, 7, wire.readableBytes());
            int wireLen = wire.readableBytes();
            wire.release();

            ByteBuf offsetHeap = Unpooled.wrappedBuffer(wireBytes, 7, wireLen);
            assertTrue(inbound.writeInbound(offsetHeap));
            ByteBuf dec = inbound.readInbound();
            byte[] actual = new byte[dec.readableBytes()];
            dec.readBytes(actual);
            dec.release();
            assertArrayEquals(raw, actual);
        } finally {
            paddedDirect.release();
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }

    private static void verifyEngineDestroyedBeforeCompressorCloseUafSafety(AnvilNative coreNative, NetworkNative netApi) {
        MemorySegment tempEngine = coreNative.createEngine(0L);
        AnvilChannelCompressor compressor = new AnvilChannelCompressor();
        ByteBuf src = Unpooled.directBuffer(1024).writeBytes(makePayload(1024, 999L));
        ByteBuf out1 = Unpooled.directBuffer();
        ByteBuf out2 = Unpooled.directBuffer();
        try {
            assertTrue(compressor.encode(netApi, tempEngine.address(), src.retainedDuplicate(), 256, out1));
            coreNative.destroyEngine(tempEngine);
            assertTrue(compressor.encode(netApi, tempEngine.address(), src.retainedDuplicate(), 256, out2));
            assertTrue(out2.readableBytes() > 6);
        } finally {
            compressor.close();
            src.release();
            out1.release();
            out2.release();
        }
    }

    private static final class HookedCipherBase extends CipherBase {
        private final Cipher rawCipher;

        HookedCipherBase(Cipher cipher) {
            super(cipher);
            this.rawCipher = cipher;
        }

        void doEncipher(ByteBuf in, ByteBuf out) throws ShortBufferException {
            if (AnvilPacketCipher.isFastPathEnabled() && AnvilPacketCipher.tryEncipher(rawCipher, in, out)) {
                return;
            }
            super.encipher(in, out);
        }

        ByteBuf doDecipher(ChannelHandlerContext ctx, ByteBuf in) throws ShortBufferException {
            if (AnvilPacketCipher.isFastPathEnabled()) {
                ByteBuf fast = AnvilPacketCipher.tryDecipher(rawCipher, ctx, in);
                if (fast != null) {
                    return fast;
                }
            }
            return super.decipher(ctx, in);
        }
    }

    private static final class HookedCipherEncoder extends MessageToByteEncoder<ByteBuf> {
        private final HookedCipherBase base;

        HookedCipherEncoder(Cipher cipher) {
            this.base = new HookedCipherBase(cipher);
        }

        @Override
        protected void encode(ChannelHandlerContext ctx, ByteBuf msg, ByteBuf out) throws Exception {
            base.doEncipher(msg, out);
        }
    }

    private static final class HookedCipherDecoder extends MessageToMessageDecoder<ByteBuf> {
        private final HookedCipherBase base;

        HookedCipherDecoder(Cipher cipher) {
            this.base = new HookedCipherBase(cipher);
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf msg, List<Object> out) throws Exception {
            out.add(base.doDecipher(ctx, msg));
        }
    }

    private static Cipher newAesCfb8Cipher(int mode, byte[] keyBytes) throws Exception {
        SecretKeySpec key = new SecretKeySpec(keyBytes, "AES");
        Cipher cipher = Cipher.getInstance("AES/CFB8/NoPadding");
        cipher.init(mode, key, new IvParameterSpec(keyBytes));
        return cipher;
    }

    private static void verifyDynamicHuffmanWireSizeParity(NetworkNative api, long engineAddr) {
        byte[] chunkPayload = makePayload(65536, 0x2604 + 65536);

        EmbeddedChannel vanillaEnc = new EmbeddedChannel(new CompressionEncoder(256));
        vanillaEnc.config().setAllocator(PooledByteBufAllocator.DEFAULT);
        EmbeddedChannel nativeEnc = new EmbeddedChannel(new NativeCompressEncoderHandler(api, engineAddr, 256));
        nativeEnc.config().setAllocator(PooledByteBufAllocator.DEFAULT);
        ByteBuf template = PooledByteBufAllocator.DEFAULT.directBuffer(chunkPayload.length, chunkPayload.length)
            .writeBytes(chunkPayload);
        try {
            assertTrue(vanillaEnc.writeOutbound(template.retainedDuplicate()));
            assertTrue(nativeEnc.writeOutbound(template.retainedDuplicate()));

            ByteBuf vWire = vanillaEnc.readOutbound();
            ByteBuf nWire = nativeEnc.readOutbound();
            int vBytes = vWire.readableBytes();
            int nBytes = nWire.readableBytes();
            vWire.release();
            nWire.release();

            assertTrue(
                nBytes <= (int) (vBytes * 1.03),
                "Expected Dynamic Huffman wire size within 3% of Vanilla Deflater, got native=" + nBytes + " vs vanilla=" + vBytes
            );

            int warmup = 8;
            int pairs = 7;
            int batchChunks = 16;
            long[] vTimes = new long[pairs];
            long[] nTimes = new long[pairs];
            for (int p = 0; p < warmup + pairs; p++) {
                long vt;
                long nt;
                if ((p & 1) == 0) {
                    long t0 = System.nanoTime();
                    for (int k = 0; k < batchChunks; k++) {
                        vanillaEnc.writeOutbound(template.retainedDuplicate());
                        ByteBuf w = vanillaEnc.readOutbound();
                        w.release();
                    }
                    vt = System.nanoTime() - t0;

                    long t1 = System.nanoTime();
                    for (int k = 0; k < batchChunks; k++) {
                        nativeEnc.writeOutbound(template.retainedDuplicate());
                        ByteBuf w = nativeEnc.readOutbound();
                        w.release();
                    }
                    nt = System.nanoTime() - t1;
                } else {
                    long t1 = System.nanoTime();
                    for (int k = 0; k < batchChunks; k++) {
                        nativeEnc.writeOutbound(template.retainedDuplicate());
                        ByteBuf w = nativeEnc.readOutbound();
                        w.release();
                    }
                    nt = System.nanoTime() - t1;

                    long t0 = System.nanoTime();
                    for (int k = 0; k < batchChunks; k++) {
                        vanillaEnc.writeOutbound(template.retainedDuplicate());
                        ByteBuf w = vanillaEnc.readOutbound();
                        w.release();
                    }
                    vt = System.nanoTime() - t0;
                }
                if (p >= warmup) {
                    vTimes[p - warmup] = vt;
                    nTimes[p - warmup] = nt;
                }
            }
            java.util.Arrays.sort(vTimes);
            java.util.Arrays.sort(nTimes);
            double vMedMs = vTimes[pairs / 2] / 1_000_000.0;
            double nMedMs = nTimes[pairs / 2] / 1_000_000.0;
            double speedup = vMedMs / Math.max(0.001, nMedMs);
            System.out.printf(
                java.util.Locale.ROOT,
                "[Anvil64KBChunkBench] vanillaWire=%dB nativeWire=%dB (diff=%+.2f%%) vanillaMed=%.3fms nativeMed=%.3fms speedup=%.2fx%n",
                vBytes,
                nBytes,
                ((nBytes - vBytes) * 100.0) / vBytes,
                vMedMs,
                nMedMs,
                speedup
            );
            assertTrue(speedup >= 1.5, "Expected faster compression than Vanilla Deflater, got " + speedup + "x");
        } finally {
            template.release();
            closeQuietly(vanillaEnc);
            closeQuietly(nativeEnc);
        }
    }

    private static void verifyZeroCopyAesCfb8CipherAndFullEncryptedPipeline(NetworkNative api, long engineAddr) throws Exception {
        ModuleRegistry registry = ModuleRegistry.global();
        boolean wasActive = registry.isModuleNativeActive(AnvilModuleId.NETWORK_CODEC);
        String prevFallbackProp = System.getProperty("anvil.forceJavaFallback");
        try {
            if (!wasActive) {
                registry.activateRuntime(true, "zig native active", true);
            }
            registry.setForceFallbackOverride(false);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
            System.clearProperty("anvil.forceJavaFallback");

            assertTrue(AnvilPacketCipher.isFastPathEnabled());

            System.setProperty("anvil.forceJavaFallback", "true");
            assertFalse(AnvilPacketCipher.isFastPathEnabled());
            System.clearProperty("anvil.forceJavaFallback");
            assertTrue(AnvilPacketCipher.isFastPathEnabled());

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, true);
            assertFalse(AnvilPacketCipher.isFastPathEnabled());
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
            assertTrue(AnvilPacketCipher.isFastPathEnabled());

            byte[] key = new byte[16];
            for (int i = 0; i < 16; i++) {
                key[i] = (byte) (0x3A + i * 13);
            }

            Cipher encDirect = newAesCfb8Cipher(Cipher.ENCRYPT_MODE, key);
            Cipher decDirect = newAesCfb8Cipher(Cipher.DECRYPT_MODE, key);

            ByteBuf emptyIn = Unpooled.directBuffer(0);
            ByteBuf emptyOut = Unpooled.directBuffer(16);
            try {
                assertTrue(AnvilPacketCipher.tryEncipher(encDirect, emptyIn, emptyOut));
                assertEquals(0, emptyOut.readableBytes());
                EmbeddedChannel dummyCh = new EmbeddedChannel();
                dummyCh.config().setAllocator(PooledByteBufAllocator.DEFAULT);
                try {
                    Cipher noopDec = newAesCfb8Cipher(Cipher.DECRYPT_MODE, key);
                    ByteBuf emptyDec = AnvilPacketCipher.tryDecipher(noopDec, dummyCh.pipeline().firstContext(), emptyIn);
                    assertNotNull(emptyDec);
                    assertEquals(0, emptyDec.readableBytes());
                    emptyDec.release();
                } finally {
                    closeQuietly(dummyCh);
                }
            } finally {
                emptyIn.release();
                emptyOut.release();
            }

            byte[] sample = makePayload(2048, 0xC1F4E2L);
            ByteBuf paddedIn = Unpooled.directBuffer(sample.length + 24);
            paddedIn.writeZero(7);
            paddedIn.writeBytes(sample);
            ByteBuf roSlice = paddedIn.slice(7, sample.length).asReadOnly();
            ByteBuf cipherBuf = PooledByteBufAllocator.DEFAULT.directBuffer(sample.length + 16);
            cipherBuf.writeByte(0x7F);

            EmbeddedChannel allocHolder = new EmbeddedChannel(new HookedCipherDecoder(decDirect));
            allocHolder.config().setAllocator(PooledByteBufAllocator.DEFAULT);
            try {
                assertTrue(AnvilPacketCipher.tryEncipher(encDirect, roSlice, cipherBuf));
                assertEquals(0, roSlice.readableBytes());
                assertEquals(1 + sample.length, cipherBuf.writerIndex());
                cipherBuf.readByte();

                ByteBuf decrypted = AnvilPacketCipher.tryDecipher(
                    decDirect,
                    allocHolder.pipeline().firstContext(),
                    cipherBuf
                );
                assertNotNull(decrypted);
                try {
                    assertTrue(decrypted.isDirect());
                    assertEquals(0, cipherBuf.readableBytes());
                    byte[] actual = new byte[decrypted.readableBytes()];
                    decrypted.readBytes(actual);
                    assertArrayEquals(sample, actual);
                } finally {
                    decrypted.release();
                }
            } finally {
                paddedIn.release();
                cipherBuf.release();
                closeQuietly(allocHolder);
            }

            CompositeByteBuf multiComp = Unpooled.compositeBuffer();
            multiComp.addComponent(true, Unpooled.directBuffer(8).writeLong(0x1122334455667788L));
            multiComp.addComponent(true, Unpooled.directBuffer(8).writeLong(0x99AABBCCDDEEFF00L));
            ByteBuf compOut = Unpooled.directBuffer(32);
            try {
                assertEquals(2, multiComp.nioBufferCount());
                assertFalse(AnvilPacketCipher.tryEncipher(encDirect, multiComp, compOut));
                assertEquals(16, multiComp.readableBytes());
                assertNull(AnvilPacketCipher.tryDecipher(decDirect, null, multiComp));
                assertEquals(16, multiComp.readableBytes());
            } finally {
                multiComp.release();
                compOut.release();
            }

            List<ByteBuf> allocatedByTracker = new ArrayList<>();
            ByteBufAllocator trackingAlloc = new AbstractByteBufAllocator(true) {
                @Override
                public boolean isDirectBufferPooled() {
                    return false;
                }

                @Override
                protected ByteBuf newHeapBuffer(int initialCapacity, int maxCapacity) {
                    ByteBuf b = Unpooled.buffer(initialCapacity, maxCapacity);
                    allocatedByTracker.add(b);
                    return b;
                }

                @Override
                protected ByteBuf newDirectBuffer(int initialCapacity, int maxCapacity) {
                    ByteBuf b = Unpooled.directBuffer(initialCapacity, maxCapacity);
                    allocatedByTracker.add(b);
                    return b;
                }
            };
            Cipher throwingUpdateCipher = new Cipher(new CipherSpi() {
                @Override
                protected void engineSetMode(String mode) {}

                @Override
                protected void engineSetPadding(String padding) {}

                @Override
                protected int engineGetBlockSize() {
                    return 16;
                }

                @Override
                protected int engineGetOutputSize(int inputLen) {
                    return inputLen;
                }

                @Override
                protected byte[] engineGetIV() {
                    return new byte[16];
                }

                @Override
                protected AlgorithmParameters engineGetParameters() {
                    return null;
                }

                @Override
                protected void engineInit(int opmode, Key k, SecureRandom random) {}

                @Override
                protected void engineInit(int opmode, Key k, AlgorithmParameterSpec params, SecureRandom random) {}

                @Override
                protected void engineInit(int opmode, Key k, AlgorithmParameters params, SecureRandom random) {}

                @Override
                protected byte[] engineUpdate(byte[] input, int inputOffset, int inputLen) {
                    throw new IllegalStateException("simulated cipher failure");
                }

                @Override
                protected int engineUpdate(byte[] input, int inputOffset, int inputLen, byte[] output, int outputOffset)
                    throws ShortBufferException {
                    throw new ShortBufferException("simulated short buffer");
                }

                @Override
                protected int engineUpdate(ByteBuffer input, ByteBuffer output) throws ShortBufferException {
                    throw new ShortBufferException("simulated short buffer");
                }

                @Override
                protected byte[] engineDoFinal(byte[] input, int inputOffset, int inputLen) {
                    return new byte[0];
                }

                @Override
                protected int engineDoFinal(byte[] input, int inputOffset, int inputLen, byte[] output, int outputOffset) {
                    return 0;
                }
            }, new java.security.Provider("AnvilTest", "1.0", "test") {}, "AES/CFB8/NoPadding") {};
            throwingUpdateCipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));

            EmbeddedChannel trackingCh = new EmbeddedChannel(new HookedCipherDecoder(decDirect));
            trackingCh.config().setAllocator(trackingAlloc);
            ByteBuf failIn = Unpooled.directBuffer(32).writeZero(32);
            try {
                allocatedByTracker.clear();
                assertThrows(
                    ShortBufferException.class,
                    () -> AnvilPacketCipher.tryDecipher(throwingUpdateCipher, trackingCh.pipeline().firstContext(), failIn)
                );
                assertEquals(1, allocatedByTracker.size());
                assertEquals(0, allocatedByTracker.get(0).refCnt());
            } finally {
                failIn.release();
                closeQuietly(trackingCh);
            }

            int[] fullSizes = {1, 64, 127, 128, 255, 256, 512, 4096, 16384, 65536};
            for (int sz : fullSizes) {
                byte[] expected = makePayload(sz, 0xAE5CFB80L + sz);
                assertArrayEquals(expected, roundtripEncryptedPipeline(api, engineAddr, key, expected, false, true, false));
                assertArrayEquals(expected, roundtripEncryptedPipeline(api, engineAddr, key, expected, true, false, false));
                assertArrayEquals(expected, roundtripEncryptedPipeline(api, engineAddr, key, expected, false, false, false));
                assertArrayEquals(expected, roundtripEncryptedPipeline(api, engineAddr, key, expected, false, false, true));
            }

            verifyEncryptedFragmentedStream(api, engineAddr, key);

            System.setProperty("anvil.forceJavaFallback", "true");
            byte[] fbPayload = makePayload(4096, 0xFA11BACCL);
            assertArrayEquals(fbPayload, roundtripEncryptedPipeline(api, engineAddr, key, fbPayload, false, false, false));
        } finally {
            if (prevFallbackProp == null) {
                System.clearProperty("anvil.forceJavaFallback");
            } else {
                System.setProperty("anvil.forceJavaFallback", prevFallbackProp);
            }
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
        }
    }

    private static byte[] roundtripEncryptedPipeline(
        NetworkNative api,
        long engineAddr,
        byte[] key,
        byte[] payload,
        boolean vanillaOut,
        boolean vanillaIn,
        boolean compositeInput
    ) throws Exception {
        Cipher enc = newAesCfb8Cipher(Cipher.ENCRYPT_MODE, key);
        Cipher dec = newAesCfb8Cipher(Cipher.DECRYPT_MODE, key);

        EmbeddedChannel outbound = vanillaOut
            ? new EmbeddedChannel(new CipherEncoder(enc), new Varint21LengthFieldPrepender(), new CompressionEncoder(256))
            : new EmbeddedChannel(
                new HookedCipherEncoder(enc),
                new NativePrependerHandler(api),
                new NativeCompressEncoderHandler(api, engineAddr, 256)
            );
        outbound.config().setAllocator(PooledByteBufAllocator.DEFAULT);

        EmbeddedChannel inbound = vanillaIn
            ? new EmbeddedChannel(new CipherDecoder(dec), new Varint21FrameDecoder(null), new CompressionDecoder(256, true))
            : new EmbeddedChannel(
                new HookedCipherDecoder(dec),
                new NativeFrameDecoderHandler(api, null),
                new NativeCompressDecoderHandler(api, 256, true)
            );
        inbound.config().setAllocator(PooledByteBufAllocator.DEFAULT);

        try {
            ByteBuf src;
            if (compositeInput && payload.length >= 4) {
                int split = payload.length / 2;
                CompositeByteBuf comp = Unpooled.compositeBuffer();
                comp.addComponent(true, Unpooled.directBuffer(split).writeBytes(payload, 0, split));
                comp.addComponent(true, Unpooled.directBuffer(payload.length - split).writeBytes(payload, split, payload.length - split));
                src = comp;
            } else {
                src = PooledByteBufAllocator.DEFAULT.directBuffer(payload.length).writeBytes(payload);
            }
            assertTrue(outbound.writeOutbound(src));
            ByteBuf wire = outbound.readOutbound();
            assertTrue(inbound.writeInbound(wire));
            ByteBuf got = inbound.readInbound();
            byte[] actual = new byte[got.readableBytes()];
            got.readBytes(actual);
            got.release();
            return actual;
        } finally {
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }

    private static void verifyEncryptedFragmentedStream(NetworkNative api, long engineAddr, byte[] key) throws Exception {
        Cipher enc = newAesCfb8Cipher(Cipher.ENCRYPT_MODE, key);
        Cipher dec = newAesCfb8Cipher(Cipher.DECRYPT_MODE, key);

        EmbeddedChannel outbound = new EmbeddedChannel(
            new HookedCipherEncoder(enc),
            new NativePrependerHandler(api),
            new NativeCompressEncoderHandler(api, engineAddr, 256)
        );
        outbound.config().setAllocator(PooledByteBufAllocator.DEFAULT);

        EmbeddedChannel inbound = new EmbeddedChannel(
            new HookedCipherDecoder(dec),
            new NativeFrameDecoderHandler(api, null),
            new NativeCompressDecoderHandler(api, 256, true)
        );
        inbound.config().setAllocator(PooledByteBufAllocator.DEFAULT);

        List<byte[]> packets = List.of(
            makePayload(72, 9101L),
            makePayload(512, 9202L),
            makePayload(8192, 9303L),
            makePayload(32768, 9404L)
        );

        ByteBuf cipherStream = Unpooled.directBuffer();
        try {
            for (byte[] p : packets) {
                assertTrue(outbound.writeOutbound(PooledByteBufAllocator.DEFAULT.directBuffer(p.length).writeBytes(p)));
                ByteBuf wire;
                while ((wire = outbound.readOutbound()) != null) {
                    cipherStream.writeBytes(wire);
                    wire.release();
                }
            }

            int[] steps = {1, 1, 2, 7, 13, 31, 1, 64, 251};
            int stepIdx = 0;
            while (cipherStream.isReadable()) {
                int take = Math.min(cipherStream.readableBytes(), steps[stepIdx % steps.length]);
                stepIdx++;
                ByteBuf frag = PooledByteBufAllocator.DEFAULT.directBuffer(take);
                cipherStream.readBytes(frag, take);
                inbound.writeInbound(frag);
            }

            for (byte[] expected : packets) {
                ByteBuf decoded = inbound.readInbound();
                assertNotNull(decoded);
                byte[] actual = new byte[decoded.readableBytes()];
                decoded.readBytes(actual);
                decoded.release();
                assertArrayEquals(expected, actual);
            }
        } finally {
            cipherStream.release();
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }
}
