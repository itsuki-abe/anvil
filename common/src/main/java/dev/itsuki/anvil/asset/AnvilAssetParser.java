package dev.itsuki.anvil.asset;

import com.google.gson.JsonElement;
import com.google.gson.JsonIOException;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.io.ByteArrayInputStream;
import java.io.CharArrayReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.util.StrictJsonParser;

public final class AnvilAssetParser {
    private static final int INITIAL_BYTE_CAP = 16_384;
    private static final int INITIAL_CHAR_CAP = 16_384;
    private static final int INITIAL_TAPE_CAP = 8_192;
    private static final int INITIAL_STR_CAP = 4_096;
    private static final int MAX_RETAINED_SCRATCH_BYTES = 2 * 1024 * 1024;

    private static volatile int faultMode = AssetLayouts.ANVIL_ASSET_FAULT_NONE;

    private static final ThreadLocal<Boolean> IN_VANILLA_FALLBACK = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ConcurrentLinkedQueue<ThreadStats> REGISTERED_STATS = new ConcurrentLinkedQueue<>();
    private static final ThreadLocal<ThreadScratch> SCRATCH =
        ThreadLocal.withInitial(() -> new ThreadScratch(REGISTERED_STATS));

    private static final class ThreadStats {
        private static final VarHandle VH_DOCS;
        private static final VarHandle VH_BYTES;
        private static final VarHandle VH_TOKENS;
        private static final VarHandle VH_UNESC;

