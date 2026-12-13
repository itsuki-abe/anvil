package dev.itsuki.anvil.asset;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.internal.LazilyParsedNumber;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class AnvilJsonTapeMaterializer {
    private static final JsonPrimitive PRIM_TRUE = new JsonPrimitive(Boolean.TRUE);
    private static final JsonPrimitive PRIM_FALSE = new JsonPrimitive(Boolean.FALSE);
    private static final JsonPrimitive[] SMALL_POS_INTS = new JsonPrimitive[256];
    private static final JsonPrimitive[] SMALL_NEG_INTS = new JsonPrimitive[17];

    static {
        for (int i = 0; i < SMALL_POS_INTS.length; i++) {
            SMALL_POS_INTS[i] = new JsonPrimitive(new LazilyParsedNumber(Integer.toString(i)));
        }
        for (int i = 1; i < SMALL_NEG_INTS.length; i++) {
            SMALL_NEG_INTS[i] = new JsonPrimitive(new LazilyParsedNumber(Integer.toString(-i)));
        }
    }

    static final class Utf8SliceCache {
        private final int mask;
        private final int maxLen;
        private final int[] hashes;
        private final byte[][] slices;
        private final String[] strings;

        Utf8SliceCache(int slotCountPowerOfTwo, int maxLen) {
            this.mask = slotCountPowerOfTwo - 1;
            this.maxLen = maxLen;
            this.hashes = new int[slotCountPowerOfTwo];
            this.slices = new byte[slotCountPowerOfTwo][];
            this.strings = new String[slotCountPowerOfTwo];
        }

        String decode(byte[] src, int offset, int len, boolean ascii) {
            if (len == 0) {
                return "";
            }
            if (len > maxLen) {
                return newString(src, offset, len, ascii);
            }
            int hash = hashSlice(src, offset, len);
            int slot = hash & mask;
            String existing = strings[slot];
            if (existing != null && hashes[slot] == hash) {
                byte[] k = slices[slot];
                if (k.length == len && Arrays.equals(k, 0, len, src, offset, offset + len)) {
                    return existing;
                }
            }
            String created = newString(src, offset, len, ascii);
            hashes[slot] = hash;
            slices[slot] = Arrays.copyOfRange(src, offset, offset + len);
            strings[slot] = created;
            return created;
        }

        private static int hashSlice(byte[] src, int offset, int len) {
            int h = 0x811c9dc5 ^ len;
            int end = offset + len;
            for (int i = offset; i < end; i++) {
                h ^= (src[i] & 0xFF);
                h *= 0x01000193;
            }
            return h;
        }
    }

    private AnvilJsonTapeMaterializer() {}

    public static JsonElement materialize(
        long[] tape,
        int tapeLen,
        byte[] rawUtf8,
        byte[] unescapedUtf8,
        Utf8SliceCache keyCache,
        Utf8SliceCache valueCache,
        JsonElement[] containerStack,
        boolean[] isObjectStack
    ) {
        JsonElement root = null;
        int depth = 0;
        String pendingKey = null;

        for (int i = 0; i < tapeLen; i++) {
            long word = tape[i];
            int tag = (int) (word & 0xFL);
            int flags = (int) ((word >>> 4) & 0xFL);
            int offset = (int) ((word >>> 8) & 0x0FFF_FFFFL);
            int len = (int) (word >>> 36);

            switch (tag) {
                case AssetLayouts.TAG_OBJECT_START -> {
                    JsonObject obj = new JsonObject();
                    if (depth == 0) {
                        root = obj;
                    } else if (isObjectStack[depth - 1]) {
                        ((JsonObject) containerStack[depth - 1]).add(pendingKey, obj);
                        pendingKey = null;
                    } else {
                        ((JsonArray) containerStack[depth - 1]).add(obj);
                    }
                    containerStack[depth] = obj;
                    isObjectStack[depth] = true;
                    depth++;
                }
                case AssetLayouts.TAG_OBJECT_END, AssetLayouts.TAG_ARRAY_END -> {
                    depth--;
                    containerStack[depth] = null;
                }
                case AssetLayouts.TAG_ARRAY_START -> {
                    JsonArray arr = new JsonArray(offset);
                    if (depth == 0) {
                        root = arr;
                    } else if (isObjectStack[depth - 1]) {
                        ((JsonObject) containerStack[depth - 1]).add(pendingKey, arr);
                        pendingKey = null;
                    } else {
                        ((JsonArray) containerStack[depth - 1]).add(arr);
                    }
                    containerStack[depth] = arr;
                    isObjectStack[depth] = false;
                    depth++;
                }
                case AssetLayouts.TAG_KEY_RAW ->
                    pendingKey = keyCache.decode(rawUtf8, offset, len, (flags & AssetLayouts.FLAG_ASCII) != 0);
                case AssetLayouts.TAG_KEY_UNESCAPED ->
                    pendingKey = keyCache.decode(unescapedUtf8, offset, len, (flags & AssetLayouts.FLAG_ASCII) != 0);
                case AssetLayouts.TAG_STR_RAW -> {
                    String s = valueCache.decode(rawUtf8, offset, len, (flags & AssetLayouts.FLAG_ASCII) != 0);
                    JsonPrimitive prim = new JsonPrimitive(s);
                    if (depth == 0) {
                        root = prim;
                    } else if (isObjectStack[depth - 1]) {
                        ((JsonObject) containerStack[depth - 1]).add(pendingKey, prim);
                        pendingKey = null;
                    } else {
                        ((JsonArray) containerStack[depth - 1]).add(prim);
                    }
                }
                case AssetLayouts.TAG_STR_UNESCAPED -> {
                    String s = valueCache.decode(unescapedUtf8, offset, len, (flags & AssetLayouts.FLAG_ASCII) != 0);
                    JsonPrimitive prim = new JsonPrimitive(s);
                    if (depth == 0) {
                        root = prim;
                    } else if (isObjectStack[depth - 1]) {
                        ((JsonObject) containerStack[depth - 1]).add(pendingKey, prim);
                        pendingKey = null;
                    } else {
                        ((JsonArray) containerStack[depth - 1]).add(prim);
                    }
                }
                case AssetLayouts.TAG_NUMBER -> {
                    JsonPrimitive prim = materializeNumber(rawUtf8, offset, len);
                    if (depth == 0) {
                        root = prim;
                    } else if (isObjectStack[depth - 1]) {
                        ((JsonObject) containerStack[depth - 1]).add(pendingKey, prim);
                        pendingKey = null;
                    } else {
                        ((JsonArray) containerStack[depth - 1]).add(prim);
                    }
                }
                case AssetLayouts.TAG_BOOL_TRUE -> {
                    if (depth == 0) {
                        root = PRIM_TRUE;
                    } else if (isObjectStack[depth - 1]) {
                        ((JsonObject) containerStack[depth - 1]).add(pendingKey, PRIM_TRUE);
                        pendingKey = null;
                    } else {
                        ((JsonArray) containerStack[depth - 1]).add(PRIM_TRUE);
                    }
                }
                case AssetLayouts.TAG_BOOL_FALSE -> {
                    if (depth == 0) {
                        root = PRIM_FALSE;
                    } else if (isObjectStack[depth - 1]) {
                        ((JsonObject) containerStack[depth - 1]).add(pendingKey, PRIM_FALSE);
                        pendingKey = null;
                    } else {
                        ((JsonArray) containerStack[depth - 1]).add(PRIM_FALSE);
                    }
                }
                case AssetLayouts.TAG_NULL_VAL -> {
                    if (depth == 0) {
                        root = JsonNull.INSTANCE;
                    } else if (isObjectStack[depth - 1]) {
                        ((JsonObject) containerStack[depth - 1]).add(pendingKey, JsonNull.INSTANCE);
                        pendingKey = null;
                    } else {
                        ((JsonArray) containerStack[depth - 1]).add(JsonNull.INSTANCE);
                    }
                }
                default -> throw new IllegalStateException("Unexpected JSON tape tag: " + tag);
            }
        }
        return root;
    }

    @SuppressWarnings("deprecation")
    private static JsonPrimitive materializeNumber(byte[] rawUtf8, int offset, int len) {
        if (len == 1) {
            return SMALL_POS_INTS[rawUtf8[offset] - '0'];
        }
        if (len == 2) {
            byte b0 = rawUtf8[offset];
            byte b1 = rawUtf8[offset + 1];
            if (b0 == '-') {
                int d1 = b1 - '0';
                if (d1 >= 1 && d1 <= 9) {
                    return SMALL_NEG_INTS[d1];
                }
            } else if (b1 >= '0' && b1 <= '9') {
                return SMALL_POS_INTS[(b0 - '0') * 10 + (b1 - '0')];
            }
        } else if (len == 3) {
            byte b0 = rawUtf8[offset];
            byte b1 = rawUtf8[offset + 1];
            byte b2 = rawUtf8[offset + 2];
            if (b0 == '-') {
                if (b1 == '1' && b2 >= '0' && b2 <= '6') {
                    return SMALL_NEG_INTS[10 + (b2 - '0')];
                }
            } else if (b0 >= '1' && b0 <= '2' && b1 >= '0' && b1 <= '9' && b2 >= '0' && b2 <= '9') {
                int v = (b0 - '0') * 100 + (b1 - '0') * 10 + (b2 - '0');
                if (v <= 255) {
                    return SMALL_POS_INTS[v];
                }
            }
        }
        return new JsonPrimitive(new LazilyParsedNumber(new String(rawUtf8, 0, offset, len)));
    }

    @SuppressWarnings("deprecation")
    private static String newString(byte[] src, int offset, int len, boolean ascii) {
        if (ascii) {
            return new String(src, 0, offset, len);
        }
        return new String(src, offset, len, StandardCharsets.UTF_8);
    }
}
