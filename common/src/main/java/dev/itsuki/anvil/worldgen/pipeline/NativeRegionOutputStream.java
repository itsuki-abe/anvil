package dev.itsuki.anvil.worldgen.pipeline;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.network.NetworkLayouts;
import dev.itsuki.anvil.network.NetworkNative;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.DeflaterOutputStream;

public final class NativeRegionOutputStream extends OutputStream {
    private static final int INITIAL_BUFFER_BYTES = 8192;
    private static final LongAdder CHUNKS_COMPRESSED = new LongAdder();
    private static final Object ENGINE_LOCK = new Object();
    private static volatile long regionEngineAddress;

    private final OutputStream delegate;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(INITIAL_BUFFER_BYTES);
    private boolean closed;

    private NativeRegionOutputStream(OutputStream delegate) {
        this.delegate = delegate;
    }

    private static long regionEngineHandle() {
        long addr = regionEngineAddress;
        if (addr != 0L) {
            return addr;
        }
        synchronized (ENGINE_LOCK) {
            if (regionEngineAddress != 0L) {
                return regionEngineAddress;
            }
            SymbolLookup lookup = AnvilBootstrap.symbolLookup();
            if (lookup == null) {
                return 0L;
            }
            try {
                AnvilNative core = AnvilNative.bind(lookup);
                MemorySegment engine = core.createEngine(0L);
                regionEngineAddress = engine.address();
                return regionEngineAddress;
            } catch (RuntimeException ignored) {
                return 0L;
            }
        }
    }

    public static OutputStream wrap(OutputStream delegate) {
        if (!AnvilConfigHolder.get().nativeRegionCompression()) {
            return new BufferedOutputStream(new DeflaterOutputStream(delegate));
        }
        NetworkNative api = NetworkNative.global();
        long engineAddress = regionEngineHandle();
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
        long engineAddress = regionEngineHandle();
        if (api != null
            && engineAddress != 0L
            && raw.length <= NetworkLayouts.ANVIL_NET_MAX_UNCOMPRESSED_LEN) {
            int maxCompressed = NetworkNative.maxCompressedBound(raw.length);
            MemorySegment deflater = MemorySegment.NULL;
            try (Arena arena = Arena.ofConfined()) {
                deflater = api.createDeflater(
                    MemorySegment.ofAddress(engineAddress),
                    NetworkLayouts.ANVIL_NET_FAULT_NONE
                );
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
            } catch (RuntimeException ignored) {
            } finally {
                if (deflater != null && deflater.address() != 0L) {
                    api.destroyDeflater(deflater);
                }
            }
        }
        try (DeflaterOutputStream fallback = new DeflaterOutputStream(delegate)) {
            fallback.write(raw);
        }
    }
}
