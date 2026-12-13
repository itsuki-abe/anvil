package dev.itsuki.anvil.network;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class NetworkLayouts {
    public static final int ANVIL_NET_MAX_VARINT21_BYTES = 3;
    public static final int ANVIL_NET_MAX_VARINT21_VALUE = 2097151;
    public static final int ANVIL_NET_MAX_COMPRESSED_LEN = 2097152;
    public static final int ANVIL_NET_MAX_UNCOMPRESSED_LEN = 8388608;

    public static final int ANVIL_NET_FAULT_NONE = 0;
    public static final int ANVIL_NET_FAULT_CORRUPT_ADLER32 = 1;
    public static final int ANVIL_NET_FAULT_TRUNCATE_VARINT = 2;

    public static final int ANVIL_NET_FRAME_INCOMPLETE = 10;
    public static final int ANVIL_NET_ERR_VARINT_TOO_WIDE = 11;
    public static final int ANVIL_NET_ERR_ZERO_FRAME = 12;
    public static final int ANVIL_NET_ERR_CORRUPT_STREAM = 13;

    public static final StructLayout NETWORK_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("frames_decoded"),
        ValueLayout.JAVA_LONG.withName("frames_prepended"),
        ValueLayout.JAVA_LONG.withName("packets_compressed"),
        ValueLayout.JAVA_LONG.withName("packets_decompressed"),
        ValueLayout.JAVA_LONG.withName("payload_bytes_processed")
    );

    public static final FunctionDescriptor FN_NET_DEFLATER_CREATE = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_NET_DEFLATER_DESTROY = FunctionDescriptor.ofVoid(
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_NET_DEFLATER_SET_FAULT_MODE = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT
    );

    public static final FunctionDescriptor FN_NET_ZLIB_COMPRESS = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_NET_ZLIB_DECOMPRESS = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_NET_VARINT21_TRY_FRAME = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_NET_VARINT21_WRITE = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    static {
        verifyLayouts();
    }

    public static void verifyLayouts() {
        requireEq(40L, NETWORK_STATS_LAYOUT.byteSize(), "AnvilNetworkStats size");
        requireEq(8L, NETWORK_STATS_LAYOUT.byteAlignment(), "AnvilNetworkStats align");
        requireEq(0L, offset(NETWORK_STATS_LAYOUT, "frames_decoded"), "AnvilNetworkStats.frames_decoded");
        requireEq(8L, offset(NETWORK_STATS_LAYOUT, "frames_prepended"), "AnvilNetworkStats.frames_prepended");
        requireEq(16L, offset(NETWORK_STATS_LAYOUT, "packets_compressed"), "AnvilNetworkStats.packets_compressed");
        requireEq(24L, offset(NETWORK_STATS_LAYOUT, "packets_decompressed"), "AnvilNetworkStats.packets_decompressed");
        requireEq(
            32L,
            offset(NETWORK_STATS_LAYOUT, "payload_bytes_processed"),
            "AnvilNetworkStats.payload_bytes_processed"
        );
    }

    private static long offset(StructLayout layout, String field) {
        return layout.byteOffset(PathElement.groupElement(field));
    }

    private static void requireEq(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError("ABI layout mismatch on " + label + ": expected " + expected + ", got " + actual);
        }
    }

    private NetworkLayouts() {}
}
