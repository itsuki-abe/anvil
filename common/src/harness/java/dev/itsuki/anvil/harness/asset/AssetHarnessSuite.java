package dev.itsuki.anvil.harness.asset;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonIOException;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import dev.itsuki.anvil.asset.AnvilAssetParser;
import dev.itsuki.anvil.asset.AnvilAssetStatsSnapshot;
import dev.itsuki.anvil.asset.AssetLayouts;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.StrictJsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AssetHarnessSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilHarness-asset");
    private static final int WARMUP_PAIRS = 12;
    private static final int MEASURED_PAIRS = 7;
    private static final int TARGET_BENCH_CORPUS_CAP = 3200;

    private record CorpusEntry(Identifier id, PackResources pack, byte[] utf8Bytes) {
        Resource toInMemoryResource() {
            return new Resource(pack, () -> new ByteArrayInputStream(utf8Bytes));
        }
    }

    private AssetHarnessSuite() {}

    public static void runParityAndFaultSuite(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        ModuleRegistry registry = ModuleRegistry.global();
        registry.setForceFallbackOverride(false);
        registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, false);
        AnvilAssetParser.setFaultMode(AssetLayouts.ANVIL_ASSET_FAULT_NONE);

        if (!registry.isModuleDispatchNativeActive(AnvilModuleId.ASSET_STARTUP)) {
            throw new IllegalStateException("ASSET_STARTUP must be ACTIVE_NATIVE during parity verification");
        }

        List<CorpusEntry> corpus = loadDataPackCorpus(level);
        if (corpus.size() < 2000) {
            throw new IllegalStateException("Expected >= 2000 data-pack JSON resources in 26.4, found " + corpus.size());
        }

        int recipeCount = 0;
        int lootCount = 0;
        int advancementCount = 0;
        int tagCount = 0;
        int worldgenCount = 0;

        AnvilAssetStatsSnapshot beforeParityStats = AnvilAssetParser.snapshotStats();
        if (beforeParityStats.documentsParsed() <= 0L) {
            throw new IllegalStateException("Expected live GameTestServer startup to parse data-pack JSONs via Zig");
        }
        LOGGER.info("Live GameTestServer startup parsed {} JSON documents ({} bytes, {} tokens) via Zig native", beforeParityStats.documentsParsed(), beforeParityStats.bytesScanned(), beforeParityStats.tokensEmitted());

        try {
            for (int idx = 0; idx < corpus.size(); idx++) {
                CorpusEntry entry = corpus.get(idx);
                String path = entry.id().getPath();
                if (path.startsWith("recipe/") || path.startsWith("recipes/")) {
                    recipeCount++;
                } else if (path.startsWith("loot_table/") || path.startsWith("loot_tables/")) {
                    lootCount++;
                } else if (path.startsWith("advancement/") || path.startsWith("advancements/")) {
                    advancementCount++;
                } else if (path.startsWith("tags/")) {
                    tagCount++;
                } else if (path.startsWith("worldgen/")) {
                    worldgenCount++;
                }

                Resource memRes = entry.toInMemoryResource();
                JsonElement vanilla;
                registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, true);
                try (Reader r = memRes.openAsReader()) {
                    vanilla = StrictJsonParser.parse(r);
                }

                registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, false);
                JsonElement nativeFromResource;
                try (Reader r = memRes.openAsReader()) {
                    nativeFromResource = StrictJsonParser.parse(r);
                }
                assertDeepJsonParity(vanilla, nativeFromResource, entry.id().toString());

                if ((idx & 7) == 0) {
                    String asText = new String(entry.utf8Bytes(), StandardCharsets.UTF_8);
                    JsonElement nativeFromString = StrictJsonParser.parse(asText);
                    assertDeepJsonParity(vanilla, nativeFromString, entry.id() + "#string");

                    try (Reader plainReader = new InputStreamReader(
                        new ByteArrayInputStream(entry.utf8Bytes()),
                        StandardCharsets.UTF_8
                    )) {
                        JsonElement nativeFromPlainReader = StrictJsonParser.parse(plainReader);
                        assertDeepJsonParity(vanilla, nativeFromPlainReader, entry.id() + "#plainReader");
                    }
                }
            }

            if (recipeCount == 0 || lootCount == 0 || advancementCount == 0 || tagCount == 0 || worldgenCount == 0) {
                throw new IllegalStateException(
                    "Missing required 26.4 data-pack category coverage: recipes=" + recipeCount
                        + ", loot=" + lootCount
                        + ", advancements=" + advancementCount
                        + ", tags=" + tagCount
                        + ", worldgen=" + worldgenCount
                );
            }

            AnvilAssetStatsSnapshot parityDelta = AnvilAssetParser.snapshotStats().minus(beforeParityStats);
            if (parityDelta.documentsParsed() < corpus.size()) {
                throw new IllegalStateException(
                    "Native parser did not execute across data-pack corpus: parsed="
                        + parityDelta.documentsParsed() + " expected>=" + corpus.size()
                );
            }

            verifySyntheticEdgeAndExceptionParity(registry);
            verifyNegativeFaultControls(registry, corpus.get(0).pack());

            LOGGER.info(
                "AssetHarnessSuite parity & fault controls PASSED across {} real 26.4 JSONs "
                    + "(recipes={}, loot={}, advancements={}, tags={}, worldgen={}, nativeDocs={}, bytes={})",
                corpus.size(),
                recipeCount,
                lootCount,
                advancementCount,
                tagCount,
                worldgenCount,
                parityDelta.documentsParsed(),
                parityDelta.bytesScanned()
            );
        } catch (IOException e) {
            throw new IllegalStateException("I/O error during AssetHarnessSuite parity check", e);
        } finally {
            AnvilAssetParser.setFaultMode(AssetLayouts.ANVIL_ASSET_FAULT_NONE);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, false);
        }
    }

    public static void runBenchmarkSuite(ServerLevel level, String loader) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(loader, "loader");

        ModuleRegistry registry = ModuleRegistry.global();
        registry.setForceFallbackOverride(false);
        registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, false);
        AnvilAssetParser.setFaultMode(AssetLayouts.ANVIL_ASSET_FAULT_NONE);

        List<CorpusEntry> fullCorpus = loadDataPackCorpus(level);
        List<CorpusEntry> benchCorpus = selectBenchmarkCorpus(fullCorpus, TARGET_BENCH_CORPUS_CAP);
        if (benchCorpus.size() < 2000) {
            throw new IllegalStateException("Benchmark corpus too small: " + benchCorpus.size());
        }

        long corpusBytesPerPass = 0L;
        Resource[] resources = new Resource[benchCorpus.size()];
        for (int i = 0; i < benchCorpus.size(); i++) {
            CorpusEntry e = benchCorpus.get(i);
            corpusBytesPerPass += e.utf8Bytes().length;
            resources[i] = e.toInMemoryResource();
        }

        try {
            for (int w = 0; w < WARMUP_PAIRS; w++) {
                if ((w & 1) == 0) {
                    runBenchPass(registry, resources, true);
                    runBenchPass(registry, resources, false);
                } else {
                    runBenchPass(registry, resources, false);
                    runBenchPass(registry, resources, true);
                }
            }

            double[] javaMs = new double[MEASURED_PAIRS];
            double[] nativeMs = new double[MEASURED_PAIRS];
            int errorCount = 0;
            boolean checksumMatched = true;
            long referenceChecksum = 0L;
            boolean haveReference = false;

            AnvilAssetStatsSnapshot statsBefore = AnvilAssetParser.snapshotStats();

            for (int p = 0; p < MEASURED_PAIRS; p++) {
                PassOutcome javaOut;
                PassOutcome nativeOut;
                if ((p & 1) == 0) {
                    javaOut = runBenchPass(registry, resources, true);
                    nativeOut = runBenchPass(registry, resources, false);
                } else {
                    nativeOut = runBenchPass(registry, resources, false);
                    javaOut = runBenchPass(registry, resources, true);
                }

                javaMs[p] = javaOut.elapsedMs;
                nativeMs[p] = nativeOut.elapsedMs;
                errorCount += javaOut.errors + nativeOut.errors;

                if (!haveReference) {
                    referenceChecksum = javaOut.checksum;
                    haveReference = true;
                }
                if (javaOut.checksum != nativeOut.checksum || javaOut.checksum != referenceChecksum) {
                    checksumMatched = false;
                    errorCount++;
                }
            }

            AnvilAssetStatsSnapshot statsDelta = AnvilAssetParser.snapshotStats().minus(statsBefore);
            if (errorCount != 0 || !checksumMatched || statsDelta.documentsParsed() <= 0L) {
                throw new IllegalStateException(
                    "Asset benchmark verification failed: errors=" + errorCount
                        + ", checksumMatched=" + checksumMatched
                        + ", stats=" + statsDelta
                );
            }

            double[] javaSorted = javaMs.clone();
            double[] nativeSorted = nativeMs.clone();
            Arrays.sort(javaSorted);
            Arrays.sort(nativeSorted);

            double javaMedian = javaSorted[MEASURED_PAIRS / 2];
            double javaMin = javaSorted[0];
            double javaMax = javaSorted[MEASURED_PAIRS - 1];
            double nativeMedian = nativeSorted[MEASURED_PAIRS / 2];
            double nativeMin = nativeSorted[0];
            double nativeMax = nativeSorted[MEASURED_PAIRS - 1];
            double speedup = javaMedian / Math.max(0.001, nativeMedian);

            String reportJson = String.format(
                Locale.ROOT,
                """
                {
                  "slice": "asset",
                  "loader": "%s",
                  "documents_per_pass": %d,
                  "corpus_bytes_per_pass": %d,
                  "warmup_pairs": %d,
                  "measured_pairs": %d,
                  "error_count": %d,
                  "checksum_matched": %s,
                  "structural_checksum_hex": "%016x",
                  "fallback_java_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
                  "active_native_ms": { "median": %.3f, "min": %.3f, "max": %.3f },
                  "speedup_ratio": %.3f,
                  "work_counters": {
                    "documents_parsed": %d,
                    "bytes_scanned": %d,
                    "tokens_emitted": %d,
                    "strings_unescaped": %d
                  }
                }
                """,
                loader,
                resources.length,
                corpusBytesPerPass,
                WARMUP_PAIRS,
                MEASURED_PAIRS,
                errorCount,
                checksumMatched,
                referenceChecksum,
                javaMedian,
                javaMin,
                javaMax,
                nativeMedian,
                nativeMin,
                nativeMax,
                speedup,
                statsDelta.documentsParsed(),
                statsDelta.bytesScanned(),
                statsDelta.tokensEmitted(),
                statsDelta.stringsUnescaped()
            );

            Path outPath = Path.of("anvil-bench-asset-" + loader + ".json");
            Files.writeString(outPath, reportJson, StandardCharsets.UTF_8);

            LOGGER.info(
                "AssetHarnessSuite benchmark on {}: {} docs ({} bytes/pass), Java median={} ms [{}..{}], "
                    + "Zig native median={} ms [{}..{}], speedup={}x, checksum=0x{}",
                loader,
                resources.length,
                corpusBytesPerPass,
                String.format(Locale.ROOT, "%.3f", javaMedian),
                String.format(Locale.ROOT, "%.3f", javaMin),
                String.format(Locale.ROOT, "%.3f", javaMax),
                String.format(Locale.ROOT, "%.3f", nativeMedian),
                String.format(Locale.ROOT, "%.3f", nativeMin),
                String.format(Locale.ROOT, "%.3f", nativeMax),
                String.format(Locale.ROOT, "%.3f", speedup),
                String.format(Locale.ROOT, "%016x", referenceChecksum)
            );
        } catch (IOException e) {
            throw new IllegalStateException("Failed writing asset benchmark report", e);
        } finally {
            AnvilAssetParser.setFaultMode(AssetLayouts.ANVIL_ASSET_FAULT_NONE);
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, false);
        }
    }

    private record PassOutcome(double elapsedMs, long checksum, int errors) {}

    private static PassOutcome runBenchPass(ModuleRegistry registry, Resource[] corpus, boolean fallbackJava) {
        registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, fallbackJava);
        long checksum = 0x9E3779B97F4A7C15L;
        int errors = 0;
        long t0 = System.nanoTime();
        for (Resource res : corpus) {
            try (Reader reader = res.openAsReader()) {
                JsonElement el = StrictJsonParser.parse(reader);
                checksum = Long.rotateLeft(checksum, 13) ^ structuralDigest(el);
            } catch (Throwable t) {
                errors++;
            }
        }
        long elapsedNs = System.nanoTime() - t0;
        return new PassOutcome(elapsedNs / 1_000_000.0, checksum, errors);
    }

    private static List<CorpusEntry> loadDataPackCorpus(ServerLevel level) {
        ResourceManager rm = level.getServer().getResourceManager();
        List<String> directories = List.of("recipe", "loot_table", "advancement", "tags", "worldgen");
        Map<Identifier, Resource> merged = new java.util.LinkedHashMap<>();
        for (String dir : directories) {
            merged.putAll(rm.listResources(dir, id -> id.getPath().endsWith(".json")));
        }
        List<Map.Entry<Identifier, Resource>> sorted = new ArrayList<>(merged.entrySet());
        sorted.sort(Comparator.comparing(e -> e.getKey().toString()));

        List<CorpusEntry> result = new ArrayList<>(sorted.size());
        for (Map.Entry<Identifier, Resource> entry : sorted) {
            try (InputStream in = entry.getValue().open()) {
                byte[] bytes = in.readAllBytes();
                result.add(new CorpusEntry(entry.getKey(), entry.getValue().source(), bytes));
            } catch (IOException e) {
                throw new IllegalStateException("Failed reading resource " + entry.getKey(), e);
            }
        }
        return result;
    }

    private static List<CorpusEntry> selectBenchmarkCorpus(List<CorpusEntry> full, int cap) {
        if (full.size() <= cap) {
            return full;
        }
        List<CorpusEntry> selected = new ArrayList<>(cap);
        double step = (double) full.size() / (double) cap;
        for (int i = 0; i < cap; i++) {
            int idx = Math.min(full.size() - 1, (int) Math.floor(i * step));
            selected.add(full.get(idx));
        }
        return selected;
    }

    private static void verifySyntheticEdgeAndExceptionParity(ModuleRegistry registry) {
        List<String> validCases = List.of(
            "{\"dup\":1,\"keep\":\"ok\",\"dup\":99}",
            "{\"surrogate\":\"\\uD83D\\uDE00\",\"esc\":\"\\\"\\\\\\/\\b\\f\\n\\r\\t\\u0000\",\"utf8\":\"日本語\"}",
            "{\"nums\":[0,-0,1,-1,255,256,-16,-17,1e5000,99999999999999999999999999]}",
            "[".repeat(255) + "7" + "]".repeat(255),
            "\uFEFF{\"bom\":1}",
            "",
            "null trailing_token"
        );

        for (String doc : validCases) {
            registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, true);
            JsonElement expected = StrictJsonParser.parse(doc);

            registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, false);
            JsonElement actualStr = StrictJsonParser.parse(doc);
            JsonElement actualReader = StrictJsonParser.parse(new StringReader(doc));
            assertDeepJsonParity(expected, actualStr, "synthetic-str:" + doc);
            assertDeepJsonParity(expected, actualReader, "synthetic-reader:" + doc);
        }

        List<String> badCases = List.of(
            "{\"a\":1,}",
            "[1,]",
            "{\"a\":01}",
            "{\"a\":+1}",
            "{\"a\":\"\n\"}",
            "{\"a\":\"\\uD800\"}",
            "{\"a\":\"" + '\uD800' + "\"}",
            "true 99",
            "[".repeat(256) + "1" + "]".repeat(256)
        );

        registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, false);
        for (String bad : badCases) {
            boolean threwStr = false;
            try {
                StrictJsonParser.parse(bad);
            } catch (JsonSyntaxException expectedEx) {
                threwStr = true;
            }
            if (!threwStr) {
                throw new IllegalStateException("Expected JsonSyntaxException on String: " + bad);
            }

            boolean threwReader = false;
            try {
                StrictJsonParser.parse(new StringReader(bad));
            } catch (JsonSyntaxException expectedEx) {
                threwReader = true;
            }
            if (!threwReader) {
                throw new IllegalStateException("Expected JsonSyntaxException on Reader: " + bad);
            }
        }

        boolean threwIo = false;
        try {
            StrictJsonParser.parse(new Reader() {
                @Override
                public int read(char[] cbuf, int off, int len) throws IOException {
                    throw new IOException("forced harness io error");
                }

                @Override
                public void close() {}
            });
        } catch (JsonIOException expectedIo) {
            threwIo = true;
        }
        if (!threwIo) {
            throw new IllegalStateException("Expected JsonIOException from failing Reader");
        }
    }

    private static void verifyNegativeFaultControls(ModuleRegistry registry, PackResources pack) throws IOException {
        byte[] sampleBytes = (
            "{\"type\":\"minecraft:crafting_shaped\",\"label\":\"hello\\n\\\"world\\\"\\uD83D\\uDE00\",\"count\":4}"
        ).getBytes(StandardCharsets.UTF_8);
        Resource sampleRes = new Resource(pack, () -> new ByteArrayInputStream(sampleBytes));

        registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, true);
        JsonElement vanilla;
        try (Reader r = sampleRes.openAsReader()) {
            vanilla = StrictJsonParser.parse(r);
        }

        registry.setModuleDispatchFallbackOverride(AnvilModuleId.ASSET_STARTUP, false);

        AnvilAssetParser.setFaultMode(AssetLayouts.ANVIL_ASSET_FAULT_DROP_LAST_OBJECT_FIELD);
        JsonElement dropped;
        try (Reader r = sampleRes.openAsReader()) {
            dropped = StrictJsonParser.parse(r);
        }
        if (vanilla.equals(dropped) || dropped.getAsJsonObject().has("count")) {
            throw new IllegalStateException("Negative fault DROP_LAST_OBJECT_FIELD failed to drop trailing field");
        }

        AnvilAssetParser.setFaultMode(AssetLayouts.ANVIL_ASSET_FAULT_SKIP_STRING_UNESCAPE);
        JsonElement unescSkipped;
        try (Reader r = sampleRes.openAsReader()) {
            unescSkipped = StrictJsonParser.parse(r);
        }
        if (vanilla.equals(unescSkipped)) {
            throw new IllegalStateException("Negative fault SKIP_STRING_UNESCAPE matched Vanilla unexpectedly");
        }
        String rawLabel = unescSkipped.getAsJsonObject().get("label").getAsString();
        if (!rawLabel.contains("\\n") || !rawLabel.contains("\\uD83D")) {
            throw new IllegalStateException("Negative fault SKIP_STRING_UNESCAPE unescaped string: " + rawLabel);
        }

        AnvilAssetParser.setFaultMode(AssetLayouts.ANVIL_ASSET_FAULT_NONE);
        JsonElement restored;
        try (Reader r = sampleRes.openAsReader()) {
            restored = StrictJsonParser.parse(r);
        }
        assertDeepJsonParity(vanilla, restored, "post-fault-reset");
    }

    private static void assertDeepJsonParity(JsonElement expected, JsonElement actual, String ctx) {
        if (!Objects.equals(expected, actual) || expected.hashCode() != actual.hashCode()) {
            throw new IllegalStateException("JsonElement mismatch at " + ctx + ": expected=" + expected + ", actual=" + actual);
        }
        if (expected.getClass() != actual.getClass()) {
            throw new IllegalStateException("JsonElement class mismatch at " + ctx);
        }
        if (expected.isJsonObject()) {
            List<Map.Entry<String, JsonElement>> ee = List.copyOf(expected.getAsJsonObject().entrySet());
            List<Map.Entry<String, JsonElement>> ae = List.copyOf(actual.getAsJsonObject().entrySet());
            if (ee.size() != ae.size()) {
                throw new IllegalStateException("Object size mismatch at " + ctx);
            }
            for (int i = 0; i < ee.size(); i++) {
                if (!ee.get(i).getKey().equals(ae.get(i).getKey())) {
                    throw new IllegalStateException(
                        "Object key order mismatch at " + ctx + " index " + i
                            + ": expected=" + ee.get(i).getKey() + ", actual=" + ae.get(i).getKey()
                    );
                }
                assertDeepJsonParity(ee.get(i).getValue(), ae.get(i).getValue(), ctx + "." + ee.get(i).getKey());
            }
        } else if (expected.isJsonArray()) {
            JsonArray ea = expected.getAsJsonArray();
            JsonArray aa = actual.getAsJsonArray();
            if (ea.size() != aa.size()) {
                throw new IllegalStateException("Array size mismatch at " + ctx);
            }
            for (int i = 0; i < ea.size(); i++) {
                assertDeepJsonParity(ea.get(i), aa.get(i), ctx + "[" + i + "]");
            }
        } else if (expected.isJsonPrimitive()) {
            JsonPrimitive ep = expected.getAsJsonPrimitive();
            JsonPrimitive ap = actual.getAsJsonPrimitive();
            if (ep.isBoolean() != ap.isBoolean() || ep.isNumber() != ap.isNumber() || ep.isString() != ap.isString()) {
                throw new IllegalStateException("Primitive type mismatch at " + ctx);
            }
            if (!ep.getAsString().equals(ap.getAsString())) {
                throw new IllegalStateException("Primitive getAsString mismatch at " + ctx);
            }
            if (ep.isNumber()) {
                if (ep.getAsNumber().getClass() != ap.getAsNumber().getClass()) {
                    throw new IllegalStateException("Number class mismatch at " + ctx);
                }
                if (Double.doubleToRawLongBits(ep.getAsDouble()) != Double.doubleToRawLongBits(ap.getAsDouble())) {
                    throw new IllegalStateException("Number double bits mismatch at " + ctx);
                }
            }
        }
    }

    private static long structuralDigest(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return 0x517CC1B727220A95L;
        }
        if (el.isJsonObject()) {
            long h = 0x243F6A8885A308D3L;
            int idx = 0;
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                long kh = e.getKey().hashCode() * 0x9E3779B97F4A7C15L;
                long vh = structuralDigest(e.getValue());
                h = Long.rotateLeft(h ^ (kh + vh + idx), 17) * 0xBF58476D1CE4E5B9L;
                idx++;
            }
            return h ^ idx;
        }
        if (el.isJsonArray()) {
            long h = 0x13198A2E03707344L;
            JsonArray arr = el.getAsJsonArray();
            int n = arr.size();
            for (int i = 0; i < n; i++) {
                h = Long.rotateLeft(h ^ (structuralDigest(arr.get(i)) + i), 11) * 0x94D049BB133111EBL;
            }
            return h ^ n;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (p.isBoolean()) {
            return p.getAsBoolean() ? 0xA4093822299F31D0L : 0x082EFA98EC4E6C89L;
        }
        if (p.isNumber()) {
            return 0x452821E638D01377L ^ ((long) p.getAsString().hashCode() * 0x9E3779B97F4A7C15L);
        }
        return 0xBE5466CF34E90C6CL ^ ((long) p.getAsString().hashCode() * 0xBF58476D1CE4E5B9L);
    }
}
