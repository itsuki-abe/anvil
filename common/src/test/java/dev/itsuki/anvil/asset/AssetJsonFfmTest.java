package dev.itsuki.anvil.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonIOException;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.util.StrictJsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AssetJsonFfmTest {
    @Test
    void ffmParityEdgeCasesFaultControlsAndParallelConcurrency(@TempDir Path tempDir) throws Exception {
        AssetLayouts.verifyLayouts();
        NativeLoadResult loaded = NativeLoader.load(tempDir, AssetJsonFfmTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        AssetNative nativeApi = AssetNative.bind(loaded.lookup());
        AnvilAssetParser.resetStats();

        verifyLowLevelBufferTooSmallAndInvalidArgs(nativeApi);

        List<String> validCorpus = buildValidEdgeCaseCorpus();
        for (String doc : validCorpus) {
            JsonElement expected = StrictJsonParser.parse(doc);
            JsonElement actualStr = AnvilAssetParser.parseStringDirect(nativeApi, doc, AssetLayouts.ANVIL_ASSET_FAULT_NONE);
            assertDeepStrictParity(expected, actualStr, doc);

            JsonElement actualReader = AnvilAssetParser.parseReaderDirect(
                nativeApi,
                new StringReader(doc),
                AssetLayouts.ANVIL_ASSET_FAULT_NONE
            );
            assertDeepStrictParity(expected, actualReader, doc);

            byte[] utf8 = doc.getBytes(StandardCharsets.UTF_8);
            AtomicBoolean closedFlag = new AtomicBoolean(false);
            try (AnvilUtf8ResourceReader resReader = new AnvilUtf8ResourceReader(new ByteArrayInputStream(utf8) {
                @Override
                public void close() throws IOException {
                    closedFlag.set(true);
                    super.close();
                }
            })) {
                JsonElement actualRes = AnvilAssetParser.parseReaderDirect(
                    nativeApi,
                    resReader,
                    AssetLayouts.ANVIL_ASSET_FAULT_NONE
                );
                assertDeepStrictParity(expected, actualRes, doc);
                assertFalse(closedFlag.get());
            }
            assertTrue(closedFlag.get());
        }

        verifyUtf8ResourceReaderDelegateMethods();
        verifyMalformedAndExceptionParity(nativeApi);
        verifyInvalidRawUtf8ByteStreamReplacementParity(nativeApi);
        verifyFaultModes(nativeApi);
        verifyMultiThreadedConcurrency(nativeApi, validCorpus);
    }

    private static void verifyLowLevelBufferTooSmallAndInvalidArgs(AssetNative nativeApi) {
        byte[] sample = "{\"k\":\"hello\\nworld\",\"arr\":[1,2,3]}".getBytes(StandardCharsets.UTF_8);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment inSeg = arena.allocate(sample.length, 64L);
            MemorySegment.copy(sample, 0, inSeg, ValueLayout.JAVA_BYTE, 0L, sample.length);
            MemorySegment cfg = arena.allocate(AssetLayouts.JSON_PARSE_CONFIG_LAYOUT);
            cfg.set(ValueLayout.JAVA_INT, 0L, 255);
            cfg.set(ValueLayout.JAVA_INT, 4L, AssetLayouts.ANVIL_ASSET_FAULT_NONE);
            cfg.set(ValueLayout.JAVA_LONG, 8L, 0L);

            MemorySegment tinyTape = arena.allocate(2L * Long.BYTES, Long.BYTES);
            MemorySegment fullTape = arena.allocate(32L * Long.BYTES, Long.BYTES);
            MemorySegment tinyStr = arena.allocate(2L, 8L);
            MemorySegment fullStr = arena.allocate(64L, 8L);
            MemorySegment outTapeLen = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment outStrLen = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment outStats = arena.allocate(AssetLayouts.ASSET_STATS_LAYOUT);

            int rcSmallTape = nativeApi.parseJsonUtf8Raw(
                inSeg, sample.length, cfg, tinyTape, 2, outTapeLen, fullStr, 64, outStrLen, outStats
            );
            assertEquals(AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL, rcSmallTape);

            int rcSmallStr = nativeApi.parseJsonUtf8Raw(
                inSeg, sample.length, cfg, fullTape, 32, outTapeLen, tinyStr, 2, outStrLen, outStats
            );
            assertEquals(AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL, rcSmallStr);

            int rcNullIn = nativeApi.parseJsonUtf8Raw(
                MemorySegment.NULL, 10, cfg, fullTape, 32, outTapeLen, fullStr, 64, outStrLen, outStats
            );
            assertEquals(AnvilLayouts.ANVIL_ERR_INVALID_ARG, rcNullIn);

            int rcOk = nativeApi.parseJsonUtf8Raw(
                inSeg, sample.length, cfg, fullTape, 32, outTapeLen, fullStr, 64, outStrLen, outStats
            );
            assertEquals(AnvilLayouts.ANVIL_OK, rcOk);
            AnvilAssetStatsSnapshot stats = AssetNative.readStats(outStats);
            assertEquals(1L, stats.documentsParsed());
            assertEquals(sample.length, stats.bytesScanned());
            assertEquals(1L, stats.stringsUnescaped());
        }
    }

    private static List<String> buildValidEdgeCaseCorpus() {
        List<String> docs = new ArrayList<>();
        docs.add("{}");
        docs.add("[]");
        docs.add("true");
        docs.add("false");
        docs.add("null");
        docs.add("\"\"");
        docs.add("0");
        docs.add("-0");
        docs.add("255");
        docs.add("256");
        docs.add("-16");
        docs.add("-17");
        docs.add("");
        docs.add("   \t\r\n ");
        docs.add("\uFEFF{\"bom\":true}");
        docs.add("null trailing_ignored_by_vanilla");
        docs.add("{\"b\":1,\"a\":2,\"b\":3,\"c\":4,\"a\":5}");
        docs.add("{\"esc\":\"\\\"\\\\\\/\\b\\f\\n\\r\\t\\u0000\\u0041\\uD83D\\uDE00\",\"jp\":\"日本語と絵文字🚀\",\"del\":\"\u007f\"}");
        docs.add("{\"nums\":[0,-0,1,-1,42,127,255,256,-16,-999,3.141592653589793,1e5000,-1.25E-30,9999999999999999999999999999999999]}");
        docs.add("[".repeat(255) + "42" + "]".repeat(255));

        StringBuilder manyKeys = new StringBuilder("{");
        for (int i = 0; i < 300; i++) {
            if (i > 0) {
                manyKeys.append(',');
            }
            manyKeys.append("\"minecraft:key_slot_collision_").append(i).append("\":")
                .append("{\"type\":\"minecraft:crafting_shaped\",\"count\":").append(i % 65)
                .append(",\"long_simd_value\":\"")
                .append("abcdefghijklmnopqrstuvwxyz0123456789_".repeat(3))
                .append("\\nend\"}");
        }
        manyKeys.append('}');
        docs.add(manyKeys.toString());
        return docs;
    }

    private static void verifyUtf8ResourceReaderDelegateMethods() throws IOException {
        byte[] text = "line1\nline2\n日本語".getBytes(StandardCharsets.UTF_8);
        try (AnvilUtf8ResourceReader r1 = new AnvilUtf8ResourceReader(new ByteArrayInputStream(text))) {
            assertEquals("line1", r1.readLine());
            assertEquals(null, r1.takeRawStreamIfUntouched());
            assertEquals("line2", r1.readLine());
            assertEquals("日本語", r1.readLine());
        }
        try (AnvilUtf8ResourceReader r2 = new AnvilUtf8ResourceReader(new ByteArrayInputStream(text))) {
            assertEquals("line1\nline2\n日本語", r2.readAllAsString());
        }
    }

    private static void verifyMalformedAndExceptionParity(AssetNative nativeApi) {
        List<String> malformed = List.of(
            "{",
            "[1,2,",
            "{\"a\":1,}",
            "[1,2,]",
            "{'a':1}",
            "{a:1}",
            "{\"a\":+1}",
            "{\"a\":01}",
            "{\"a\":-01}",
            "{\"a\":.5}",
            "{\"a\":1.}",
            "{\"a\":NaN}",
            "{\"a\":\"\n\"}",
            "{\"a\":\"\t\"}",
            "{\"a\":\"\u001f\"}",
            "{\"a\":\"\\uD800\"}",
            "{\"a\":\"\\uDC00\"}",
            "{\"a\":\"\\uD800x\"}",
            "{\"a\":\"" + '\uD800' + "\"}",
            "true 123",
            "[".repeat(256) + "1" + "]".repeat(256)
        );

        for (String bad : malformed) {
            assertThrows(JsonSyntaxException.class, () -> StrictJsonParser.parse(bad), bad);
            assertThrows(
                JsonSyntaxException.class,
                () -> AnvilAssetParser.parseStringDirect(nativeApi, bad, AssetLayouts.ANVIL_ASSET_FAULT_NONE),
                bad
            );
            assertThrows(
                JsonSyntaxException.class,
                () -> AnvilAssetParser.parseReaderDirect(
                    nativeApi,
                    new StringReader(bad),
                    AssetLayouts.ANVIL_ASSET_FAULT_NONE
                ),
                bad
            );
        }

        Reader failingReader = new Reader() {
            @Override
            public int read(char[] cbuf, int off, int len) throws IOException {
                throw new IOException("simulated disk failure");
            }

            @Override
            public void close() {}
        };
        assertThrows(
            JsonIOException.class,
            () -> AnvilAssetParser.parseReaderDirect(nativeApi, failingReader, AssetLayouts.ANVIL_ASSET_FAULT_NONE)
        );
    }

    private static void verifyInvalidRawUtf8ByteStreamReplacementParity(AssetNative nativeApi) throws IOException {
        byte[][] invalidStreams = new byte[][]{
            new byte[]{'{', '"', 'a', '"', ':', '"', (byte) 0xED, (byte) 0xA0, (byte) 0x80, '"', '}'},
            new byte[]{'{', '"', 'a', '"', ':', '"', (byte) 0xC0, (byte) 0xAF, '"', '}'},
            new byte[]{'{', '"', 'a', '"', ':', '"', (byte) 0xFF, '"', '}'}
        };
        for (byte[] raw : invalidStreams) {
            JsonElement expected;
            try (Reader vanillaReader = new BufferedReader(new InputStreamReader(new ByteArrayInputStream(raw), StandardCharsets.UTF_8))) {
                expected = StrictJsonParser.parse(vanillaReader);
            }
            JsonElement actual;
            try (AnvilUtf8ResourceReader anvilReader = new AnvilUtf8ResourceReader(new ByteArrayInputStream(raw))) {
                actual = AnvilAssetParser.parseReaderDirect(nativeApi, anvilReader, AssetLayouts.ANVIL_ASSET_FAULT_NONE);
            }
            assertDeepStrictParity(expected, actual, "invalid-utf8-replacement");
        }
    }

    private static void verifyFaultModes(AssetNative nativeApi) {
        String doc = "{\"first\":\"line1\\nline2\",\"second\":99}";
        JsonElement vanilla = StrictJsonParser.parse(doc);

        JsonElement dropped = AnvilAssetParser.parseStringDirect(
            nativeApi,
            doc,
            AssetLayouts.ANVIL_ASSET_FAULT_DROP_LAST_OBJECT_FIELD
        );
        assertNotEquals(vanilla, dropped);
        assertFalse(dropped.getAsJsonObject().has("second"));
        assertTrue(dropped.getAsJsonObject().has("first"));

        JsonElement unescSkipped = AnvilAssetParser.parseStringDirect(
            nativeApi,
            doc,
            AssetLayouts.ANVIL_ASSET_FAULT_SKIP_STRING_UNESCAPE
        );
        assertNotEquals(vanilla, unescSkipped);
        assertEquals("line1\\nline2", unescSkipped.getAsJsonObject().get("first").getAsString());

        JsonElement clean = AnvilAssetParser.parseStringDirect(
            nativeApi,
            doc,
            AssetLayouts.ANVIL_ASSET_FAULT_NONE
        );
        assertDeepStrictParity(vanilla, clean, doc);
    }

    private static void verifyMultiThreadedConcurrency(AssetNative nativeApi, List<String> corpus) throws Exception {
        List<JsonElement> expected = corpus.stream().map(StrictJsonParser::parse).toList();
        AnvilAssetParser.resetStats();

        int threads = 12;
        int roundsPerThread = 60;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<Integer>> tasks = new ArrayList<>(threads);
            for (int t = 0; t < threads; t++) {
                final int seed = t;
                tasks.add(() -> {
                    int parsedCount = 0;
                    for (int r = 0; r < roundsPerThread; r++) {
                        int idx = (seed * 17 + r) % corpus.size();
                        String doc = corpus.get(idx);
                        JsonElement actual = (r & 1) == 0
                            ? AnvilAssetParser.parseStringDirect(nativeApi, doc, AssetLayouts.ANVIL_ASSET_FAULT_NONE)
                            : AnvilAssetParser.parseReaderDirect(
                                nativeApi,
                                new AnvilUtf8ResourceReader(new ByteArrayInputStream(doc.getBytes(StandardCharsets.UTF_8))),
                                AssetLayouts.ANVIL_ASSET_FAULT_NONE
                            );
                        assertDeepStrictParity(expected.get(idx), actual, "thread=" + seed + " idx=" + idx);
                        parsedCount++;
                    }
                    return parsedCount;
                });
            }
            int total = 0;
            for (Future<Integer> f : pool.invokeAll(tasks)) {
                total += f.get();
            }
            assertEquals(threads * roundsPerThread, total);
            AnvilAssetStatsSnapshot stats = AnvilAssetParser.snapshotStats();
            assertTrue(stats.documentsParsed() > 0L);
            assertTrue(stats.bytesScanned() > 0L);
            assertTrue(stats.tokensEmitted() > 0L);
        } finally {
            pool.shutdownNow();
        }
    }


    @Test
    void oversizedNumberLiteralsDelegateToStrictJsonParserAndThrowJsonSyntaxException() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        dev.itsuki.anvil.AnvilBootstrap.initializeRuntime();
        AssetNative api = AssetNative.globalOrNull();
        org.junit.jupiter.api.Assertions.assertNotNull(api);

        for (int digits : new int[]{1025, 10005}) {
            String payload = "{\"targets\":{\"buf\":{\"width\":" + "9".repeat(digits) + ",\"height\":1}}}";
            org.junit.jupiter.api.Assertions.assertThrows(
                com.google.gson.JsonSyntaxException.class,
                () -> net.minecraft.util.StrictJsonParser.parse(payload)
            );
            org.junit.jupiter.api.Assertions.assertThrows(
                com.google.gson.JsonSyntaxException.class,
                () -> AnvilAssetParser.parseStringDirect(api, payload, AssetLayouts.ANVIL_ASSET_FAULT_NONE)
            );
            byte[] utf8 = payload.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            org.junit.jupiter.api.Assertions.assertThrows(
                com.google.gson.JsonSyntaxException.class,
                () -> {
                    try (AnvilUtf8ResourceReader reader = new AnvilUtf8ResourceReader(new java.io.ByteArrayInputStream(utf8))) {
                        AnvilAssetParser.parseReaderDirect(api, reader, AssetLayouts.ANVIL_ASSET_FAULT_NONE);
                    }
                }
            );
        }
    }

    static void assertDeepStrictParity(JsonElement expected, JsonElement actual, String context) {
        assertEquals(expected, actual, context);
        assertEquals(expected.hashCode(), actual.hashCode(), context);
        assertEquals(expected.getClass(), actual.getClass(), context);

        if (expected.isJsonObject()) {
            JsonObject eo = expected.getAsJsonObject();
            JsonObject ao = actual.getAsJsonObject();
            List<Map.Entry<String, JsonElement>> eEntries = List.copyOf(eo.entrySet());
            List<Map.Entry<String, JsonElement>> aEntries = List.copyOf(ao.entrySet());
            assertEquals(eEntries.size(), aEntries.size(), context);
            for (int i = 0; i < eEntries.size(); i++) {
                assertEquals(eEntries.get(i).getKey(), aEntries.get(i).getKey(), "key order mismatch at " + i + ": " + context);
                assertDeepStrictParity(eEntries.get(i).getValue(), aEntries.get(i).getValue(), context);
            }
        } else if (expected.isJsonArray()) {
            JsonArray ea = expected.getAsJsonArray();
            JsonArray aa = actual.getAsJsonArray();
            assertEquals(ea.size(), aa.size(), context);
            for (int i = 0; i < ea.size(); i++) {
                assertDeepStrictParity(ea.get(i), aa.get(i), context);
            }
        } else if (expected.isJsonPrimitive()) {
            JsonPrimitive ep = expected.getAsJsonPrimitive();
            JsonPrimitive ap = actual.getAsJsonPrimitive();
            assertEquals(ep.isBoolean(), ap.isBoolean(), context);
            assertEquals(ep.isNumber(), ap.isNumber(), context);
            assertEquals(ep.isString(), ap.isString(), context);
            assertEquals(ep.getAsString(), ap.getAsString(), context);
            if (ep.isBoolean()) {
                assertEquals(ep.getAsBoolean(), ap.getAsBoolean(), context);
            } else if (ep.isNumber()) {
                assertEquals(ep.getAsNumber().getClass(), ap.getAsNumber().getClass(), context);
                assertEquals(Double.doubleToRawLongBits(ep.getAsDouble()), Double.doubleToRawLongBits(ap.getAsDouble()), context);
            }
        }
    }
}
