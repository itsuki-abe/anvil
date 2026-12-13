package dev.itsuki.anvil.asset;

import dev.itsuki.anvil.AnvilBootstrap;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Objects;

public final class AssetNative {
    private static volatile SymbolLookup cachedLookup;
    private static volatile AssetNative cachedInstance;

    private final MethodHandle parseJsonUtf8;

    private AssetNative(SymbolLookup lookup) {
        AssetLayouts.verifyLayouts();
        MemorySegment addr = lookup.find("anvil_asset_parse_json_utf8")
            .orElseThrow(() -> new IllegalStateException("Missing native symbol: anvil_asset_parse_json_utf8"));
        this.parseJsonUtf8 = Linker.nativeLinker().downcallHandle(addr, AssetLayouts.FN_ASSET_PARSE_JSON_UTF8);
    }

    public static AssetNative bind(SymbolLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        return new AssetNative(lookup);
    }

    public static AssetNative globalOrNull() {
        SymbolLookup lookup = AnvilBootstrap.symbolLookup();
        if (lookup == null) {
            return null;
        }
        AssetNative existing = cachedInstance;
        if (existing != null && cachedLookup == lookup) {
            return existing;
        }
        synchronized (AssetNative.class) {
            if (cachedInstance != null && cachedLookup == lookup) {
                return cachedInstance;
            }
            AssetNative bound = new AssetNative(lookup);
            cachedLookup = lookup;
            cachedInstance = bound;
            return bound;
        }
    }

    public int parseJsonUtf8Raw(
        MemorySegment utf8Ptr,
        int utf8Len,
        MemorySegment cfgPtr,
        MemorySegment outTapePtr,
        int tapeCap,
        MemorySegment outTapeLenPtr,
        MemorySegment outStrBufPtr,
        int strCap,
        MemorySegment outStrLenPtr,
        MemorySegment outStatsPtr
    ) {
        try {
            return (int) parseJsonUtf8.invokeExact(
                utf8Ptr,
                utf8Len,
                cfgPtr,
                outTapePtr,
                tapeCap,
                outTapeLenPtr,
                outStrBufPtr,
                strCap,
                outStrLenPtr,
                outStatsPtr
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static AnvilAssetStatsSnapshot readStats(MemorySegment statsSegment) {
        return new AnvilAssetStatsSnapshot(
            statsSegment.get(ValueLayout.JAVA_LONG, 0L),
            statsSegment.get(ValueLayout.JAVA_LONG, 8L),
            statsSegment.get(ValueLayout.JAVA_LONG, 16L),
            statsSegment.get(ValueLayout.JAVA_LONG, 24L)
        );
    }
}
