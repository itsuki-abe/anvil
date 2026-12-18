package dev.itsuki.anvil.harness.network;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.network.AnvilNetworkStatsSnapshot;
import dev.itsuki.anvil.network.NetworkLayouts;
import dev.itsuki.anvil.network.NetworkNative;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.network.BandwidthDebugMonitor;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import net.minecraft.network.CipherDecoder;
import net.minecraft.network.CipherEncoder;
import net.minecraft.network.CompressionDecoder;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.VarInt;
import net.minecraft.network.Varint21FrameDecoder;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.debugchart.LocalSampleLogger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class NetworkHarnessSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilHarness-network");

    public static final int DEFAULT_THRESHOLD = 256;
    public static final int WARMUP_PAIRS = 12;
    public static final int MEASURED_PAIRS = 7;
    private static final int BATCH_PACKET_COUNT = 256;

    private record PipelinePassResult(long rollingChecksum, long decodedPackets, long decodedPayloadBytes, long wireBytes) {}

    public record NetworkBenchReport(
        String loader,
        int batchPacketCount,
        long batchPayloadBytes,
        int measuredPairs,
        int errorCount,
        boolean checksumMatched,
        long payloadChecksum,
        double javaMedianMs,
        double javaMinMs,
        double javaMaxMs,
        double nativeMedianMs,
        double nativeMinMs,
        double nativeMaxMs,
        double speedupRatio,
        AnvilNetworkStatsSnapshot workStats
    ) {
        public String toJson() {
            return String.format(
                Locale.ROOT,
                """
                {
                  "slice": "network",
                  "loader": "%s",
                  "packets_per_pass": %d,
                  "payload_bytes_per_pass": %d,
                  "measured_pairs": %d,
                  "error_count": %d,
                  "checksum_matched": %s,
                  "payload_checksum_hex": "0x%016x",
                  "fallback_java_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
                  "active_native_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
                  "speedup_ratio": %.3f,
                  "work_counters": {
                    "frames_decoded": %d,
                    "frames_prepended": %d,
                    "packets_compressed": %d,
                    "packets_decompressed": %d,
                    "payload_bytes_processed": %d
                  }
                }
                """,
                loader,
                batchPacketCount,
                batchPayloadBytes,
                measuredPairs,
                errorCount,
                checksumMatched,
                payloadChecksum,
                javaMedianMs,
                javaMinMs,
                javaMaxMs,
                nativeMedianMs,
                nativeMinMs,
                nativeMaxMs,
                speedupRatio,
                workStats.framesDecoded(),
                workStats.framesPrepended(),
                workStats.packetsCompressed(),
                workStats.packetsDecompressed(),
                workStats.payloadBytesProcessed()
            );
        }
    }

    private NetworkHarnessSuite() {}

    static {
        if (System.getProperty("neoforge.disablePacketCompressionDebug") == null) {
            System.setProperty("neoforge.disablePacketCompressionDebug", "true");
        }
    }

    public static void runParityAndFaultSuite(ServerLevel level) {
        Objects.requireNonNull(level, "level");

        ModuleRegistry registry = ModuleRegistry.global();
        registry.setForceFallbackOverride(false);
        registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);

        if (!registry.isModuleNativeActive(AnvilModuleId.NETWORK_CODEC)) {
            throw new AssertionError("NETWORK_CODEC module is not ACTIVE_NATIVE");
        }
        NetworkNative api = NetworkNative.global();
        if (api == null || AnvilBootstrap.engineHandle() == 0L) {
            throw new AssertionError("NetworkNative or AnvilBootstrap engineHandle unavailable");
        }

        long parityChecks = 0L;
        api.resetGlobalFaultMode();
        api.resetAccumulatedStats();
        api.setAccumulateStatsEnabled(true);
        try {
            int[] sizes = {1, 24, 64, 127, 128, 255, 256, 257, 512, 1024, 4096, 16383, 16384, 32768, 65536, 131072};
            for (int sz : sizes) {
                byte[] expected = buildStructuredPacket(sz, 0x2604_4E45_5400L + sz, false);

                byte[] zigToJava = executeCrossPipeline(expected, DEFAULT_THRESHOLD, true, false, true, false);
                if (!Arrays.equals(expected, zigToJava)) {
                    throw new AssertionError("Zig compress -> Vanilla Java decode mismatch at size=" + sz);
                }
                parityChecks++;

                byte[] javaToZig = executeCrossPipeline(expected, DEFAULT_THRESHOLD, true, true, false, false);
                if (!Arrays.equals(expected, javaToZig)) {
                    throw new AssertionError("Vanilla Java compress -> Zig decode mismatch at size=" + sz);
                }
                parityChecks++;

                byte[] zigToZigDirect = executeCrossPipeline(expected, DEFAULT_THRESHOLD, true, false, false, false);
                if (!Arrays.equals(expected, zigToZigDirect)) {
                    throw new AssertionError("Zig -> Zig direct ByteBuf mismatch at size=" + sz);
                }
                parityChecks++;

                byte[] zigToZigComposite = executeCrossPipeline(expected, DEFAULT_THRESHOLD, true, false, false, true);
                if (!Arrays.equals(expected, zigToZigComposite)) {
                    throw new AssertionError("Zig -> Zig composite ByteBuf mismatch at size=" + sz);
                }
                parityChecks++;
            }

            byte[] highEntropy = buildStructuredPacket(70000, 0xDEAD_BEEF_CAFEL, true);
            if (!Arrays.equals(highEntropy, executeCrossPipeline(highEntropy, DEFAULT_THRESHOLD, true, false, true, false))) {
                throw new AssertionError("High-entropy stored-block Zig -> Vanilla Java parity mismatch");
            }
            if (!Arrays.equals(highEntropy, executeCrossPipeline(highEntropy, DEFAULT_THRESHOLD, true, false, false, false))) {
                throw new AssertionError("High-entropy stored-block Zig -> Zig parity mismatch");
            }
            parityChecks += 2;

            byte[] smallForcedCompressed = buildStructuredPacket(96, 0x1234L, false);
            byte[] unvalidatedOut = executeSmallCompressedClientMode(smallForcedCompressed);
            if (!Arrays.equals(smallForcedCompressed, unvalidatedOut)) {
                throw new AssertionError("Client validateDecompressed=false below-threshold compressed parity mismatch");
            }
            parityChecks++;

            parityChecks += verifyVarint21BoundariesAndBandwidthMonitor();
            parityChecks += verifyOneByteFragmentedStreamReassembly();
            parityChecks += verifyExceptionParity();
            parityChecks += verifyEncryptedZeroCopyPipelineAndWireSize();

            AnvilNetworkStatsSnapshot liveStats = api.accumulatedStats();
            if (liveStats.framesDecoded() <= 0L
                || liveStats.framesPrepended() <= 0L
                || liveStats.packetsCompressed() <= 0L
                || liveStats.packetsDecompressed() <= 0L
                || liveStats.payloadBytesProcessed() <= 0L) {
                throw new AssertionError("NETWORK_CODEC Mixins did not record native activity: " + liveStats);
            }

            verifyNegativeFaultControls(api);

            LOGGER.info(
                "NetworkHarnessSuite PASS: parityChecks={} nativeStats={}",
                parityChecks,
                liveStats
            );
        } finally {
            api.resetGlobalFaultMode();
            api.setAccumulateStatsEnabled(false);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
        }
    }

    public static void runBenchmarkSuite(ServerLevel level, String loader) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(loader, "loader");

        ModuleRegistry registry = ModuleRegistry.global();
        registry.setForceFallbackOverride(false);
        registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);

        NetworkNative api = NetworkNative.global();
        if (api == null || !registry.isModuleNativeActive(AnvilModuleId.NETWORK_CODEC)) {
            throw new AssertionError("NETWORK_CODEC native kernel inactive during benchmark");
        }

        api.resetGlobalFaultMode();
        api.setAccumulateStatsEnabled(false);

        int[] packetProfileSizes = {
            48, 64, 96, 120, 160, 220, 48, 80,
            320, 512, 768, 1024, 2048, 4096, 16384, 32768
        };

        List<ByteBuf> templates = new ArrayList<>(BATCH_PACKET_COUNT);
        long expectedBatchBytes = 0L;
        int expectedCompressedCount = 0;
        try {
            for (int i = 0; i < BATCH_PACKET_COUNT; i++) {
                int sz = packetProfileSizes[i % packetProfileSizes.length];
                if (i % 64 == 63) {
                    sz = 65536;
                }
                if (sz >= DEFAULT_THRESHOLD) {
                    expectedCompressedCount++;
                }
                expectedBatchBytes += sz;
                byte[] bytes = buildStructuredPacket(sz, 0x51C4_2604_0000L + i * 97L, false);
                ByteBuf direct = PooledByteBufAllocator.DEFAULT.directBuffer(sz, sz);
                direct.writeBytes(bytes);
                templates.add(direct);
            }

            double[] javaMs = new double[MEASURED_PAIRS];
            double[] nativeMs = new double[MEASURED_PAIRS];
            int errors = 0;
            boolean allChecksumsMatched = true;
            long verifiedChecksum = 0L;

            int totalPairs = WARMUP_PAIRS + MEASURED_PAIRS;
            for (int pair = 0; pair < totalPairs; pair++) {
                boolean javaFirst = (pair % 2 == 0);
                PipelinePassResult javaRes;
                PipelinePassResult nativeRes;
                long javaNs;
                long nativeNs;

                if (javaFirst) {
                    long t0 = System.nanoTime();
                    javaRes = runPipelineBatch(templates, true);
                    javaNs = System.nanoTime() - t0;

                    long t1 = System.nanoTime();
                    nativeRes = runPipelineBatch(templates, false);
                    nativeNs = System.nanoTime() - t1;
                } else {
                    long t1 = System.nanoTime();
                    nativeRes = runPipelineBatch(templates, false);
                    nativeNs = System.nanoTime() - t1;

                    long t0 = System.nanoTime();
                    javaRes = runPipelineBatch(templates, true);
                    javaNs = System.nanoTime() - t0;
                }

                if (javaRes.decodedPackets() != BATCH_PACKET_COUNT
                    || nativeRes.decodedPackets() != BATCH_PACKET_COUNT
                    || javaRes.decodedPayloadBytes() != expectedBatchBytes
                    || nativeRes.decodedPayloadBytes() != expectedBatchBytes
                    || javaRes.rollingChecksum() != nativeRes.rollingChecksum()) {
                    errors++;
                    allChecksumsMatched = false;
                } else {
                    verifiedChecksum = nativeRes.rollingChecksum();
                }

                if (pair >= WARMUP_PAIRS) {
                    int idx = pair - WARMUP_PAIRS;
                    javaMs[idx] = javaNs / 1_000_000.0;
                    nativeMs[idx] = nativeNs / 1_000_000.0;
                }
            }

            api.resetAccumulatedStats();
            api.setAccumulateStatsEnabled(true);
            PipelinePassResult statsPass = runPipelineBatch(templates, false);
            AnvilNetworkStatsSnapshot capturedStats = api.accumulatedStats();
            api.setAccumulateStatsEnabled(false);

            if (statsPass.rollingChecksum() != verifiedChecksum
                || capturedStats.framesPrepended() != BATCH_PACKET_COUNT
                || capturedStats.framesDecoded() != BATCH_PACKET_COUNT
                || capturedStats.packetsCompressed() != expectedCompressedCount
                || capturedStats.packetsDecompressed() != expectedCompressedCount
                || capturedStats.payloadBytesProcessed() <= 0L) {
                errors++;
                allChecksumsMatched = false;
            }

            Arrays.sort(javaMs);
            Arrays.sort(nativeMs);
            double medJava = javaMs[MEASURED_PAIRS / 2];
            double medNative = nativeMs[MEASURED_PAIRS / 2];
            double speedup = medJava / Math.max(0.001, medNative);

            NetworkBenchReport report = new NetworkBenchReport(
                loader,
                BATCH_PACKET_COUNT,
                expectedBatchBytes,
                MEASURED_PAIRS,
                errors,
                allChecksumsMatched,
                verifiedChecksum,
                medJava,
                javaMs[0],
                javaMs[MEASURED_PAIRS - 1],
                medNative,
                nativeMs[0],
                nativeMs[MEASURED_PAIRS - 1],
                speedup,
                capturedStats
            );

            Path outPath = Path.of("anvil-bench-network-" + loader + ".json");
            try {
                Files.writeString(outPath, report.toJson(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new AssertionError("Failed writing network benchmark report to " + outPath, e);
            }

            LOGGER.info(
                "NetworkHarnessSuite bench loader={} packets={} bytes={} pairs={} errors={} checksumMatch={} "
                    + "FALLBACK_JAVA={}ms [{}..{}] -> ACTIVE_NATIVE={}ms [{}..{}] ({}x) stats={}",
                loader,
                BATCH_PACKET_COUNT,
                expectedBatchBytes,
                MEASURED_PAIRS,
                errors,
                allChecksumsMatched,
                fmt(medJava),
                fmt(javaMs[0]),
                fmt(javaMs[MEASURED_PAIRS - 1]),
                fmt(medNative),
                fmt(nativeMs[0]),
                fmt(nativeMs[MEASURED_PAIRS - 1]),
                fmt(speedup),
                capturedStats
            );

            if (errors != 0 || !allChecksumsMatched) {
                throw new AssertionError("NetworkHarnessSuite benchmark validation failed: " + report);
            }
        } finally {
            api.setAccumulateStatsEnabled(false);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
            for (ByteBuf buf : templates) {
                buf.release();
            }
        }
    }

    private static Cipher createAesCfb8Cipher(int mode, byte[] keyBytes) {
        try {
            SecretKeySpec key = new SecretKeySpec(keyBytes, "AES");
            Cipher cipher = Cipher.getInstance("AES/CFB8/NoPadding");
            cipher.init(mode, key, new IvParameterSpec(keyBytes));
            return cipher;
        } catch (Exception e) {
            throw new AssertionError("Failed initializing AES/CFB8/NoPadding cipher", e);
        }
    }

    private static PipelinePassResult runPipelineBatch(List<ByteBuf> templates, boolean fallbackJava) {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, fallbackJava);
        EmbeddedChannel outbound = new EmbeddedChannel(
            new Varint21LengthFieldPrepender(),
            new CompressionEncoder(DEFAULT_THRESHOLD)
        );
        outbound.config().setAllocator(PooledByteBufAllocator.DEFAULT);
        EmbeddedChannel inbound = new EmbeddedChannel(
            new Varint21FrameDecoder(null),
            new CompressionDecoder(DEFAULT_THRESHOLD, true)
        );
        inbound.config().setAllocator(PooledByteBufAllocator.DEFAULT);

        long checksum = 0xCBF2_9CE4_8422_2325L;
        long decodedPackets = 0L;
        long decodedBytes = 0L;
        long wireBytes = 0L;

        try {
            for (int i = 0; i < templates.size(); i++) {
                ByteBuf msg = templates.get(i).retainedDuplicate();
                outbound.writeOutbound(msg);
                ByteBuf wire;
                while ((wire = outbound.readOutbound()) != null) {
                    wireBytes += wire.readableBytes();
                    inbound.writeInbound(wire);
                }
                ByteBuf decoded;
                while ((decoded = inbound.readInbound()) != null) {
                    int len = decoded.readableBytes();
                    decodedPackets++;
                    decodedBytes += len;
                    checksum = updateChecksum(checksum, decoded);
                    decoded.release();
                }
            }
            return new PipelinePassResult(checksum, decodedPackets, decodedBytes, wireBytes);
        } finally {
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }

    private static long updateChecksum(long hash, ByteBuf buf) {
        long h = hash;
        int idx = buf.readerIndex();
        int end = idx + buf.readableBytes();
        h = (h ^ (end - idx)) * 0x1000_0000_01B3L;
        while (idx + 8 <= end) {
            h = (h ^ buf.getLongLE(idx)) * 0x1000_0000_01B3L;
            idx += 8;
        }
        while (idx < end) {
            h = (h ^ (buf.getByte(idx) & 0xFFL)) * 0x1000_0000_01B3L;
            idx++;
        }
        return h;
    }

    private static byte[] executeCrossPipeline(
        byte[] payload,
        int threshold,
        boolean validateDecompressed,
        boolean fallbackOutbound,
        boolean fallbackInbound,
        boolean compositeInput
    ) {
        ModuleRegistry registry = ModuleRegistry.global();
        EmbeddedChannel outbound = new EmbeddedChannel(
            new Varint21LengthFieldPrepender(),
            new CompressionEncoder(threshold)
        );
        EmbeddedChannel inbound = new EmbeddedChannel(
            new Varint21FrameDecoder(null),
            new CompressionDecoder(threshold, validateDecompressed)
        );
        try {
            ByteBuf src;
            if (compositeInput && payload.length >= 4) {
                int mid = payload.length / 2;
                CompositeByteBuf comp = Unpooled.compositeBuffer();
                comp.addComponent(true, Unpooled.wrappedBuffer(payload, 0, mid));
                comp.addComponent(true, Unpooled.wrappedBuffer(payload, mid, payload.length - mid));
                src = comp;
            } else {
                src = Unpooled.directBuffer(payload.length);
                src.writeBytes(payload);
            }

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, fallbackOutbound);
            if (!outbound.writeOutbound(src)) {
                throw new AssertionError("Outbound channel produced no message");
            }
            ByteBuf wire = outbound.readOutbound();

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, fallbackInbound);
            if (!inbound.writeInbound(wire)) {
                throw new AssertionError("Inbound channel produced no message");
            }
            ByteBuf decoded = inbound.readInbound();
            byte[] out = new byte[decoded.readableBytes()];
            decoded.readBytes(out);
            decoded.release();
            return out;
        } finally {
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }

    private static byte[] executeSmallCompressedClientMode(byte[] payload) {
        EmbeddedChannel outbound = new EmbeddedChannel(
            new Varint21LengthFieldPrepender(),
            new CompressionEncoder(16)
        );
        EmbeddedChannel inbound = new EmbeddedChannel(
            new Varint21FrameDecoder(null),
            new CompressionDecoder(256, false)
        );
        try {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
            ByteBuf src = Unpooled.directBuffer(payload.length).writeBytes(payload);
            outbound.writeOutbound(src);
            ByteBuf wire = outbound.readOutbound();
            inbound.writeInbound(wire);
            ByteBuf dec = inbound.readInbound();
            byte[] out = new byte[dec.readableBytes()];
            dec.readBytes(out);
            dec.release();
            return out;
        } finally {
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }

    private static long verifyVarint21BoundariesAndBandwidthMonitor() {
        ModuleRegistry registry = ModuleRegistry.global();
        AtomicLong vanillaBytes = new AtomicLong();
        AtomicLong nativeBytes = new AtomicLong();

        BandwidthDebugMonitor vanillaMonitor = new BandwidthDebugMonitor(new LocalSampleLogger(1) {
            @Override
            public void logSample(long sample) {
                vanillaBytes.addAndGet(sample);
            }
        });
        BandwidthDebugMonitor nativeMonitor = new BandwidthDebugMonitor(new LocalSampleLogger(1) {
            @Override
            public void logSample(long sample) {
                nativeBytes.addAndGet(sample);
            }
        });

        int[] boundaries = {1, 127, 128, 16383, 16384, 2097151};
        long checks = 0L;

        for (int len : boundaries) {
            EmbeddedChannel vOut = new EmbeddedChannel(new Varint21LengthFieldPrepender());
            EmbeddedChannel nOut = new EmbeddedChannel(new Varint21LengthFieldPrepender());
            EmbeddedChannel vIn = new EmbeddedChannel(new Varint21FrameDecoder(vanillaMonitor));
            EmbeddedChannel nIn = new EmbeddedChannel(new Varint21FrameDecoder(nativeMonitor));
            try {
                ByteBuf p1 = Unpooled.directBuffer(len);
                p1.writeZero(len);
                p1.setByte(0, 0x3C);
                p1.setByte(len - 1, 0xC3);
                ByteBuf p2 = p1.retainedDuplicate();

                registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, true);
                vOut.writeOutbound(p1);
                ByteBuf vWire = vOut.readOutbound();

                registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
                nOut.writeOutbound(p2);
                ByteBuf nWire = nOut.readOutbound();

                if (vWire.readableBytes() != nWire.readableBytes()) {
                    throw new AssertionError("Varint21 wire size mismatch at len=" + len);
                }

                registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, true);
                vIn.writeInbound(vWire);
                ByteBuf vDec = vIn.readInbound();

                registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
                nIn.writeInbound(nWire);
                ByteBuf nDec = nIn.readInbound();

                if (vDec.readableBytes() != len || nDec.readableBytes() != len
                    || vDec.getByte(0) != nDec.getByte(0)
                    || vDec.getByte(len - 1) != nDec.getByte(len - 1)) {
                    vDec.release();
                    nDec.release();
                    throw new AssertionError("Varint21 boundary payload mismatch at len=" + len);
                }
                vDec.release();
                nDec.release();
                checks++;
            } finally {
                registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
                closeQuietly(vOut);
                closeQuietly(nOut);
                closeQuietly(vIn);
                closeQuietly(nIn);
            }
        }

        vanillaMonitor.tick();
        nativeMonitor.tick();
        if (nativeBytes.get() <= 0L || vanillaBytes.get() != nativeBytes.get()) {
            throw new AssertionError(
                "BandwidthDebugMonitor mismatch: vanilla=" + vanillaBytes.get() + " native=" + nativeBytes.get()
            );
        }

        expectZeroFrameCorrupted(true);
        expectZeroFrameCorrupted(false);
        expectWideVarintCorrupted(true);
        expectWideVarintCorrupted(false);
        expectOversizedPrependRejected(true);
        expectOversizedPrependRejected(false);

        return checks + 4;
    }

    private static void expectZeroFrameCorrupted(boolean fallbackJava) {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, fallbackJava);
        EmbeddedChannel ch = new EmbeddedChannel(new Varint21FrameDecoder(null));
        try {
            boolean threw = false;
            try {
                ch.writeInbound(Unpooled.directBuffer(1).writeByte(0));
            } catch (DecoderException e) {
                threw = (e instanceof CorruptedFrameException) || (e.getCause() instanceof CorruptedFrameException);
            }
            if (!threw) {
                throw new AssertionError("Expected CorruptedFrameException on 0-length frame (fallback=" + fallbackJava + ")");
            }
        } finally {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
            closeQuietly(ch);
        }
    }

    private static void expectWideVarintCorrupted(boolean fallbackJava) {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, fallbackJava);
        EmbeddedChannel ch = new EmbeddedChannel(new Varint21FrameDecoder(null));
        try {
            boolean threw = false;
            try {
                ch.writeInbound(Unpooled.directBuffer(4).writeBytes(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01}));
            } catch (DecoderException e) {
                threw = (e instanceof CorruptedFrameException) || (e.getCause() instanceof CorruptedFrameException);
            }
            if (!threw) {
                throw new AssertionError("Expected CorruptedFrameException on >21-bit varint (fallback=" + fallbackJava + ")");
            }
        } finally {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
            closeQuietly(ch);
        }
    }

    private static void expectOversizedPrependRejected(boolean fallbackJava) {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, fallbackJava);
        EmbeddedChannel ch = new EmbeddedChannel(new Varint21LengthFieldPrepender());
        try {
            boolean threw = false;
            ByteBuf huge = Unpooled.directBuffer(2097152).writeZero(2097152);
            try {
                ch.writeOutbound(huge);
            } catch (EncoderException e) {
                threw = true;
            }
            if (!threw) {
                throw new AssertionError("Expected EncoderException on >=2097152 prepend (fallback=" + fallbackJava + ")");
            }
        } finally {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
            closeQuietly(ch);
        }
    }

    private static long verifyOneByteFragmentedStreamReassembly() {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
        EmbeddedChannel outbound = new EmbeddedChannel(
            new Varint21LengthFieldPrepender(),
            new CompressionEncoder(DEFAULT_THRESHOLD)
        );
        EmbeddedChannel inbound = new EmbeddedChannel(
            new Varint21FrameDecoder(null),
            new CompressionDecoder(DEFAULT_THRESHOLD, true)
        );
        try {
            List<byte[]> expectedPackets = List.of(
                buildStructuredPacket(75, 11L, false),
                buildStructuredPacket(256, 22L, false),
                buildStructuredPacket(1800, 33L, false),
                buildStructuredPacket(16500, 44L, false)
            );
            ByteBuf combinedStream = Unpooled.directBuffer();
            try {
                for (byte[] p : expectedPackets) {
                    outbound.writeOutbound(Unpooled.directBuffer(p.length).writeBytes(p));
                    ByteBuf wire = outbound.readOutbound();
                    combinedStream.writeBytes(wire);
                    wire.release();
                }
                while (combinedStream.isReadable()) {
                    inbound.writeInbound(Unpooled.directBuffer(1).writeByte(combinedStream.readByte()));
                }
            } finally {
                combinedStream.release();
            }

            for (byte[] expected : expectedPackets) {
                ByteBuf decoded = inbound.readInbound();
                if (decoded == null) {
                    throw new AssertionError("Missing reassembled packet from 1-byte stream");
                }
                byte[] actual = new byte[decoded.readableBytes()];
                decoded.readBytes(actual);
                decoded.release();
                if (!Arrays.equals(expected, actual)) {
                    throw new AssertionError("1-byte fragmented stream reassembly content mismatch");
                }
            }
            return expectedPackets.size();
        } finally {
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }

    private static long verifyExceptionParity() {
        for (boolean fallback : List.of(true, false)) {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, fallback);

            EmbeddedChannel encOversize = new EmbeddedChannel(new CompressionEncoder(DEFAULT_THRESHOLD));
            try {
                boolean threw = false;
                try {
                    encOversize.writeOutbound(Unpooled.directBuffer(8388609).writeZero(8388609));
                } catch (EncoderException e) {
                    threw = e.getCause() instanceof IllegalArgumentException;
                }
                if (!threw) {
                    throw new AssertionError("Expected EncoderException(IllegalArgumentException) on >8MiB encode");
                }
            } finally {
                closeQuietly(encOversize);
            }

            EmbeddedChannel decBelow = new EmbeddedChannel(new CompressionDecoder(DEFAULT_THRESHOLD, true));
            try {
                ByteBuf bad = Unpooled.directBuffer(16);
                VarInt.write(bad, 120);
                bad.writeBytes(new byte[]{0x78, 0x01, 0x03, 0x00, 0x00, 0x00, 0x00, 0x01});
                expectDecoderException(decBelow, bad, "below-threshold compressed packet");
            } finally {
                closeQuietly(decBelow);
            }

            EmbeddedChannel decAbove = new EmbeddedChannel(new CompressionDecoder(DEFAULT_THRESHOLD, true));
            try {
                ByteBuf bad = Unpooled.directBuffer(16);
                VarInt.write(bad, 8388609);
                bad.writeBytes(new byte[]{0x78, 0x01, 0x03, 0x00, 0x00, 0x00, 0x00, 0x01});
                expectDecoderException(decAbove, bad, "above-8MiB compressed packet");
            } finally {
                closeQuietly(decAbove);
            }

            EmbeddedChannel decCorrupt = new EmbeddedChannel(new CompressionDecoder(DEFAULT_THRESHOLD, true));
            try {
                ByteBuf bad = Unpooled.directBuffer(16);
                VarInt.write(bad, 512);
                bad.writeBytes(new byte[]{0x78, 0x01, (byte) 0xFF, (byte) 0xFF, 0x12, 0x34, 0x56, 0x78});
                expectDecoderException(decCorrupt, bad, "corrupt deflate bitstream");
            } finally {
                closeQuietly(decCorrupt);
            }
        }
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
        return 8L;
    }

    private static void expectDecoderException(EmbeddedChannel ch, ByteBuf input, String label) {
        boolean threw = false;
        try {
            ch.writeInbound(input);
        } catch (DecoderException e) {
            threw = true;
        }
        if (!threw) {
            throw new AssertionError("Expected DecoderException for " + label);
        }
    }

    private static void verifyNegativeFaultControls(NetworkNative api) {
        byte[] sample = buildStructuredPacket(1024, 0xFA01_7001L, false);

        api.setGlobalFaultMode(NetworkLayouts.ANVIL_NET_FAULT_CORRUPT_ADLER32);
        try {
            boolean failedAgainstVanilla = false;
            try {
                executeCrossPipeline(sample, DEFAULT_THRESHOLD, true, false, true, false);
            } catch (DecoderException expected) {
                failedAgainstVanilla = true;
            }
            if (!failedAgainstVanilla) {
                throw new AssertionError("ANVIL_NET_FAULT_CORRUPT_ADLER32 was NOT caught by Vanilla decoder");
            }

            boolean failedAgainstZig = false;
            try {
                executeCrossPipeline(sample, DEFAULT_THRESHOLD, true, false, false, false);
            } catch (DecoderException expected) {
                failedAgainstZig = true;
            }
            if (!failedAgainstZig) {
                throw new AssertionError("ANVIL_NET_FAULT_CORRUPT_ADLER32 was NOT caught by Zig decoder");
            }
        } finally {
            api.resetGlobalFaultMode();
        }
        if (api.getGlobalFaultMode() != NetworkLayouts.ANVIL_NET_FAULT_NONE) {
            throw new AssertionError("Fault mode did not reset to ANVIL_NET_FAULT_NONE");
        }
        if (!Arrays.equals(sample, executeCrossPipeline(sample, DEFAULT_THRESHOLD, true, false, true, false))) {
            throw new AssertionError("Post-CORRUPT_ADLER32 recovery check failed");
        }

        api.setGlobalFaultMode(NetworkLayouts.ANVIL_NET_FAULT_TRUNCATE_VARINT);
        try {
            boolean failedTruncate = false;
            try {
                byte[] got = executeCrossPipeline(sample, DEFAULT_THRESHOLD, true, true, false, false);
                failedTruncate = !Arrays.equals(sample, got);
            } catch (DecoderException | AssertionError expected) {
                failedTruncate = true;
            }
            if (!failedTruncate) {
                throw new AssertionError("ANVIL_NET_FAULT_TRUNCATE_VARINT did NOT fail frame/decode parity");
            }
        } finally {
            api.resetGlobalFaultMode();
        }
        if (api.getGlobalFaultMode() != NetworkLayouts.ANVIL_NET_FAULT_NONE) {
            throw new AssertionError("Fault mode did not reset after TRUNCATE_VARINT");
        }
        if (!Arrays.equals(sample, executeCrossPipeline(sample, DEFAULT_THRESHOLD, true, true, false, false))) {
            throw new AssertionError("Post-TRUNCATE_VARINT recovery check failed");
        }
    }

    private static byte[] buildStructuredPacket(int size, long seed, boolean highEntropy) {
        byte[] out = new byte[size];
        Random rng = new Random(seed);
        if (highEntropy) {
            rng.nextBytes(out);
            return out;
        }
        byte[] tag = "minecraft:chunk_section_blocks_update".getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < size; i++) {
            int mod = i & 31;
            if (mod < 8) {
                out[i] = (byte) ((i >>> 5) & 0x1F);
            } else if (mod < 16) {
                out[i] = 0;
            } else if (mod < 26) {
                out[i] = tag[i % tag.length];
            } else {
                out[i] = (byte) rng.nextInt(256);
            }
        }
        return out;
    }

    private static void closeQuietly(EmbeddedChannel ch) {
        try {
            ch.finishAndReleaseAll();
        } catch (RuntimeException ignored) {
            ch.releaseInbound();
            ch.releaseOutbound();
        }
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }

    private static long verifyEncryptedZeroCopyPipelineAndWireSize() {
        long checks = 0L;
        byte[] key = new byte[16];
        for (int i = 0; i < 16; i++) {
            key[i] = (byte) (0x5C ^ (i * 19));
        }

        ModuleRegistry registry = ModuleRegistry.global();
        String prevFallbackProp = System.getProperty("anvil.forceJavaFallback");
        try {
            System.clearProperty("anvil.forceJavaFallback");
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);

            EmbeddedChannel directEnc = new EmbeddedChannel(new CipherEncoder(createAesCfb8Cipher(Cipher.ENCRYPT_MODE, key)));
            directEnc.config().setAllocator(PooledByteBufAllocator.DEFAULT);
            EmbeddedChannel directDec = new EmbeddedChannel(new CipherDecoder(createAesCfb8Cipher(Cipher.DECRYPT_MODE, key)));
            directDec.config().setAllocator(PooledByteBufAllocator.DEFAULT);
            try {
                ByteBuf emptyMsg = PooledByteBufAllocator.DEFAULT.directBuffer(0);
                directEnc.writeOutbound(emptyMsg);
                ByteBuf emptyWire = directEnc.readOutbound();
                if (emptyWire != null) {
                    if (emptyWire.readableBytes() != 0) {
                        emptyWire.release();
                        throw new AssertionError("Expected 0 encrypted bytes for empty buffer");
                    }
                    directDec.writeInbound(emptyWire);
                    ByteBuf emptyOut = directDec.readInbound();
                    if (emptyOut != null) {
                        if (emptyOut.readableBytes() != 0) {
                            emptyOut.release();
                            throw new AssertionError("Expected 0 decrypted bytes for empty buffer");
                        }
                        emptyOut.release();
                    }
                }
                checks++;

                byte[] probe = buildStructuredPacket(512, 0xC1F8L, false);
                directEnc.writeOutbound(PooledByteBufAllocator.DEFAULT.directBuffer(probe.length).writeBytes(probe));
                ByteBuf ctext = directEnc.readOutbound();
                directDec.writeInbound(ctext);
                ByteBuf ptextBuf = directDec.readInbound();
                if (!ptextBuf.isDirect()) {
                    ptextBuf.release();
                    throw new AssertionError("Expected CipherBaseMixin.decipher to emit direct ByteBuf when active");
                }
                byte[] actual = new byte[ptextBuf.readableBytes()];
                ptextBuf.readBytes(actual);
                ptextBuf.release();
                if (!Arrays.equals(probe, actual)) {
                    throw new AssertionError("CipherBaseMixin direct ByteBuf round-trip mismatch");
                }
                checks++;
            } finally {
                closeQuietly(directEnc);
                closeQuietly(directDec);
            }

            System.setProperty("anvil.forceJavaFallback", "true");
            EmbeddedChannel fbEnc = new EmbeddedChannel(new CipherEncoder(createAesCfb8Cipher(Cipher.ENCRYPT_MODE, key)));
            fbEnc.config().setAllocator(PooledByteBufAllocator.DEFAULT);
            EmbeddedChannel fbDec = new EmbeddedChannel(new CipherDecoder(createAesCfb8Cipher(Cipher.DECRYPT_MODE, key)));
            fbDec.config().setAllocator(PooledByteBufAllocator.DEFAULT);
            try {
                byte[] probe = buildStructuredPacket(512, 0xFA11L, false);
                fbEnc.writeOutbound(PooledByteBufAllocator.DEFAULT.directBuffer(probe.length).writeBytes(probe));
                ByteBuf ctext = fbEnc.readOutbound();
                fbDec.writeInbound(ctext);
                ByteBuf ptextBuf = fbDec.readInbound();
                if (ptextBuf.isDirect()) {
                    ptextBuf.release();
                    throw new AssertionError("Expected Vanilla CipherBase heapBuffer fallback under -Danvil.forceJavaFallback=true");
                }
                byte[] actual = new byte[ptextBuf.readableBytes()];
                ptextBuf.readBytes(actual);
                ptextBuf.release();
                if (!Arrays.equals(probe, actual)) {
                    throw new AssertionError("Fallback CipherBase round-trip mismatch");
                }
                checks++;
            } finally {
                closeQuietly(fbEnc);
                closeQuietly(fbDec);
                System.clearProperty("anvil.forceJavaFallback");
            }

            int[] sizes = {1, 64, 128, 255, 256, 1024, 16384, 65536};
            for (int sz : sizes) {
                byte[] expected = buildStructuredPacket(sz, 0xAE5_2604L + sz, false);
                if (!Arrays.equals(expected, executeEncryptedCrossPipeline(expected, key, false, true, false))) {
                    throw new AssertionError("Encrypted Anvil -> Vanilla mismatch at size=" + sz);
                }
                if (!Arrays.equals(expected, executeEncryptedCrossPipeline(expected, key, true, false, false))) {
                    throw new AssertionError("Encrypted Vanilla -> Anvil mismatch at size=" + sz);
                }
                if (!Arrays.equals(expected, executeEncryptedCrossPipeline(expected, key, false, false, false))) {
                    throw new AssertionError("Encrypted Anvil -> Anvil direct mismatch at size=" + sz);
                }
                if (!Arrays.equals(expected, executeEncryptedCrossPipeline(expected, key, false, false, true))) {
                    throw new AssertionError("Encrypted Anvil -> Anvil composite mismatch at size=" + sz);
                }
                checks += 4;
            }

            checks += verifyEncryptedFragmentedStream(key);

            byte[] chunk64k = buildStructuredPacket(65536, 0x6400_2604L, false);
            int vanillaWire = measureCompressedWireSize(chunk64k, true);
            int nativeWire = measureCompressedWireSize(chunk64k, false);
            if (nativeWire > (int) (vanillaWire * 1.03)) {
                throw new AssertionError(
                    "Dynamic Huffman 64KB wire bloat detected: native=" + nativeWire + " vs vanilla=" + vanillaWire
                );
            }
            checks++;
            return checks;
        } finally {
            if (prevFallbackProp == null) {
                System.clearProperty("anvil.forceJavaFallback");
            } else {
                System.setProperty("anvil.forceJavaFallback", prevFallbackProp);
            }
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
        }
    }

    private static int measureCompressedWireSize(byte[] payload, boolean fallbackJava) {
        ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, fallbackJava);
        EmbeddedChannel ch = new EmbeddedChannel(new CompressionEncoder(DEFAULT_THRESHOLD));
        ch.config().setAllocator(PooledByteBufAllocator.DEFAULT);
        try {
            ch.writeOutbound(PooledByteBufAllocator.DEFAULT.directBuffer(payload.length).writeBytes(payload));
            ByteBuf wire = ch.readOutbound();
            int bytes = wire.readableBytes();
            wire.release();
            return bytes;
        } finally {
            ModuleRegistry.global().setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
            closeQuietly(ch);
        }
    }

    private static byte[] executeEncryptedCrossPipeline(
        byte[] payload,
        byte[] key,
        boolean fallbackOut,
        boolean fallbackIn,
        boolean compositeInput
    ) {
        ModuleRegistry registry = ModuleRegistry.global();
        EmbeddedChannel outbound = new EmbeddedChannel(
            new CipherEncoder(createAesCfb8Cipher(Cipher.ENCRYPT_MODE, key)),
            new Varint21LengthFieldPrepender(),
            new CompressionEncoder(DEFAULT_THRESHOLD)
        );
        outbound.config().setAllocator(PooledByteBufAllocator.DEFAULT);
        EmbeddedChannel inbound = new EmbeddedChannel(
            new CipherDecoder(createAesCfb8Cipher(Cipher.DECRYPT_MODE, key)),
            new Varint21FrameDecoder(null),
            new CompressionDecoder(DEFAULT_THRESHOLD, true)
        );
        inbound.config().setAllocator(PooledByteBufAllocator.DEFAULT);
        try {
            ByteBuf src;
            if (compositeInput && payload.length >= 4) {
                int mid = payload.length / 2;
                CompositeByteBuf comp = Unpooled.compositeBuffer();
                comp.addComponent(true, Unpooled.directBuffer(mid).writeBytes(payload, 0, mid));
                comp.addComponent(true, Unpooled.directBuffer(payload.length - mid).writeBytes(payload, mid, payload.length - mid));
                src = comp;
            } else {
                src = PooledByteBufAllocator.DEFAULT.directBuffer(payload.length).writeBytes(payload);
            }
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, fallbackOut);
            outbound.writeOutbound(src);
            ByteBuf wire = outbound.readOutbound();

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, fallbackIn);
            inbound.writeInbound(wire);
            ByteBuf decoded = inbound.readInbound();
            byte[] out = new byte[decoded.readableBytes()];
            decoded.readBytes(out);
            decoded.release();
            return out;
        } finally {
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.NETWORK_CODEC, false);
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }

    private static long verifyEncryptedFragmentedStream(byte[] key) {
        EmbeddedChannel outbound = new EmbeddedChannel(
            new CipherEncoder(createAesCfb8Cipher(Cipher.ENCRYPT_MODE, key)),
            new Varint21LengthFieldPrepender(),
            new CompressionEncoder(DEFAULT_THRESHOLD)
        );
        outbound.config().setAllocator(PooledByteBufAllocator.DEFAULT);
        EmbeddedChannel inbound = new EmbeddedChannel(
            new CipherDecoder(createAesCfb8Cipher(Cipher.DECRYPT_MODE, key)),
            new Varint21FrameDecoder(null),
            new CompressionDecoder(DEFAULT_THRESHOLD, true)
        );
        inbound.config().setAllocator(PooledByteBufAllocator.DEFAULT);

        List<byte[]> packets = List.of(
            buildStructuredPacket(84, 0x7101L, false),
            buildStructuredPacket(640, 0x7202L, false),
            buildStructuredPacket(12288, 0x7303L, false)
        );
        ByteBuf stream = Unpooled.directBuffer();
        try {
            for (byte[] p : packets) {
                outbound.writeOutbound(PooledByteBufAllocator.DEFAULT.directBuffer(p.length).writeBytes(p));
                ByteBuf wire;
                while ((wire = outbound.readOutbound()) != null) {
                    stream.writeBytes(wire);
                    wire.release();
                }
            }
            int[] steps = {1, 2, 5, 1, 19, 61, 199};
            int idx = 0;
            while (stream.isReadable()) {
                int take = Math.min(stream.readableBytes(), steps[idx % steps.length]);
                idx++;
                ByteBuf frag = PooledByteBufAllocator.DEFAULT.directBuffer(take);
                stream.readBytes(frag, take);
                inbound.writeInbound(frag);
            }
            for (byte[] expected : packets) {
                ByteBuf got = inbound.readInbound();
                byte[] actual = new byte[got.readableBytes()];
                got.readBytes(actual);
                got.release();
                if (!Arrays.equals(expected, actual)) {
                    throw new AssertionError("Fragmented encrypted stream reassembly mismatch");
                }
            }
            return packets.size();
        } finally {
            stream.release();
            closeQuietly(outbound);
            closeQuietly(inbound);
        }
    }
}
