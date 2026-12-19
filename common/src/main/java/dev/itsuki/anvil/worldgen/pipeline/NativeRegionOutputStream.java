package dev.itsuki.anvil.worldgen.pipeline;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.network.NetworkLayouts;
import dev.itsuki.anvil.network.NetworkNative;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Cleaner;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.DeflaterOutputStream;

public final class NativeRegionOutputStream extends OutputStream {
    private static final int INITIAL_BUFFER_BYTES = 8192;
    private static final LongAdder CHUNKS_COMPRESSED = new LongAdder();
    private static final Cleaner DEFLATER_CLEANER = Cleaner.create();

    private static final class ThreadDeflater {
        final NetworkNative api;
        final long engineAddress;
        final long deflaterAddress;

        ThreadDeflater(NetworkNative api, long engineAddress, long deflaterAddress) {
            this.api = api;
            this.engineAddress = engineAddress;
            this.deflaterAddress = deflaterAddress;
            DEFLATER_CLEANER.register(this, () -> {
                if (deflaterAddress != 0L) {
                    api.destroyDeflater(MemorySegment.ofAddress(deflaterAddress));
                }
            });
        }
    }

    private static final ThreadLocal<ThreadDeflater> THREAD_DEFLATER = new ThreadLocal<>();

    private final OutputStream delegate;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(INITIAL_BUFFER_BYTES);
    private boolean closed;

    private NativeRegionOutputStream(OutputStream delegate) {
        this.delegate = delegate;
    }

    private static MemorySegment acquireDeflater(NetworkNative api, long engineAddress) {
        ThreadDeflater cached = THREAD_DEFLATER.get();
        if (cached != null && cached.api == api && cached.engineAddress == engineAddress && cached.deflaterAddress != 0L) {
            return MemorySegment.ofAddress(cached.deflaterAddress);
        }
        MemorySegment deflater = api.createDeflater(
            MemorySegment.ofAddress(engineAddress),
            NetworkLayouts.ANVIL_NET_FAULT_NONE
        );
        if (deflater != null && deflater.address() != 0L) {
            THREAD_DEFLATER.set(new ThreadDeflater(api, engineAddress, deflater.address()));
        }
        return deflater;
    }

    public static OutputStream wrap(OutputStream delegate) {
        if (!AnvilConfigHolder.get().nativeRegionCompression()) {
            return new BufferedOutputStream(new DeflaterOutputStream(delegate));
        }
        NetworkNative api = NetworkNative.global();
        long engineAddress = AnvilBootstrap.engineHandle();
        if (api == null || engineAddress == 0L || !ModuleRegistry.isModuleActive(AnvilModuleId.NETWORK_CODEC)) {
            return new BufferedOutputStream(new DeflaterOutputStream(delegate));
        }
        return new NativeRegionOutputStream(delegate);
    }

    public static long chunksCompressedCount() {
        return CHUNKS_COMPRESSED.sum();
    }

    @Override
    public void write(int b) {
        buffer.write(b);
    }

    @Override
    public void write(byte[] b, int off, int len) {
        buffer.write(b, off, len);
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        byte[] raw = buffer.toByteArray();
        NetworkNative api = NetworkNative.global();
        long engineAddress = AnvilBootstrap.engineHandle();
        if (api != null
            && engineAddress != 0L
            && ModuleRegistry.isModuleActive(AnvilModuleId.NETWORK_CODEC)
            && raw.length <= NetworkLayouts.ANVIL_NET_MAX_UNCOMPRESSED_LEN) {
            int maxCompressed = NetworkNative.maxCompressedBound(raw.length);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment deflater = acquireDeflater(api, engineAddress);
                if (deflater != null && deflater.address() != 0L) {
                    MemorySegment srcSeg = arena.allocate(Math.max(1, raw.length), 8L);
                    if (raw.length > 0) {
                        MemorySegment.copy(raw, 0, srcSeg, ValueLayout.JAVA_BYTE, 0L, raw.length);
                    }
                    MemorySegment dstSeg = arena.allocate(Math.max(1, maxCompressed), 8L);
                    int written = api.zlibCompressRaw(
                        deflater,
                        srcSeg,
                        raw.length,
                        dstSeg,
                        maxCompressed,
                        NetworkNative.threadScratch(),
                        false
                    );
                    byte[] outBytes = new byte[written];
                    if (written > 0) {
                        MemorySegment.copy(dstSeg, ValueLayout.JAVA_BYTE, 0L, outBytes, 0, written);
                    }
                    delegate.write(outBytes, 0, written);
                    CHUNKS_COMPRESSED.increment();
                    delegate.close();
                    return;
                }
            } catch (RuntimeException ignored) {
            }
        }
        try (DeflaterOutputStream fallback = new DeflaterOutputStream(delegate)) {
            fallback.write(raw);
        }
    }
}
