package dev.itsuki.anvil.client.shader;

import dev.itsuki.anvil.client.shader.AnvilShaderpackSource.FileEntrySlice;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import dev.itsuki.anvil.client.shader.nativepack.AnvilNativePackLoader;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AnvilShaderOptionParser {
    private static final char SLASH = (char) 47;
    private static final String LINE_PREFIX = String.valueOf(SLASH) + SLASH;
    private static final Pattern DEFINE_PATTERN = Pattern.compile(
        "^\\s*#define\\s+([A-Za-z_][A-Za-z0-9_]*)\\s+([^\\s]+)(?:\\s*\\[([^\\]]+)\\])?.*$"
    );
    private static final Pattern FLAG_DEFINE_PATTERN = Pattern.compile(
        "^\\s*#define\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*$"
    );
    private static final Pattern COMMENTED_DEFINE_PATTERN = Pattern.compile(
        "^\\s*" + Pattern.quote(LINE_PREFIX) + "\\s*#define\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*$"
    );
    private static final Pattern CONST_PATTERN = Pattern.compile(
        "^\\s*const\\s+(int|float|bool)\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*([^;]+);"
    );

    public enum OptionKind {
        BOOLEAN,
        STRING_OR_ENUM,
        INT,
        FLOAT
    }

    public record ShaderOption(
        String key,
        OptionKind kind,
        String defaultValue,
        List<String> allowedValues,
        boolean slider,
        boolean defineOption,
        String constType
    ) {}

    public record ParsedPackOptions(
        Map<String, ShaderOption> options,
        List<String> rootScreenEntries,
        Map<String, List<String>> subScreens,
        Set<String> sliders,
        Map<String, Map<String, String>> profiles,
        Map<String, String> langEnUs,
        Map<String, String> langJaJp,
        Map<String, String> formatConstants
    ) {
        public String label(String key, String languageCode) {
            boolean ja = languageCode != null && languageCode.toLowerCase(Locale.ROOT).startsWith("ja");
            String fullKey = "option." + key;
            if (ja && langJaJp.containsKey(fullKey)) {
                return langJaJp.get(fullKey);
            }
            if (langEnUs.containsKey(fullKey)) {
                return langEnUs.get(fullKey);
            }
            return key;
        }

        public String comment(String key, String languageCode) {
            boolean ja = languageCode != null && languageCode.toLowerCase(Locale.ROOT).startsWith("ja");
            String fullKey = "option." + key + ".comment";
            if (ja && langJaJp.containsKey(fullKey)) {
                return langJaJp.get(fullKey);
            }
            return langEnUs.getOrDefault(fullKey, "");
        }

        public String screenLabel(String screenName, String languageCode) {
            boolean ja = languageCode != null && languageCode.toLowerCase(Locale.ROOT).startsWith("ja");
            String fullKey = "screen." + screenName;
            if (ja && langJaJp.containsKey(fullKey)) {
                return langJaJp.get(fullKey);
            }
            if (langEnUs.containsKey(fullKey)) {
                return langEnUs.get(fullKey);
            }
            return screenName;
        }

        public String profileLabel(String profileName, String languageCode) {
            boolean ja = languageCode != null && languageCode.toLowerCase(Locale.ROOT).startsWith("ja");
            String fullKey = "profile." + profileName;
            if (ja && langJaJp.containsKey(fullKey)) {
                return langJaJp.get(fullKey);
            }
            if (langEnUs.containsKey(fullKey)) {
                return langEnUs.get(fullKey);
            }
            return profileName;
        }

        public String valueLabel(String key, String value, String languageCode) {
            boolean ja = languageCode != null && languageCode.toLowerCase(Locale.ROOT).startsWith("ja");
            String fullKey = "value." + key + "." + value;
            if (ja && langJaJp.containsKey(fullKey)) {
                return langJaJp.get(fullKey);
            }
            if (langEnUs.containsKey(fullKey)) {
                return langEnUs.get(fullKey);
            }
            return value;
        }

        public String detectActiveProfile(Map<String, String> overrides) {
            for (Map.Entry<String, Map<String, String>> entry : profiles.entrySet()) {
                Map<String, String> target = entry.getValue();
                boolean matches = true;
                for (Map.Entry<String, String> kv : target.entrySet()) {
                    ShaderOption opt = options.get(kv.getKey());
                    String effective = overrides.getOrDefault(kv.getKey(), opt != null ? opt.defaultValue() : "");
                    if (!Objects.equals(effective, kv.getValue())) {
                        matches = false;
                        break;
                    }
                }
                if (matches && !target.isEmpty()) {
                    return entry.getKey();
                }
            }
            return "Custom";
        }
    }

    private AnvilShaderOptionParser() {}

    public static ParsedPackOptions parse(AnvilShaderpackSource source) {
        Objects.requireNonNull(source, "source");
        ParsedPackOptions cached = source.cachedOptions();
        if (cached != null) {
            return cached;
        }
        Map<String, String> props = AnvilShaderpackLoader.parsePropertiesJava(source.propertiesUtf8());

        Set<String> sliders = parseTokenSet(props.get("sliders"));
        List<String> rootScreen = parseScreenTokens(props.get("screen"));
        Map<String, List<String>> subScreens = new LinkedHashMap<>();
        Map<String, Map<String, String>> profiles = new LinkedHashMap<>();

        for (Map.Entry<String, String> entry : props.entrySet()) {
            String k = entry.getKey();
            String v = entry.getValue();
            if (k.startsWith("screen.") && k.length() > "screen.".length()) {
                String subName = k.substring("screen.".length());
                subScreens.put(subName, parseScreenTokens(v));
            } else if (k.startsWith("profile.") && k.length() > "profile.".length()) {
                String profName = k.substring("profile.".length());
                Map<String, String> profMap = parseProfileValues(v);
                if (!profMap.isEmpty()) {
                    profiles.put(profName, Collections.unmodifiableMap(profMap));
                }
            }
        }

        Map<String, String> langEn = new LinkedHashMap<>();
        Map<String, String> langJa = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> le : source.langFiles().entrySet()) {
            String path = le.getKey();
            if (path.endsWith("en_us.lang")) {
                langEn.putAll(parseLangFile(le.getValue()));
            } else if (path.endsWith("ja_jp.lang")) {
                langJa.putAll(parseLangFile(le.getValue()));
            }
        }

        Map<String, ShaderOption> options = new LinkedHashMap<>();
        Map<String, String> formatConstants = new LinkedHashMap<>();
        for (Map.Entry<String, String> pe : props.entrySet()) {
            if (isFormatPropertyKey(pe.getKey())) {
                formatConstants.put(pe.getKey(), pe.getValue().trim());
            }
        }

        List<FileEntrySlice> files = source.files();
        for (int i = 0; i < files.size(); i++) {
            String content = source.readFileDataString(i);
            scanGlslOptions(content, sliders, options, formatConstants);
        }

        ParsedPackOptions result = new ParsedPackOptions(
            Collections.unmodifiableMap(options),
            Collections.unmodifiableList(rootScreen),
            Collections.unmodifiableMap(subScreens),
            Collections.unmodifiableSet(sliders),
            Collections.unmodifiableMap(profiles),
            Collections.unmodifiableMap(langEn),
            Collections.unmodifiableMap(langJa),
            Collections.unmodifiableMap(formatConstants)
        );
        source.setCachedOptions(result);
        return result;
    }

    public static Map<String, String> parseLangFile(byte[] utf8) {
        if (utf8 == null || utf8.length == 0) {
            return Map.of();
        }
        String text = new String(utf8, StandardCharsets.UTF_8);
        Map<String, String> out = new LinkedHashMap<>();
        int start = 0;
        int n = text.length();
        while (start < n) {
            int nl = text.indexOf('\n', start);
            String line = nl < 0 ? text.substring(start) : text.substring(start, nl);
            start = nl < 0 ? n : nl + 1;
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq > 0) {
                String key = line.substring(0, eq).trim();
                String val = line.substring(eq + 1).trim();
                if (!key.isEmpty()) {
                    out.put(key, val);
                }
            }
        }
        return Collections.unmodifiableMap(out);
    }

    public static Path optionConfigPath(Path gameDir, String packName) {
        Path base = gameDir != null ? gameDir : Path.of(".");
        String fileBase;
        if (AnvilNativePackLoader.BUILTIN_NATIVE_4K_ID.equals(packName)
            || AnvilNativePackLoader.BUILTIN_NATIVE_4K_DISPLAY.equals(packName)) {
            fileBase = "anvil_native_4k";
        } else {
            fileBase = packName == null ? "default" : packName.replaceAll("[<>:\"/\\\\|?*]", "_");
        }
        return base.resolve("shaderpacks").resolve(fileBase + ".txt");
    }

    public static Map<String, String> loadOverrides(Path txtPath) {
        if (txtPath == null || !Files.isRegularFile(txtPath)) {
            return new LinkedHashMap<>();
        }
        try {
            String text = Files.readString(txtPath, StandardCharsets.UTF_8);
            return parseOverrideText(text);
        } catch (IOException e) {
            return new LinkedHashMap<>();
        }
    }

    public static Map<String, String> parseOverrideText(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        int start = 0;
        int n = text.length();
        while (start < n) {
            int nl = text.indexOf('\n', start);
            String line = nl < 0 ? text.substring(start) : text.substring(start, nl);
            start = nl < 0 ? n : nl + 1;
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq > 0) {
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if (!k.isEmpty()) {
                    out.put(k, v);
                }
            }
        }
        return out;
    }

    public static String serializeOverrides(Map<String, String> overrides) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : overrides.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        return sb.toString();
    }

    public static void saveOverrides(Path txtPath, Map<String, String> overrides) throws IOException {
        Objects.requireNonNull(txtPath, "txtPath");
        Path parent = txtPath.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(txtPath, serializeOverrides(overrides), StandardCharsets.UTF_8);
    }

    public static AnvilShaderpackSource applyOverridesToSource(
        AnvilShaderpackSource base,
        ParsedPackOptions parsed,
        Map<String, String> overrides,
        boolean injectLabPbrMacros
    ) {
        Objects.requireNonNull(base, "base");
        boolean hasOverrides = overrides != null && !overrides.isEmpty();
        if (!hasOverrides && !injectLabPbrMacros) {
            return base;
        }
        Map<String, byte[]> replacements = new LinkedHashMap<>();
        List<FileEntrySlice> files = base.files();
        for (int i = 0; i < files.size(); i++) {
            String path = files.get(i).path();
            String raw = base.readFileDataString(i);
            String updated = rewriteGlslWithOverrides(raw, path, parsed, hasOverrides ? overrides : Map.of(), injectLabPbrMacros);
            if (!updated.equals(raw)) {
                replacements.put(path, updated.getBytes(StandardCharsets.UTF_8));
            }
        }
        return replacements.isEmpty() ? base : AnvilShaderpackSource.withReplacedFiles(base, replacements);
    }

    private static String rewriteGlslWithOverrides(
        String raw,
        String path,
        ParsedPackOptions parsed,
        Map<String, String> overrides,
        boolean injectLabPbrMacros
    ) {
        String[] lines = raw.split("\n", -1);
        StringBuilder sb = new StringBuilder(raw.length() + 128);
        boolean changed = false;
        boolean pbrInjected = !injectLabPbrMacros || !isStageFile(path);

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            String outLine = trimmed;

            if (!overrides.isEmpty()) {
                Matcher cd = COMMENTED_DEFINE_PATTERN.matcher(trimmed);
                if (cd.matches()) {
                    String key = cd.group(1);
                    String val = overrides.get(key);
                    if ("true".equalsIgnoreCase(val) || "1".equals(val)) {
                        outLine = "#define " + key;
                        changed = true;
                    }
                } else {
                    Matcher fd = FLAG_DEFINE_PATTERN.matcher(trimmed);
                    if (fd.matches()) {
                        String key = fd.group(1);
                        String val = overrides.get(key);
                        if ("false".equalsIgnoreCase(val) || "0".equals(val)) {
                            outLine = LINE_PREFIX + " #define " + key;
                            changed = true;
                        }
                    } else {
                        Matcher dm = DEFINE_PATTERN.matcher(trimmed);
                        if (dm.matches()) {
                            String key = dm.group(1);
                            String val = overrides.get(key);
                            if (val != null) {
                                outLine = "#define " + key + " " + val;
                                changed = true;
                            }
                        } else {
                            Matcher cm = CONST_PATTERN.matcher(trimmed);
                            if (cm.matches()) {
                                String type = cm.group(1);
                                String key = cm.group(2);
                                String val = overrides.get(key);
                                if (val != null) {
                                    outLine = "const " + type + " " + key + " = " + val + ";";
                                    changed = true;
                                }
                            }
                        }
                    }
                }
            }

            if (i == 0 && !pbrInjected && trimmed.trim().startsWith("#version")) {
                sb.append(outLine).append('\n');
                sb.append("#ifndef MC_TEXTURE_FORMAT_LAB_PBR\n");
                sb.append("#define MC_TEXTURE_FORMAT_LAB_PBR 1\n");
                sb.append("#endif\n");
                sb.append("#ifndef MC_TEXTURE_FORMAT_LAB_PBR_1_3\n");
                sb.append("#define MC_TEXTURE_FORMAT_LAB_PBR_1_3 1\n");
                sb.append("#endif\n");
                pbrInjected = true;
                changed = true;
                continue;
            }

            sb.append(outLine);
            if (i < lines.length - 1) {
                sb.append('\n');
            }
        }

        if (!pbrInjected) {
            return "#ifndef MC_TEXTURE_FORMAT_LAB_PBR\n"
                + "#define MC_TEXTURE_FORMAT_LAB_PBR 1\n"
                + "#endif\n"
                + "#ifndef MC_TEXTURE_FORMAT_LAB_PBR_1_3\n"
                + "#define MC_TEXTURE_FORMAT_LAB_PBR_1_3 1\n"
                + "#endif\n"
                + sb;
        }
        return changed ? sb.toString() : raw;
    }

    private static boolean isStageFile(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".vsh") || lower.endsWith(".fsh");
    }

    private static void scanGlslOptions(
        String content,
        Set<String> sliders,
        Map<String, ShaderOption> out,
        Map<String, String> formatConstants
    ) {
        int start = 0;
        int n = content.length();
        while (start < n) {
            int nl = content.indexOf('\n', start);
            String line = nl < 0 ? content.substring(start) : content.substring(start, nl);
            start = nl < 0 ? n : nl + 1;
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }

            Matcher cd = COMMENTED_DEFINE_PATTERN.matcher(line);
            if (cd.matches()) {
                String key = cd.group(1);
                if (!out.containsKey(key) && !isReservedMacro(key)) {
                    out.put(key, new ShaderOption(key, OptionKind.BOOLEAN, "false", List.of("false", "true"), false, true, ""));
                }
                continue;
            }

            Matcher fd = FLAG_DEFINE_PATTERN.matcher(line);
            if (fd.matches()) {
                String key = fd.group(1);
                if (!out.containsKey(key) && !isReservedMacro(key)) {
                    out.put(key, new ShaderOption(key, OptionKind.BOOLEAN, "true", List.of("false", "true"), false, true, ""));
                }
                continue;
            }

            Matcher dm = DEFINE_PATTERN.matcher(line);
            if (dm.matches()) {
                String key = dm.group(1);
                String val = dm.group(2);
                String bracket = dm.group(3);
                if (isReservedMacro(key) || out.containsKey(key)) {
                    continue;
                }
                List<String> allowed = parseBracketValues(bracket);
                OptionKind kind = inferKind(val, allowed);
                if (allowed.isEmpty() && kind == OptionKind.BOOLEAN) {
                    allowed = List.of("false", "true");
                }
                out.put(key, new ShaderOption(key, kind, val, allowed, sliders.contains(key), true, ""));
                continue;
            }

            Matcher cm = CONST_PATTERN.matcher(line);
            if (cm.matches()) {
                String type = cm.group(1);
                String key = cm.group(2);
                String val = cm.group(3).trim();
                if (isFormatPropertyKey(key)) {
                    formatConstants.put(key, val);
                    continue;
                }
                if (out.containsKey(key)) {
                    continue;
                }
                OptionKind kind = switch (type) {
                    case "bool" -> OptionKind.BOOLEAN;
                    case "int" -> OptionKind.INT;
                    case "float" -> OptionKind.FLOAT;
                    default -> OptionKind.STRING_OR_ENUM;
                };
                List<String> allowed = kind == OptionKind.BOOLEAN ? List.of("false", "true") : List.of();
                out.put(key, new ShaderOption(key, kind, val, allowed, sliders.contains(key), false, type));
            }
        }
    }

    private static boolean isReservedMacro(String key) {
        return key.startsWith("MC_") || key.startsWith("GL_") || key.endsWith("_INCLUDED") || key.endsWith("_H");
    }

    private static boolean isFormatPropertyKey(String key) {
        if (key.startsWith("colortex") && key.endsWith("Format")) {
            return true;
        }
        return key.startsWith("shadowcolor") && key.endsWith("Format");
    }

    private static OptionKind inferKind(String val, List<String> allowed) {
        if ("true".equalsIgnoreCase(val) || "false".equalsIgnoreCase(val)) {
            return OptionKind.BOOLEAN;
        }
        if (allowed.size() > 1) {
            boolean allInt = true;
            boolean allFloat = true;
            for (String a : allowed) {
                if (!isIntString(a)) {
                    allInt = false;
                }
                if (!isFloatString(a)) {
                    allFloat = false;
                }
            }
            if (allInt) {
                return OptionKind.INT;
            }
            if (allFloat) {
                return OptionKind.FLOAT;
            }
            return OptionKind.STRING_OR_ENUM;
        }
        if (isIntString(val)) {
            return OptionKind.INT;
        }
        if (isFloatString(val)) {
            return OptionKind.FLOAT;
        }
        return OptionKind.STRING_OR_ENUM;
    }

    private static boolean isIntString(String s) {
        try {
            Integer.parseInt(s);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean isFloatString(String s) {
        try {
            Float.parseFloat(s);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static List<String> parseBracketValues(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String[] parts = raw.trim().split("\\s+");
        List<String> out = new ArrayList<>(parts.length);
        for (String p : parts) {
            if (!p.isEmpty()) {
                out.add(p);
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static Set<String> parseTokenSet(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String p : raw.trim().split("\\s+")) {
            if (!p.isEmpty()) {
                out.add(p);
            }
        }
        return Collections.unmodifiableSet(out);
    }

    private static List<String> parseScreenTokens(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String cleaned = raw.trim();
        if (cleaned.startsWith("[") && cleaned.endsWith("]") && cleaned.length() >= 2) {
            cleaned = cleaned.substring(1, cleaned.length() - 1);
        }
        List<String> out = new ArrayList<>();
        for (String p : cleaned.trim().split("\\s+")) {
            if (p.isEmpty() || "<empty>".equals(p) || "*".equals(p)) {
                continue;
            }
            out.add(p);
        }
        return Collections.unmodifiableList(out);
    }

    private static Map<String, String> parseProfileValues(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String tok : raw.trim().split("\\s+")) {
            if (tok.isEmpty()) {
                continue;
            }
            if (tok.startsWith("!")) {
                String k = tok.substring(1).trim();
                if (!k.isEmpty()) {
                    out.put(k, "false");
                }
            } else {
                int eq = tok.indexOf('=');
                if (eq > 0) {
                    out.put(tok.substring(0, eq).trim(), tok.substring(eq + 1).trim());
                } else {
                    out.put(tok, "true");
                }
            }
        }
        return out;
    }
}