        static {
            try {
                MethodHandles.Lookup l = MethodHandles.lookup();
                VH_DOCS = l.findVarHandle(ThreadStats.class, "documentsParsed", long.class);
                VH_BYTES = l.findVarHandle(ThreadStats.class, "bytesScanned", long.class);
                VH_TOKENS = l.findVarHandle(ThreadStats.class, "tokensEmitted", long.class);
                VH_UNESC = l.findVarHandle(ThreadStats.class, "stringsUnescaped", long.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        @SuppressWarnings("unused")
        private long documentsParsed;
        @SuppressWarnings("unused")
        private long bytesScanned;
        @SuppressWarnings("unused")
        private long tokensEmitted;
        @SuppressWarnings("unused")
        private long stringsUnescaped;

        void recordLocal(long docs, long bytes, long tokens, long unesc) {
            VH_DOCS.setOpaque(this, (long) VH_DOCS.getOpaque(this) + docs);
            VH_BYTES.setOpaque(this, (long) VH_BYTES.getOpaque(this) + bytes);
            VH_TOKENS.setOpaque(this, (long) VH_TOKENS.getOpaque(this) + tokens);
            VH_UNESC.setOpaque(this, (long) VH_UNESC.getOpaque(this) + unesc);
        }

        long docs() {
            return (long) VH_DOCS.getAcquire(this);
        }

        long bytes() {
            return (long) VH_BYTES.getAcquire(this);
        }

        long tokens() {
            return (long) VH_TOKENS.getAcquire(this);
        }

        long unesc() {
            return (long) VH_UNESC.getAcquire(this);
        }

        void reset() {
            VH_DOCS.setRelease(this, 0L);
            VH_BYTES.setRelease(this, 0L);
            VH_TOKENS.setRelease(this, 0L);
            VH_UNESC.setRelease(this, 0L);
        }
    }

    private static final class ThreadScratch {
        final Arena autoArena = Arena.ofAuto();
        final MemorySegment cfgSeg;
        final MemorySegment outTapeLenSeg;
        final MemorySegment outStrLenSeg;
        final MemorySegment outStatsSeg;

        byte[] utf8Buf = new byte[INITIAL_BYTE_CAP];
        char[] charBuf = new char[INITIAL_CHAR_CAP];
        long[] tapeBuf = new long[INITIAL_TAPE_CAP];
        byte[] strBuf = new byte[INITIAL_STR_CAP];

        MemorySegment inputSeg;
        MemorySegment tapeSeg;
        MemorySegment strSeg;
        int tapeCap = INITIAL_TAPE_CAP;
        int strCap = INITIAL_STR_CAP;
        int lastFaultMode = -1;

        final AnvilJsonTapeMaterializer.Utf8SliceCache keyCache =
            new AnvilJsonTapeMaterializer.Utf8SliceCache(128, 48);
        final AnvilJsonTapeMaterializer.Utf8SliceCache valueCache =
            new AnvilJsonTapeMaterializer.Utf8SliceCache(256, 40);
        final JsonElement[] containerStack = new JsonElement[AssetLayouts.DEFAULT_MAX_DEPTH + 1];
        final boolean[] isObjectStack = new boolean[AssetLayouts.DEFAULT_MAX_DEPTH + 1];
        final ThreadStats stats = new ThreadStats();

        ThreadScratch(ConcurrentLinkedQueue<ThreadStats> registry) {
            this.cfgSeg = autoArena.allocate(AssetLayouts.JSON_PARSE_CONFIG_LAYOUT);
            this.cfgSeg.set(ValueLayout.JAVA_INT, 0L, AssetLayouts.DEFAULT_MAX_DEPTH);
            this.cfgSeg.set(ValueLayout.JAVA_INT, 4L, AssetLayouts.ANVIL_ASSET_FAULT_NONE);
            this.cfgSeg.set(ValueLayout.JAVA_LONG, 8L, 0L);
            this.lastFaultMode = AssetLayouts.ANVIL_ASSET_FAULT_NONE;
            this.outTapeLenSeg = autoArena.allocate(ValueLayout.JAVA_INT);
            this.outStrLenSeg = autoArena.allocate(ValueLayout.JAVA_INT);
            this.outStatsSeg = autoArena.allocate(AssetLayouts.ASSET_STATS_LAYOUT);
            this.inputSeg = autoArena.allocate(INITIAL_BYTE_CAP, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            this.tapeSeg = autoArena.allocate((long) INITIAL_TAPE_CAP * Long.BYTES, Long.BYTES);
            this.strSeg = autoArena.allocate(INITIAL_STR_CAP, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            registry.add(this.stats);
        }

        void syncFaultMode(int activeFaultMode) {
            if (lastFaultMode != activeFaultMode) {
                cfgSeg.set(ValueLayout.JAVA_INT, 4L, activeFaultMode);
                lastFaultMode = activeFaultMode;
            }
        }

        void ensureUtf8Buf(int needed) {
            if (utf8Buf.length < needed) {
                utf8Buf = Arrays.copyOf(utf8Buf, nextCap(utf8Buf.length, needed));
            }
        }

        void ensureCharBuf(int needed) {
            if (charBuf.length < needed) {
                charBuf = Arrays.copyOf(charBuf, nextCap(charBuf.length, needed));
            }
        }

        MemorySegment acquireInputSeg(int needed, Arena tempArena) {
            if (needed <= inputSeg.byteSize()) {
                return inputSeg;
            }
            int grown = nextCap((int) inputSeg.byteSize(), needed);
            if (grown <= MAX_RETAINED_SCRATCH_BYTES) {
                inputSeg = autoArena.allocate(grown, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
                return inputSeg;
            }
            return tempArena.allocate(needed, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
        }

        MemorySegment acquireTapeSeg(int neededWords, Arena tempArena) {
            if (neededWords <= tapeCap) {
                return tapeSeg;
            }
            int grown = nextCap(tapeCap, neededWords);
            if ((long) grown * Long.BYTES <= MAX_RETAINED_SCRATCH_BYTES) {
                tapeSeg = autoArena.allocate((long) grown * Long.BYTES, Long.BYTES);
                tapeBuf = new long[grown];
                tapeCap = grown;
                return tapeSeg;
            }
            return tempArena.allocate((long) neededWords * Long.BYTES, Long.BYTES);
        }

        MemorySegment acquireStrSeg(int neededBytes, Arena tempArena) {
            if (neededBytes <= strCap) {
                return strSeg;
            }
            int grown = nextCap(strCap, neededBytes);
            if (grown <= MAX_RETAINED_SCRATCH_BYTES) {
                strSeg = autoArena.allocate(grown, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
                strBuf = new byte[grown];
                strCap = grown;
                return strSeg;
            }
            return tempArena.allocate(neededBytes, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
        }

        private static int nextCap(int current, int needed) {
            int cap = Math.max(64, current);
            while (cap < needed && cap > 0) {
                cap <<= 1;
            }
            return cap < needed ? needed : cap;
        }
    }

    private AnvilAssetParser() {}

    public static boolean isInVanillaFallback() {
        return Boolean.TRUE.equals(IN_VANILLA_FALLBACK.get());
    }

    public static void setFaultMode(int mode) {
        if (mode < AssetLayouts.ANVIL_ASSET_FAULT_NONE || mode > AssetLayouts.ANVIL_ASSET_FAULT_SKIP_STRING_UNESCAPE) {
            throw new IllegalArgumentException("Invalid asset fault mode: " + mode);
        }
        faultMode = mode;
    }

    public static int faultMode() {
        return faultMode;
    }

    public static AnvilAssetStatsSnapshot snapshotStats() {
        long docs = 0L;
        long bytes = 0L;
        long tokens = 0L;
        long unesc = 0L;
        for (ThreadStats s : REGISTERED_STATS) {
            docs += s.docs();
            bytes += s.bytes();
            tokens += s.tokens();
            unesc += s.unesc();
        }
        return new AnvilAssetStatsSnapshot(docs, bytes, tokens, unesc);
    }

    public static void resetStats() {
        for (ThreadStats s : REGISTERED_STATS) {
            s.reset();
        }
    }

    public static JsonElement tryParseHookedString(String json) {
        if (json == null || isInVanillaFallback()) {
            return null;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.ASSET_STARTUP)) {
            return null;
        }
        AssetNative nativeApi = AssetNative.globalOrNull();
        if (nativeApi == null) {
            return null;
        }
        return parseStringWithNative(nativeApi, json, faultMode);
    }

    public static JsonElement tryParseHookedReader(Reader reader) {
        if (reader == null || isInVanillaFallback()) {
            return null;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.ASSET_STARTUP)) {
            return null;
        }
        AssetNative nativeApi = AssetNative.globalOrNull();
        if (nativeApi == null) {
            return null;
        }
        return parseReaderWithNative(nativeApi, reader, faultMode);
    }

    public static JsonElement parseStringDirect(AssetNative nativeApi, String json, int activeFaultMode) {
        if (json == null) {
            return invokeVanillaStringFallback(null);
        }
        JsonElement fast = parseStringWithNative(nativeApi, json, activeFaultMode);
        if (fast != null) {
            return fast;
        }
        return invokeVanillaStringFallback(json);
    }

    public static JsonElement parseReaderDirect(AssetNative nativeApi, Reader reader, int activeFaultMode) {
        if (reader == null) {
            return invokeVanillaReaderFallback(null);
        }
        return parseReaderWithNative(nativeApi, reader, activeFaultMode);
    }

    private static JsonElement parseStringWithNative(AssetNative nativeApi, String json, int activeFaultMode) {
        int charLen = json.length();
        if (charLen == 0) {
            return null;
        }
        ThreadScratch scratch = SCRATCH.get();
        scratch.ensureCharBuf(charLen);
        json.getChars(0, charLen, scratch.charBuf, 0);
        int utf8Len = encodeCharsToUtf8(scratch, charLen);
        if (utf8Len <= 0) {
            return null;
        }
        return executeNativeTapeParse(nativeApi, scratch, utf8Len, activeFaultMode);
    }

    private static JsonElement parseReaderWithNative(AssetNative nativeApi, Reader reader, int activeFaultMode) {
        ThreadScratch scratch = SCRATCH.get();
        if (reader instanceof AnvilUtf8ResourceReader utf8ResourceReader) {
            InputStream rawStream = utf8ResourceReader.takeRawStreamIfUntouched();
            if (rawStream != null) {
                int utf8Len = drainInputStream(scratch, rawStream);
                if (utf8Len > 0) {
                    JsonElement parsed = executeNativeTapeParse(nativeApi, scratch, utf8Len, activeFaultMode);
                    if (parsed != null) {
                        return parsed;
                    }
                }
                byte[] copy = Arrays.copyOf(scratch.utf8Buf, utf8Len);
                return invokeVanillaReaderFallback(
                    new InputStreamReader(new ByteArrayInputStream(copy), StandardCharsets.UTF_8)
                );
            }
        }

        int charLen = drainReader(scratch, reader);
        if (charLen > 0) {
            int utf8Len = encodeCharsToUtf8(scratch, charLen);
            if (utf8Len > 0) {
                JsonElement parsed = executeNativeTapeParse(nativeApi, scratch, utf8Len, activeFaultMode);
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        char[] copy = Arrays.copyOf(scratch.charBuf, charLen);
        return invokeVanillaReaderFallback(new CharArrayReader(copy));
    }

    private static int drainInputStream(ThreadScratch scratch, InputStream in) {
        int total = 0;
        try {
            while (true) {
                if (total == scratch.utf8Buf.length) {
                    scratch.ensureUtf8Buf(total + (total >> 1) + 4096);
                }
                int n = in.read(scratch.utf8Buf, total, scratch.utf8Buf.length - total);
                if (n < 0) {
                    return total;
                }
                total += n;
            }
        } catch (IOException e) {
            throw new JsonIOException(e);
        }
    }

    private static int drainReader(ThreadScratch scratch, Reader reader) {
        int total = 0;
        try {
            while (true) {
                if (total == scratch.charBuf.length) {
                    scratch.ensureCharBuf(total + (total >> 1) + 4096);
                }
                int n = reader.read(scratch.charBuf, total, scratch.charBuf.length - total);
                if (n < 0) {
                    return total;
                }
                total += n;
            }
        } catch (IOException e) {
            throw new JsonIOException(e);
        }
    }

    private static int encodeCharsToUtf8(ThreadScratch scratch, int charLen) {
        scratch.ensureUtf8Buf(charLen);
        char[] chars = scratch.charBuf;
        byte[] out = scratch.utf8Buf;
        int i = 0;
        while (i < charLen) {
            char c = chars[i];
            if (c >= 0x80) {
                break;
            }
            out[i] = (byte) c;
            i++;
        }
        if (i == charLen) {
            return charLen;
        }

        long maxNeeded = (long) i + (long) (charLen - i) * 3L;
        if (maxNeeded > Integer.MAX_VALUE - 8) {
            return -1;
        }
        scratch.ensureUtf8Buf((int) maxNeeded);
        out = scratch.utf8Buf;
        int w = i;
        while (i < charLen) {
            char c = chars[i++];
            if (c < 0x80) {
                out[w++] = (byte) c;
            } else if (c < 0x800) {
                out[w++] = (byte) (0xC0 | (c >>> 6));
                out[w++] = (byte) (0x80 | (c & 0x3F));
            } else if (c >= 0xD800 && c <= 0xDBFF) {
                if (i >= charLen) {
                    return -1;
                }
                char low = chars[i];
                if (low < 0xDC00 || low > 0xDFFF) {
                    return -1;
                }
                i++;
                int cp = 0x10000 + (((c - 0xD800) << 10) | (low - 0xDC00));
                out[w++] = (byte) (0xF0 | (cp >>> 18));
                out[w++] = (byte) (0x80 | ((cp >>> 12) & 0x3F));
                out[w++] = (byte) (0x80 | ((cp >>> 6) & 0x3F));
                out[w++] = (byte) (0x80 | (cp & 0x3F));
            } else if (c >= 0xDC00 && c <= 0xDFFF) {
                return -1;
            } else {
                out[w++] = (byte) (0xE0 | (c >>> 12));
                out[w++] = (byte) (0x80 | ((c >>> 6) & 0x3F));
                out[w++] = (byte) (0x80 | (c & 0x3F));
            }
        }
        return w;
    }

    private static JsonElement executeNativeTapeParse(
        AssetNative nativeApi,
        ThreadScratch scratch,
        int utf8Len,
        int activeFaultMode
    ) {
        boolean needsTempArena = utf8Len > MAX_RETAINED_SCRATCH_BYTES
            || (long) (utf8Len + 4) * Long.BYTES > MAX_RETAINED_SCRATCH_BYTES;

        try (Arena tempArena = needsTempArena ? Arena.ofConfined() : null) {
            MemorySegment inSeg = scratch.acquireInputSeg(utf8Len, tempArena);
            MemorySegment.copy(scratch.utf8Buf, 0, inSeg, ValueLayout.JAVA_BYTE, 0L, utf8Len);
            scratch.syncFaultMode(activeFaultMode);

            int reqTapeWords = Math.max(scratch.tapeCap, Math.min(utf8Len + 4, INITIAL_TAPE_CAP));
            int reqStrBytes = Math.max(scratch.strCap, INITIAL_STR_CAP);

            while (true) {
                MemorySegment tSeg = scratch.acquireTapeSeg(reqTapeWords, tempArena);
                int effectiveTapeCap = (int) (tSeg.byteSize() / Long.BYTES);
                MemorySegment sSeg = scratch.acquireStrSeg(reqStrBytes, tempArena);
                int effectiveStrCap = (int) sSeg.byteSize();

                int rc = nativeApi.parseJsonUtf8Raw(
                    inSeg,
                    utf8Len,
                    scratch.cfgSeg,
                    tSeg,
                    effectiveTapeCap,
                    scratch.outTapeLenSeg,
                    sSeg,
                    effectiveStrCap,
                    scratch.outStrLenSeg,
                    scratch.outStatsSeg
                );

                if (rc == AnvilLayouts.ANVIL_OK) {
                    int tapeLen = scratch.outTapeLenSeg.get(ValueLayout.JAVA_INT, 0L);
                    int strLen = scratch.outStrLenSeg.get(ValueLayout.JAVA_INT, 0L);

                    long[] localTape = scratch.tapeBuf.length >= tapeLen ? scratch.tapeBuf : new long[tapeLen];
                    MemorySegment.copy(tSeg, ValueLayout.JAVA_LONG, 0L, localTape, 0, tapeLen);

                    byte[] localStr = scratch.strBuf;
                    if (strLen > 0) {
                        if (localStr.length < strLen) {
                            localStr = new byte[strLen];
                        }
                        MemorySegment.copy(sSeg, ValueLayout.JAVA_BYTE, 0L, localStr, 0, strLen);
                    }

                    scratch.stats.recordLocal(
                        scratch.outStatsSeg.get(ValueLayout.JAVA_LONG, 0L),
                        scratch.outStatsSeg.get(ValueLayout.JAVA_LONG, 8L),
                        scratch.outStatsSeg.get(ValueLayout.JAVA_LONG, 16L),
                        scratch.outStatsSeg.get(ValueLayout.JAVA_LONG, 24L)
                    );

                    return AnvilJsonTapeMaterializer.materialize(
                        localTape,
                        tapeLen,
                        scratch.utf8Buf,
                        localStr,
                        scratch.keyCache,
                        scratch.valueCache,
                        scratch.containerStack,
                        scratch.isObjectStack
                    );
                }

                if (rc == AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED) {
                    return null;
                }

                if (rc == AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL) {
                    if (effectiveTapeCap < utf8Len + 4) {
                        reqTapeWords = Math.max(effectiveTapeCap << 1, utf8Len + 4);
                    } else if (effectiveStrCap < utf8Len + 4) {
                        reqStrBytes = Math.max(effectiveStrCap << 1, utf8Len + 4);
                    } else {
                        return null;
                    }
                    if ((long) reqTapeWords * Long.BYTES > MAX_RETAINED_SCRATCH_BYTES && tempArena == null) {
                        return parseOversizedWithConfinedArena(nativeApi, scratch, utf8Len, activeFaultMode);
                    }
                    continue;
                }

                throw new IllegalStateException("anvil_asset_parse_json_utf8 failed with rc=" + rc);
            }
        }
    }

    private static JsonElement parseOversizedWithConfinedArena(
        AssetNative nativeApi,
        ThreadScratch scratch,
        int utf8Len,
        int activeFaultMode
    ) {
        try (Arena tempArena = Arena.ofConfined()) {
            MemorySegment inSeg = tempArena.allocate(utf8Len, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            MemorySegment.copy(scratch.utf8Buf, 0, inSeg, ValueLayout.JAVA_BYTE, 0L, utf8Len);
            scratch.syncFaultMode(activeFaultMode);

            int tapeCap = utf8Len + 4;
            int strCap = utf8Len + 4;
            MemorySegment tSeg = tempArena.allocate((long) tapeCap * Long.BYTES, Long.BYTES);
            MemorySegment sSeg = tempArena.allocate(strCap, AnvilLayouts.SIMD_BYTE_ALIGNMENT);

            int rc = nativeApi.parseJsonUtf8Raw(
                inSeg,
                utf8Len,
                scratch.cfgSeg,
                tSeg,
                tapeCap,
                scratch.outTapeLenSeg,
                sSeg,
                strCap,
                scratch.outStrLenSeg,
                scratch.outStatsSeg
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                return null;
            }
            int tapeLen = scratch.outTapeLenSeg.get(ValueLayout.JAVA_INT, 0L);
            int strLen = scratch.outStrLenSeg.get(ValueLayout.JAVA_INT, 0L);
            long[] localTape = new long[tapeLen];
            MemorySegment.copy(tSeg, ValueLayout.JAVA_LONG, 0L, localTape, 0, tapeLen);
            byte[] localStr = new byte[Math.max(1, strLen)];
            if (strLen > 0) {
                MemorySegment.copy(sSeg, ValueLayout.JAVA_BYTE, 0L, localStr, 0, strLen);
            }
            scratch.stats.recordLocal(
                scratch.outStatsSeg.get(ValueLayout.JAVA_LONG, 0L),
                scratch.outStatsSeg.get(ValueLayout.JAVA_LONG, 8L),
                scratch.outStatsSeg.get(ValueLayout.JAVA_LONG, 16L),
                scratch.outStatsSeg.get(ValueLayout.JAVA_LONG, 24L)
            );
            return AnvilJsonTapeMaterializer.materialize(
                localTape,
                tapeLen,
                scratch.utf8Buf,
                localStr,
                scratch.keyCache,
                scratch.valueCache,
                scratch.containerStack,
                scratch.isObjectStack
            );
        }
    }

    public static JsonElement invokeVanillaReaderFallback(Reader reader) {
        IN_VANILLA_FALLBACK.set(Boolean.TRUE);
        try {
            return StrictJsonParser.parse(reader);
        } finally {
            IN_VANILLA_FALLBACK.set(Boolean.FALSE);
        }
    }

    public static JsonElement invokeVanillaStringFallback(String json) {
        IN_VANILLA_FALLBACK.set(Boolean.TRUE);
        try {
            return StrictJsonParser.parse(json);
        } finally {
            IN_VANILLA_FALLBACK.set(Boolean.FALSE);
        }
    }
}
