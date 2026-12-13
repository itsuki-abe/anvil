package dev.itsuki.anvil.asset;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class AssetLayouts {
    public static final int ANVIL_ASSET_FAULT_NONE = 0;
    public static final int ANVIL_ASSET_FAULT_DROP_LAST_OBJECT_FIELD = 1;
    public static final int ANVIL_ASSET_FAULT_SKIP_STRING_UNESCAPE = 2;

    public static final int TAG_OBJECT_START = 0;
    public static final int TAG_OBJECT_END = 1;
    public static final int TAG_ARRAY_START = 2;
    public static final int TAG_ARRAY_END = 3;
    public static final int TAG_KEY_RAW = 4;
    public static final int TAG_KEY_UNESCAPED = 5;
    public static final int TAG_STR_RAW = 6;
    public static final int TAG_STR_UNESCAPED = 7;
    public static final int TAG_NUMBER = 8;
    public static final int TAG_BOOL_TRUE = 9;
    public static final int TAG_BOOL_FALSE = 10;
    public static final int TAG_NULL_VAL = 11;

    public static final int FLAG_ASCII = 1;
    public static final int DEFAULT_MAX_DEPTH = 255;

    public static final StructLayout JSON_PARSE_CONFIG_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("max_depth"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_LONG.withName("flags")
    );

    public static final StructLayout ASSET_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("documents_parsed"),
        ValueLayout.JAVA_LONG.withName("bytes_scanned"),
        ValueLayout.JAVA_LONG.withName("tokens_emitted"),
        ValueLayout.JAVA_LONG.withName("strings_unescaped")
    );

    public static final FunctionDescriptor FN_ASSET_PARSE_JSON_UTF8 = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    static {
        verifyLayouts();
    }

    public static void verifyLayouts() {
        requireEq(16L, JSON_PARSE_CONFIG_LAYOUT.byteSize(), "JsonParseConfig size");
        requireEq(0L, offset(JSON_PARSE_CONFIG_LAYOUT, "max_depth"), "JsonParseConfig.max_depth");
        requireEq(4L, offset(JSON_PARSE_CONFIG_LAYOUT, "fault_mode"), "JsonParseConfig.fault_mode");
        requireEq(8L, offset(JSON_PARSE_CONFIG_LAYOUT, "flags"), "JsonParseConfig.flags");

        requireEq(32L, ASSET_STATS_LAYOUT.byteSize(), "AssetStats size");
        requireEq(0L, offset(ASSET_STATS_LAYOUT, "documents_parsed"), "AssetStats.documents_parsed");
        requireEq(8L, offset(ASSET_STATS_LAYOUT, "bytes_scanned"), "AssetStats.bytes_scanned");
        requireEq(16L, offset(ASSET_STATS_LAYOUT, "tokens_emitted"), "AssetStats.tokens_emitted");
        requireEq(24L, offset(ASSET_STATS_LAYOUT, "strings_unescaped"), "AssetStats.strings_unescaped");
    }

    private static long offset(StructLayout layout, String field) {
        return layout.byteOffset(PathElement.groupElement(field));
    }

    private static void requireEq(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError("ABI layout mismatch on " + label + ": expected " + expected + ", got " + actual);
        }
    }

    private AssetLayouts() {}
}
