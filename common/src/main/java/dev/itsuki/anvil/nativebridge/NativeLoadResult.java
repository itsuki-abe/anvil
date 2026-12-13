package dev.itsuki.anvil.nativebridge;

import java.lang.foreign.SymbolLookup;
import java.nio.file.Path;

public record NativeLoadResult(
    boolean available,
    String targetId,
    Path extractedPath,
    String sha256,
    SymbolLookup lookup,
    String reason
) {
    public static NativeLoadResult active(
        String targetId,
        Path extractedPath,
        String sha256,
        SymbolLookup lookup
    ) {
        return new NativeLoadResult(true, targetId, extractedPath, sha256, lookup, "loaded");
    }

    public static NativeLoadResult fallback(String targetId, String reason) {
        return new NativeLoadResult(false, targetId, null, "", null, reason);
    }
}
