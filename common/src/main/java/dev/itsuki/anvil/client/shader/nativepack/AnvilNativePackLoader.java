package dev.itsuki.anvil.client.shader.nativepack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.itsuki.anvil.client.shader.ir.CompiledShaderGraph;
import dev.itsuki.anvil.client.shader.ir.ExternalTextureDesc;
import dev.itsuki.anvil.client.shader.ir.PackFrontendKind;
import dev.itsuki.anvil.client.shader.ir.PostPassDesc;
import dev.itsuki.anvil.client.shader.ir.ResolutionScale;
import dev.itsuki.anvil.client.shader.ir.ShaderOptionSchema;
import dev.itsuki.anvil.client.shader.ir.ShaderOptionSchema.Kind;
import dev.itsuki.anvil.client.shader.ir.ShaderOptionSchema.OptionEntry;
import dev.itsuki.anvil.client.shader.ir.ShadowPassDesc;
import dev.itsuki.anvil.client.shader.ir.TargetDesc;
import dev.itsuki.anvil.client.shader.ir.TextureFormatSpec;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class AnvilNativePackLoader {
    public static final String MANIFEST_NAME = "anvil-shader.json";
    public static final String BUILTIN_NATIVE_4K_ID = "builtin:anvil_native_4k";
    public static final String BUILTIN_NATIVE_4K_DISPLAY = "Anvil Native 4K";
    private static final String BUILTIN_RESOURCE_ROOT = "/assets/anvil/shaderpacks/anvil_native_4k/";

    private AnvilNativePackLoader() {}

    public static boolean isBuiltinId(String id) {
        return BUILTIN_NATIVE_4K_ID.equals(id);
    }

    public static boolean isNativePack(Path path) {
        if (path == null || !Files.exists(path)) {
            return false;
        }
        if (Files.isDirectory(path)) {
            return Files.isRegularFile(path.resolve(MANIFEST_NAME));
        }
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!name.endsWith(".zip")) {
            return false;
        }
        try (ZipFile zip = new ZipFile(path.toFile())) {
            return findZipManifest(zip) != null;
        } catch (IOException ignored) {
            return false;
        }
    }

    public static CompiledShaderGraph loadBuiltin(String presetName, Map<String, String> overrides) throws IOException {
        String manifestJson = readClasspathUtf8(BUILTIN_RESOURCE_ROOT + MANIFEST_NAME);
        return parseAndCompile(
            BUILTIN_NATIVE_4K_ID,
            manifestJson,
            relPath -> readClasspathUtf8(BUILTIN_RESOURCE_ROOT + stripLeadingSlash(relPath)),
            presetName,
            overrides
        );
    }

    public static CompiledShaderGraph loadFromPath(Path packPath, String presetName, Map<String, String> overrides) throws IOException {
        Objects.requireNonNull(packPath, "packPath");
        if (Files.isDirectory(packPath)) {
            Path manifest = packPath.resolve(MANIFEST_NAME);
            if (!Files.isRegularFile(manifest)) {
                throw new IOException("Missing " + MANIFEST_NAME + " in " + packPath);
            }
            String json = Files.readString(manifest, StandardCharsets.UTF_8);
            String id = packPath.getFileName() != null ? packPath.getFileName().toString() : packPath.toString();
            return parseAndCompile(
                id,
                json,
                relPath -> Files.readString(packPath.resolve(stripLeadingSlash(relPath)), StandardCharsets.UTF_8),
                presetName,
                overrides
            );
        }
        try (ZipFile zip = new ZipFile(packPath.toFile())) {
            ZipEntry manifestEntry = findZipManifest(zip);
            if (manifestEntry == null) {
                throw new IOException("Missing " + MANIFEST_NAME + " in " + packPath);
            }
            String prefix = "";
            String entryName = manifestEntry.getName();
            int slash = entryName.lastIndexOf('/');
            if (slash >= 0) {
                prefix = entryName.substring(0, slash + 1);
            }
            String json = readZipUtf8(zip, manifestEntry);
            final String rootPrefix = prefix;
            String id = packPath.getFileName() != null ? packPath.getFileName().toString() : packPath.toString();
            return parseAndCompile(
                id,
                json,
                relPath -> {
                    ZipEntry target = zip.getEntry(rootPrefix + stripLeadingSlash(relPath));
                    if (target == null) {
                        throw new IOException("Missing shader file in zip: " + relPath);
                    }
                    return readZipUtf8(zip, target);
                },
                presetName,
                overrides
            );
        }
    }

    @FunctionalInterface
    public interface TextResourceReader {
        String readUtf8(String relativePath) throws IOException;
    }

    public static CompiledShaderGraph parseAndCompile(
        String packId,
        String manifestJson,
        TextResourceReader reader,
        String presetName,
        Map<String, String> overrides
    ) throws IOException {
        Objects.requireNonNull(packId, "packId");
        Objects.requireNonNull(manifestJson, "manifestJson");
        Objects.requireNonNull(reader, "reader");

        JsonObject root;
        try {
            root = JsonParser.parseString(manifestJson).getAsJsonObject();
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Invalid anvil-shader.json: " + ex.getMessage(), ex);
        }

        int schemaVersion = root.has("schemaVersion") ? root.get("schemaVersion").getAsInt() : 1;
        if (schemaVersion != 1) {
            throw new IllegalArgumentException("Unsupported anvil-shader.json schemaVersion: " + schemaVersion);
        }
        String displayName = root.has("displayName") ? root.get("displayName").getAsString() : packId;

        ShaderOptionSchema optionSchema = parseOptionSchema(root);
        Map<String, String> resolvedStrings = optionSchema.resolveStringValues(presetName, overrides);
        Map<String, Float> resolvedFloats = optionSchema.resolveFloatValues(presetName, overrides);
        String defineBlock = buildDefineBlock(optionSchema, resolvedStrings);

        List<TargetDesc> targets = parseTargets(root);
        List<ExternalTextureDesc> externalTextures = parseExternalTextures(root);
        ShadowPassDesc shadowPass = parseShadowPass(root, reader, defineBlock, resolvedFloats);

        List<PostPassDesc> postPasses = new ArrayList<>();
        PostPassDesc finalPass = null;
        if (!root.has("passes") || !root.get("passes").isJsonArray()) {
            throw new IllegalArgumentException("anvil-shader.json must declare a 'passes' array");
        }
        for (JsonElement el : root.getAsJsonArray("passes")) {
            JsonObject p = el.getAsJsonObject();
            String name = requireString(p, "name");
            String vshPath = requireString(p, "vertex");
            String fshPath = requireString(p, "fragment");
            String vshRaw = reader.readUtf8(vshPath);
            String fshRaw = reader.readUtf8(fshPath);
            String vshSrc = injectDefinesAfterVersion(vshRaw, defineBlock);
            String fshSrc = injectDefinesAfterVersion(fshRaw, defineBlock);

            int[] outputs = parseIntArray(p.getAsJsonArray("outputs"));
            if (outputs.length > PostPassDesc.MAX_MRT_OUTPUTS) {
                throw new IllegalArgumentException(
                    "Pass '" + name + "' declares " + outputs.length + " MRT outputs (max " + PostPassDesc.MAX_MRT_OUTPUTS + ")"
                );
            }
            List<String> inputs = parseStringList(p.getAsJsonArray("inputs"));
            boolean writesMain = p.has("writesMainTarget") && p.get("writesMainTarget").getAsBoolean();
            boolean clearOnLoad = !p.has("clearOnLoad") || p.get("clearOnLoad").getAsBoolean();
            ResolutionScale scale = p.has("scale") ? ResolutionScale.parse(p.get("scale").getAsString()) : ResolutionScale.full();

            PostPassDesc pass = new PostPassDesc(
                name,
                vshSrc,
                fshSrc,
                vshPath,
                fshPath,
                outputs,
                inputs,
                writesMain,
                clearOnLoad,
                scale
            );
            if (writesMain || "final".equals(name)) {
                finalPass = pass;
            } else {
                postPasses.add(pass);
            }
        }

        if (postPasses.isEmpty() && finalPass == null) {
            throw new IllegalArgumentException("anvil-shader.json defines no executable passes");
        }

        return new CompiledShaderGraph(
            packId,
            displayName,
            PackFrontendKind.NATIVE,
            targets,
            externalTextures,
            shadowPass,
            postPasses,
            finalPass,
            optionSchema,
            resolvedFloats,
            resolvedStrings
        );
    }

    public static String injectDefinesAfterVersion(String glsl, String defineBlock) {
        if (glsl == null || glsl.isEmpty() || defineBlock == null || defineBlock.isEmpty()) {
            return glsl == null ? "" : glsl;
        }
        int verIdx = glsl.indexOf("#version");
        if (verIdx < 0) {
            return defineBlock + glsl;
        }
        int newlineIdx = glsl.indexOf('\n', verIdx);
        if (newlineIdx < 0) {
            return glsl + "\n" + defineBlock;
        }
        return glsl.substring(0, newlineIdx + 1) + defineBlock + glsl.substring(newlineIdx + 1);
    }

    private static String buildDefineBlock(ShaderOptionSchema schema, Map<String, String> resolvedStrings) {
        if (schema.options().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (OptionEntry opt : schema.options()) {
            String val = resolvedStrings.getOrDefault(opt.key(), opt.defaultValue());
            String macroVal = switch (opt.kind()) {
                case BOOL -> ("true".equalsIgnoreCase(val) || "1".equals(val)) ? "1" : "0";
                case ENUM -> {
                    int idx = opt.allowedValues().indexOf(val);
                    yield Integer.toString(Math.max(0, idx));
                }
                case INT -> {
                    try {
                        yield Integer.toString((int) Math.round(Double.parseDouble(val)));
                    } catch (NumberFormatException ignored) {
                        yield "0";
                    }
                }
                case FLOAT -> {
                    try {
                        yield Float.toString(Float.parseFloat(val));
                    } catch (NumberFormatException ignored) {
                        yield "0.0";
                    }
                }
            };
            sb.append("#define ").append(opt.key()).append(' ').append(macroVal).append('\n');
        }
        return sb.toString();
    }

    private static ShaderOptionSchema parseOptionSchema(JsonObject root) {
        List<OptionEntry> entries = new ArrayList<>();
        Map<String, String> enLabels = new LinkedHashMap<>();
        Map<String, String> jaLabels = new LinkedHashMap<>();
        if (root.has("options") && root.get("options").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("options")) {
                JsonObject o = el.getAsJsonObject();
                String key = requireString(o, "key");
                String typeStr = requireString(o, "type").toUpperCase(Locale.ROOT);
                Kind kind = switch (typeStr) {
                    case "BOOL", "BOOLEAN" -> Kind.BOOL;
                    case "ENUM", "STRING" -> Kind.ENUM;
                    case "INT", "INTEGER" -> Kind.INT;
                    case "FLOAT" -> Kind.FLOAT;
                    default -> throw new IllegalArgumentException("Unsupported option type '" + typeStr + "' for " + key);
                };
                String defaultVal = o.has("default") ? o.get("default").getAsString() : "";
                List<String> values = parseStringList(o.getAsJsonArray("values"));
                float min = o.has("min") ? o.get("min").getAsFloat() : 0.0f;
                float max = o.has("max") ? o.get("max").getAsFloat() : 1.0f;
                float step = o.has("step") ? o.get("step").getAsFloat() : 0.05f;
                boolean slider = o.has("slider") ? o.get("slider").getAsBoolean() : (kind == Kind.FLOAT || kind == Kind.INT);
                if (o.has("labelEn")) {
                    enLabels.put("option." + key, o.get("labelEn").getAsString());
                }
                if (o.has("labelJa")) {
                    jaLabels.put("option." + key, o.get("labelJa").getAsString());
                }
                entries.add(new OptionEntry(key, kind, defaultVal, values, min, max, step, slider));
            }
        }
        Map<String, Map<String, String>> presets = new LinkedHashMap<>();
        if (root.has("presets") && root.get("presets").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("presets").entrySet()) {
                Map<String, String> vals = new LinkedHashMap<>();
                JsonObject po = e.getValue().getAsJsonObject();
                for (Map.Entry<String, JsonElement> kv : po.entrySet()) {
                    vals.put(kv.getKey(), kv.getValue().getAsString());
                }
                presets.put(e.getKey(), vals);
            }
        }
        String defaultPreset = root.has("defaultPreset") ? root.get("defaultPreset").getAsString() : "";
        return new ShaderOptionSchema(entries, presets, defaultPreset, enLabels, jaLabels);
    }

    private static List<TargetDesc> parseTargets(JsonObject root) {
        List<TargetDesc> targets = new ArrayList<>();
        if (!root.has("targets") || !root.get("targets").isJsonArray()) {
            return targets;
        }
        for (JsonElement el : root.getAsJsonArray("targets")) {
            JsonObject t = el.getAsJsonObject();
            int slot = t.get("slot").getAsInt();
            String name = requireString(t, "name");
            TextureFormatSpec format = TextureFormatSpec.parseStrict(requireString(t, "format"));
            ResolutionScale scale = t.has("scale")
                ? ResolutionScale.parse(t.get("scale").getAsString())
                : ResolutionScale.full();
            boolean persistent = t.has("persistentHistory") && t.get("persistentHistory").getAsBoolean();
            boolean clearEachFrame = !t.has("clearEachFrame") || t.get("clearEachFrame").getAsBoolean();
            targets.add(new TargetDesc(slot, name, format, scale, persistent, clearEachFrame, null));
        }
        return targets;
    }

    private static List<ExternalTextureDesc> parseExternalTextures(JsonObject root) {
        List<ExternalTextureDesc> out = new ArrayList<>();
        if (!root.has("textures") || !root.get("textures").isJsonArray()) {
            return out;
        }
        for (JsonElement el : root.getAsJsonArray("textures")) {
            JsonObject tx = el.getAsJsonObject();
            String uniform = requireString(tx, "uniform");
            String kindStr = tx.has("kind") ? tx.get("kind").getAsString().toUpperCase(Locale.ROOT) : "PNG_RESOURCE";
            ExternalTextureDesc.Kind kind = switch (kindStr) {
                case "NOISE256", "PROCEDURAL_NOISE_256" -> ExternalTextureDesc.Kind.PROCEDURAL_NOISE_256;
                case "PNG", "PNG_RESOURCE" -> ExternalTextureDesc.Kind.PNG_RESOURCE;
                default -> throw new IllegalArgumentException("Unsupported texture kind: " + kindStr);
            };
            String path = tx.has("path") ? tx.get("path").getAsString() : "";
            int width = tx.has("width") ? tx.get("width").getAsInt() : (kind == ExternalTextureDesc.Kind.PROCEDURAL_NOISE_256 ? 256 : 0);
            int height = tx.has("height") ? tx.get("height").getAsInt() : (kind == ExternalTextureDesc.Kind.PROCEDURAL_NOISE_256 ? 256 : 0);
            boolean linear = !tx.has("linear") || tx.get("linear").getAsBoolean();
            boolean repeat = tx.has("repeat") && tx.get("repeat").getAsBoolean();
            out.add(new ExternalTextureDesc(uniform, path, kind, width, height, linear, repeat));
        }
        return out;
    }

    private static ShadowPassDesc parseShadowPass(
        JsonObject root,
        TextResourceReader reader,
        String defineBlock,
        Map<String, Float> resolvedFloats
    ) throws IOException {
        if (!root.has("shadow") || !root.get("shadow").isJsonObject()) {
            return null;
        }
        JsonObject s = root.getAsJsonObject("shadow");
        boolean enabled = !s.has("enabled") || s.get("enabled").getAsBoolean();
        if (s.has("enabledOption")) {
            String optKey = s.get("enabledOption").getAsString();
            Float optVal = resolvedFloats.get(optKey);
            if (optVal != null) {
                enabled = optVal > 0.5f;
            }
        }
        int res = s.has("resolution") ? s.get("resolution").getAsInt() : 1024;
        float dist = s.has("distance") ? s.get("distance").getAsFloat() : 128.0f;
        float rot = s.has("sunPathRotation") ? s.get("sunPathRotation").getAsFloat() : -35.0f;
        String vshPath = s.has("vertex") ? s.get("vertex").getAsString() : "";
        String fshPath = s.has("fragment") ? s.get("fragment").getAsString() : "";
        String vshSrc = vshPath.isEmpty() ? "" : injectDefinesAfterVersion(reader.readUtf8(vshPath), defineBlock);
        String fshSrc = fshPath.isEmpty() ? "" : injectDefinesAfterVersion(reader.readUtf8(fshPath), defineBlock);
        return new ShadowPassDesc(enabled, res, dist, rot, vshSrc, fshSrc, vshPath, fshPath);
    }

    private static String requireString(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            throw new IllegalArgumentException("Missing required field: " + key);
        }
        String val = obj.get(key).getAsString();
        if (val.isBlank()) {
            throw new IllegalArgumentException("Field must not be blank: " + key);
        }
        return val;
    }

    private static int[] parseIntArray(JsonArray arr) {
        if (arr == null || arr.isEmpty()) {
            return new int[0];
        }
        int[] out = new int[arr.size()];
        for (int i = 0; i < arr.size(); i++) {
            out[i] = arr.get(i).getAsInt();
        }
        return out;
    }

    private static List<String> parseStringList(JsonArray arr) {
        if (arr == null || arr.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(arr.size());
        for (JsonElement el : arr) {
            out.add(el.getAsString());
        }
        return out;
    }

    private static ZipEntry findZipManifest(ZipFile zip) {
        ZipEntry direct = zip.getEntry(MANIFEST_NAME);
        if (direct != null && !direct.isDirectory()) {
            return direct;
        }
        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry e = entries.nextElement();
            if (!e.isDirectory() && e.getName().endsWith("/" + MANIFEST_NAME)) {
                return e;
            }
        }
        return null;
    }

    private static String readZipUtf8(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String readClasspathUtf8(String resourcePath) throws IOException {
        try (InputStream in = AnvilNativePackLoader.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IOException("Missing built-in shader resource: " + resourcePath);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String stripLeadingSlash(String path) {
        String p = path == null ? "" : path.trim();
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        return p;
    }
}
