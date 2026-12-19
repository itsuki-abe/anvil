package dev.itsuki.anvil.client.shader.legacy;

import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.PreprocessedStage;
import dev.itsuki.anvil.client.shader.AnvilShaderpackSource;
import dev.itsuki.anvil.client.shader.AnvilShaderpackSource.FileEntrySlice;
import dev.itsuki.anvil.client.shader.ShaderLayouts;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AnvilLegacyGraphAnalyzer {
    public static final int MAX_COLORTEX_SLOTS = 16;

    private static final Pattern FORMAT_CONST = Pattern.compile(
        "const\\s+int\\s+colortex(\\d+)Format\\s*=\\s*([A-Za-z0-9_]+)\\s*;"
    );
    private static final Pattern CLEAR_CONST = Pattern.compile(
        "const\\s+bool\\s+colortex(\\d+)Clear\\s*=\\s*(true|false)\\s*;"
    );
    private static final Pattern CLEAR_COLOR_CONST = Pattern.compile(
        "const\\s+vec4\\s+colortex(\\d+)ClearColor\\s*=\\s*vec4\\s*\\(([^)]*)\\)\\s*;"
    );
    private static final Pattern SCALE_PROP = Pattern.compile(
        "^scale\\.([A-Za-z0-9_\\-]+)$"
    );

    private AnvilLegacyGraphAnalyzer() {}

    public enum ColorFormat {
        RGBA8,
        RGBA16F,
        RGBA32F,
        RG11B10F,
        RGB10_A2,
        R8,
        RG16F,
        R16F,
        R32F
    }

    public enum ResolutionScale {
        FULL(1.0F),
        HALF(0.5F),
        QUARTER(0.25F),
        EIGHTH(0.125F);

        private final float factor;

        ResolutionScale(float factor) {
            this.factor = factor;
        }

        public float factor() {
            return factor;
        }
    }

    public record ColorTargetInfo(
        int slot,
        ColorFormat format,
        boolean clearEachFrame,
        float[] clearColor,
        boolean persistentHistory
    ) {
        public ColorTargetInfo {
            clearColor = clearColor != null && clearColor.length == 4
                ? clearColor.clone()
                : new float[]{0.0F, 0.0F, 0.0F, 0.0F};
        }

        public float[] clearColorCopy() {
            return clearColor.clone();
        }
    }

    public record GraphAnalysis(
        ColorTargetInfo[] colorTargets,
        Map<String, ResolutionScale> passScales
    ) {}

    public static GraphAnalysis analyze(AnvilCompiledShaderpack pack, Map<String, String> properties) {
        Map<String, String> props = properties != null ? properties : (pack != null ? pack.properties() : Map.of());
        ColorFormat[] formats = new ColorFormat[MAX_COLORTEX_SLOTS];
        boolean[] clearEachFrame = new boolean[MAX_COLORTEX_SLOTS];
        float[][] clearColors = new float[MAX_COLORTEX_SLOTS][4];
        boolean[] persistent = new boolean[MAX_COLORTEX_SLOTS];

        Arrays.fill(formats, ColorFormat.RGBA8);
        Arrays.fill(clearEachFrame, true);

        if (pack != null) {
            for (PreprocessedStage stage : pack.stages().values()) {
                String src = stage.glslSource();
                if (src == null || src.isEmpty()) {
                    continue;
                }
                parseFormatConsts(src, formats);
                parseClearConsts(src, clearEachFrame);
                parseClearColorConsts(src, clearColors);
            }
        }

        for (Map.Entry<String, String> entry : props.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (key == null || val == null) {
                continue;
            }
            if (key.startsWith("colortex") && key.endsWith("Format")) {
                Integer slot = parseSlotIndex(key.substring("colortex".length(), key.length() - "Format".length()));
                if (slot != null) {
                    formats[slot] = parseFormat(val);
                }
            } else if (key.startsWith("colortex") && key.endsWith("Clear")) {
                Integer slot = parseSlotIndex(key.substring("colortex".length(), key.length() - "Clear".length()));
                if (slot != null) {
                    clearEachFrame[slot] = !"false".equalsIgnoreCase(val.trim());
                }
            } else if (key.startsWith("colortex") && key.endsWith("ClearColor")) {
                Integer slot = parseSlotIndex(key.substring("colortex".length(), key.length() - "ClearColor".length()));
                if (slot != null) {
                    float[] parsedColor = parseVec4(val);
                    if (parsedColor != null) {
                        clearColors[slot] = parsedColor;
                    }
                }
            }
        }

        for (int i = 0; i < MAX_COLORTEX_SLOTS; i++) {
            if (!clearEachFrame[i]) {
                persistent[i] = true;
            }
        }

        if (pack != null) {
            List<PreprocessedStage> ordered = new ArrayList<>(pack.stages().values());
            ordered.sort((a, b) -> Integer.compare(passOrder(a.path()), passOrder(b.path())));
            int writtenMask = 0;
            for (PreprocessedStage stage : ordered) {
                if (stage.stageKind() != ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT) {
                    continue;
                }
                int sampledMask = stage.layoutV4() != null ? stage.layoutV4().sampledColortexMask() : 0;
                int writesMask = stage.directives() != null ? stage.directives().rendertargetsMask() : 0;
                for (int slot = 0; slot < MAX_COLORTEX_SLOTS; slot++) {
                    int bit = 1 << slot;
                    boolean sampled = (sampledMask & bit) != 0;
                    boolean writtenHere = (writesMask & bit) != 0;
                    boolean writtenBefore = (writtenMask & bit) != 0;
                    if (sampled && (!writtenBefore || writtenHere)) {
                        persistent[slot] = true;
                    }
                }
                writtenMask |= writesMask;
            }
        }

        ColorTargetInfo[] infos = new ColorTargetInfo[MAX_COLORTEX_SLOTS];
        for (int i = 0; i < MAX_COLORTEX_SLOTS; i++) {
            infos[i] = new ColorTargetInfo(i, formats[i], clearEachFrame[i], clearColors[i], persistent[i]);
        }

        Map<String, ResolutionScale> passScales = parsePassScales(props);
        return new GraphAnalysis(infos, passScales);
    }

    public static Map<String, ResolutionScale> parsePassScales(Map<String, String> properties) {
        if (properties == null || properties.isEmpty()) {
            return Map.of();
        }
        Map<String, ResolutionScale> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            Matcher m = SCALE_PROP.matcher(entry.getKey().trim());
            if (!m.matches()) {
                continue;
            }
            String passName = m.group(1);
            try {
                float f = Float.parseFloat(entry.getValue().trim());
                out.put(passName, classifyScale(f));
            } catch (NumberFormatException ignored) {
            }
        }
        return Collections.unmodifiableMap(out);
    }

    public static ResolutionScale classifyScale(float factor) {
        if (factor <= 0.15F) {
            return ResolutionScale.EIGHTH;
        }
        if (factor <= 0.30F) {
            return ResolutionScale.QUARTER;
        }
        if (factor <= 0.60F) {
            return ResolutionScale.HALF;
        }
        return ResolutionScale.FULL;
    }

    public static ColorFormat parseFormat(String raw) {
        if (raw == null || raw.isBlank()) {
            return ColorFormat.RGBA8;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case "RGBA16F", "RGBA16", "RGB16F", "RGB16" -> ColorFormat.RGBA16F;
            case "RGBA32F", "RGB32F" -> ColorFormat.RGBA32F;
            case "R11F_G11F_B10F", "RG11B10F" -> ColorFormat.RG11B10F;
            case "RGB10_A2", "RGB10A2" -> ColorFormat.RGB10_A2;
            case "R8" -> ColorFormat.R8;
            case "RG16F", "RG16" -> ColorFormat.RG16F;
            case "R16F", "R16" -> ColorFormat.R16F;
            case "R32F" -> ColorFormat.R32F;
            default -> ColorFormat.RGBA8;
        };
    }

    public static String formatUnsupportedReason(AnvilShaderpackSource source, AnvilCompiledShaderpack compiled) {
        int flags = 0;
        if (compiled != null) {
            for (PreprocessedStage stage : compiled.stages().values()) {
                if (stage.layoutV4() != null) {
                    flags |= stage.layoutV4().unsupportedFeatureFlags();
                }
            }
        }
        if (source != null) {
            if (findFirstFileByExtension(source, ".csh") != null) {
                flags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_COMPUTE;
            }
            if (findFirstFileByExtension(source, ".gsh") != null) {
                flags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_GEOMETRY;
            }
            if (findFirstFileByExtension(source, ".tcs") != null || findFirstFileByExtension(source, ".tes") != null) {
                flags |= ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_TESSELLATION;
            }
        }
        List<String> reasons = new ArrayList<>();
        if ((flags & ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_COMPUTE) != 0) {
            String offender = findFirstFileByExtension(source, ".csh");
            if (offender == null) {
                offender = findFirstStageWithFlag(compiled, ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_COMPUTE);
            }
            String detail = offender != null ? offender : "shader pass";
            reasons.add("Compute/SSBO/imageLoad-Store (" + detail + ") is not supported by MC 26.4 RenderPearl");
        }
        if ((flags & ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_GEOMETRY) != 0) {
            String offender = findFirstFileByExtension(source, ".gsh");
            if (offender == null) {
                offender = findFirstStageWithFlag(compiled, ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_GEOMETRY);
            }
            String detail = offender != null ? offender : "shader pass";
            reasons.add("Geometry shader (" + detail + ") is not supported by MC 26.4 RenderPearl");
        }
        if ((flags & ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_TESSELLATION) != 0) {
            String offender = findFirstFileByExtension(source, ".tcs");
            if (offender == null) {
                offender = findFirstFileByExtension(source, ".tes");
            }
            String detail = offender != null ? offender : "shader pass";
            reasons.add("Tessellation shader (" + detail + ") is not supported by MC 26.4 RenderPearl");
        }
        if ((flags & ShaderLayouts.ANVIL_SHADER_UNSUPPORTED_EXT) != 0) {
            reasons.add("Unsupported GLSL extension required by shaderpack");
        }
        if (reasons.isEmpty()) {
            return "Shaderpack uses features unsupported by MC 26.4 RenderPearl";
        }
        return String.join("; ", reasons);
    }

    private static String findFirstFileByExtension(AnvilShaderpackSource source, String ext) {
        if (source == null) {
            return null;
        }
        String lowerExt = ext.toLowerCase(Locale.ROOT);
        for (FileEntrySlice file : source.files()) {
            if (file.path().toLowerCase(Locale.ROOT).endsWith(lowerExt)) {
                return file.path();
            }
        }
        return null;
    }

    private static String findFirstStageWithFlag(AnvilCompiledShaderpack compiled, int flag) {
        if (compiled == null) {
            return null;
        }
        for (PreprocessedStage stage : compiled.stages().values()) {
            if (stage.layoutV4() != null && (stage.layoutV4().unsupportedFeatureFlags() & flag) != 0) {
                return stage.path();
            }
        }
        return null;
    }

    private static void parseFormatConsts(String glsl, ColorFormat[] out) {
        Matcher m = FORMAT_CONST.matcher(glsl);
        while (m.find()) {
            Integer slot = parseSlotIndex(m.group(1));
            if (slot != null) {
                out[slot] = parseFormat(m.group(2));
            }
        }
    }

    private static void parseClearConsts(String glsl, boolean[] out) {
        Matcher m = CLEAR_CONST.matcher(glsl);
        while (m.find()) {
            Integer slot = parseSlotIndex(m.group(1));
            if (slot != null) {
                out[slot] = Boolean.parseBoolean(m.group(2));
            }
        }
    }

    private static void parseClearColorConsts(String glsl, float[][] out) {
        Matcher m = CLEAR_COLOR_CONST.matcher(glsl);
        while (m.find()) {
            Integer slot = parseSlotIndex(m.group(1));
            if (slot != null) {
                float[] parsed = parseVec4(m.group(2));
                if (parsed != null) {
                    out[slot] = parsed;
                }
            }
        }
    }

    private static float[] parseVec4(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.trim();
        if (cleaned.startsWith("vec4(") && cleaned.endsWith(")")) {
            cleaned = cleaned.substring(5, cleaned.length() - 1);
        }
        String[] parts = cleaned.split("[ ,]+");
        if (parts.length < 4) {
            return null;
        }
        try {
            return new float[]{
                Float.parseFloat(parts[0].trim()),
                Float.parseFloat(parts[1].trim()),
                Float.parseFloat(parts[2].trim()),
                Float.parseFloat(parts[3].trim())
            };
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Integer parseSlotIndex(String raw) {
        try {
            int idx = Integer.parseInt(raw.trim());
            return (idx >= 0 && idx < MAX_COLORTEX_SLOTS) ? idx : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static int passOrder(String path) {
        String p = path == null ? "" : path.toLowerCase(Locale.ROOT);
        int slash = p.lastIndexOf('/');
        String name = slash >= 0 ? p.substring(slash + 1) : p;
        if (name.startsWith("shadow")) {
            return 10 + extractTrailingNumber(name);
        }
        if (name.startsWith("gbuffers_")) {
            return 100 + extractTrailingNumber(name);
        }
        if (name.startsWith("deferred")) {
            return 200 + extractTrailingNumber(name);
        }
        if (name.startsWith("composite")) {
            return 300 + extractTrailingNumber(name);
        }
        if (name.startsWith("final")) {
            return 400;
        }
        return 500;
    }

    private static int extractTrailingNumber(String name) {
        int dot = name.indexOf('.');
        String stem = dot >= 0 ? name.substring(0, dot) : name;
        int i = stem.length();
        while (i > 0 && Character.isDigit(stem.charAt(i - 1))) {
            i--;
        }
        if (i == stem.length()) {
            return 0;
        }
        try {
            return Integer.parseInt(stem.substring(i));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
