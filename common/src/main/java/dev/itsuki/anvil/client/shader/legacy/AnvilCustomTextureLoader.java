package dev.itsuki.anvil.client.shader.legacy;

import dev.itsuki.anvil.client.shader.AnvilShaderpackSource;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;

public final class AnvilCustomTextureLoader {
    public static final int DEFAULT_NOISE_RESOLUTION = 256;
    public static final int MIN_NOISE_RESOLUTION = 16;
    public static final int MAX_NOISE_RESOLUTION = 1024;

    private AnvilCustomTextureLoader() {}

    public record RgbaTextureData(
        String name,
        int width,
        int height,
        byte[] rgbaBytes,
        boolean blur,
        boolean clamp
    ) {
        public RgbaTextureData {
            rgbaBytes = rgbaBytes != null ? rgbaBytes.clone() : new byte[0];
        }

        public byte[] copyBytes() {
            return rgbaBytes.clone();
        }
    }

    public record CustomTextureBinding(
        String stage,
        String samplerName,
        String relativePath
    ) {}

    public static int resolveNoiseResolution(Map<String, String> properties) {
        if (properties == null) {
            return DEFAULT_NOISE_RESOLUTION;
        }
        String raw = properties.get("noiseTextureResolution");
        if (raw == null || raw.isBlank()) {
            return DEFAULT_NOISE_RESOLUTION;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return Math.clamp(parsed, MIN_NOISE_RESOLUTION, MAX_NOISE_RESOLUTION);
        } catch (NumberFormatException ignored) {
            return DEFAULT_NOISE_RESOLUTION;
        }
    }

    public static RgbaTextureData generateNoiseTexture(int resolution) {
        int res = Math.clamp(resolution, MIN_NOISE_RESOLUTION, MAX_NOISE_RESOLUTION);
        byte[] data = new byte[res * res * 4];
        for (int y = 0; y < res; y++) {
            for (int x = 0; x < res; x++) {
                int idx = (y * res + x) * 4;
                int xR = Math.floorMod(x, res);
                int yR = Math.floorMod(y, res);
                int xG = Math.floorMod(x + 37, res);
                int yG = Math.floorMod(y + 17, res);
                int xB = Math.floorMod(x + 73, res);
                int yB = Math.floorMod(y + 53, res);
                int xA = Math.floorMod(x + 113, res);
                int yA = Math.floorMod(y + 97, res);
                data[idx] = (byte) hashByte(xR, yR, 0x9E3779B9);
                data[idx + 1] = (byte) hashByte(xG, yG, 0x85EBCA6B);
                data[idx + 2] = (byte) hashByte(xB, yB, 0xC2B2AE35);
                data[idx + 3] = (byte) hashByte(xA, yA, 0x27D4EB2F);
            }
        }
        return new RgbaTextureData("noisetex", res, res, data, true, false);
    }

    private static int hashByte(int x, int y, int seed) {
        int h = x * 374761393 + y * 668265263 + seed;
        h = (h ^ (h >>> 13)) * 1274126177;
        h = h ^ (h >>> 16);
        return h & 0xFF;
    }

    public static List<CustomTextureBinding> parseTextureBindings(Map<String, String> properties) {
        if (properties == null || properties.isEmpty()) {
            return List.of();
        }
        Map<String, CustomTextureBinding> dedup = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (key == null || val == null || val.isBlank()) {
                continue;
            }
            String trimmedKey = key.trim();
            String trimmedVal = val.trim().replace('\\', '/');
            if (trimmedKey.startsWith("texture.")) {
                String rest = trimmedKey.substring("texture.".length());
                int dot = rest.indexOf('.');
                if (dot > 0 && dot + 1 < rest.length()) {
                    String stage = rest.substring(0, dot);
                    String sampler = rest.substring(dot + 1);
                    dedup.put(stage + "." + sampler, new CustomTextureBinding(stage, sampler, trimmedVal));
                }
            } else if (trimmedKey.startsWith("customTexture.")) {
                String sampler = trimmedKey.substring("customTexture.".length()).trim();
                if (!sampler.isEmpty()) {
                    dedup.put("global." + sampler, new CustomTextureBinding("global", sampler, trimmedVal));
                }
            }
        }
        return List.copyOf(dedup.values());
    }

    public static Map<String, RgbaTextureData> loadFromSource(AnvilShaderpackSource source, Map<String, String> properties) {
        if (source == null) {
            return Map.of();
        }
        Map<String, RgbaTextureData> result = new LinkedHashMap<>();
        List<CustomTextureBinding> bindings = parseTextureBindings(properties);
        for (CustomTextureBinding binding : bindings) {
            String rel = binding.relativePath();
            if (rel.startsWith("minecraft:") || rel.startsWith("assets/")) {
                continue;
            }
            byte[] bytes = source.findTextureBytes(rel);
            if (bytes == null || bytes.length == 0) {
                continue;
            }
            RgbaTextureData decoded = decodePng(binding.samplerName(), bytes, false, false);
            if (decoded != null) {
                result.put(binding.samplerName(), decoded);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    public static Map<String, RgbaTextureData> loadFromZipOrDir(Path packPath, Map<String, String> properties) {
        if (packPath == null || !Files.exists(packPath)) {
            return Map.of();
        }
        List<CustomTextureBinding> bindings = parseTextureBindings(properties);
        if (bindings.isEmpty()) {
            return Map.of();
        }
        Map<String, RgbaTextureData> result = new LinkedHashMap<>();
        if (Files.isDirectory(packPath)) {
            for (CustomTextureBinding b : bindings) {
                RgbaTextureData tex = loadFromDirectory(packPath, b);
                if (tex != null) {
                    result.put(b.samplerName(), tex);
                }
            }
        } else if (Files.isRegularFile(packPath) && packPath.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            try (ZipFile zf = new ZipFile(packPath.toFile(), StandardCharsets.UTF_8)) {
                for (CustomTextureBinding b : bindings) {
                    RgbaTextureData tex = loadFromZip(zf, b);
                    if (tex != null) {
                        result.put(b.samplerName(), tex);
                    }
                }
            } catch (IOException ignored) {
                return Map.of();
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static RgbaTextureData loadFromDirectory(Path dir, CustomTextureBinding binding) {
        String rel = normalizeTexturePath(binding.relativePath());
        Path[] candidates = {
            dir.resolve(rel),
            dir.resolve("shaders").resolve(rel)
        };
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                try {
                    byte[] bytes = Files.readAllBytes(p);
                    boolean[] flags = readMcmetaFlags(p);
                    return decodePng(binding.samplerName(), bytes, flags[0], flags[1]);
                } catch (IOException ignored) {
                }
            }
        }
        return null;
    }

    private static RgbaTextureData loadFromZip(ZipFile zf, CustomTextureBinding binding) {
        String rel = normalizeTexturePath(binding.relativePath());
        String relLower = rel.toLowerCase(Locale.ROOT);
        ZipEntry match = null;
        var en = zf.entries();
        while (en.hasMoreElements()) {
            ZipEntry ze = en.nextElement();
            if (ze.isDirectory()) {
                continue;
            }
            String norm = ze.getName().replace('\\', '/').toLowerCase(Locale.ROOT);
            if (norm.equals(relLower) || norm.equals("shaders/" + relLower) || norm.endsWith("/" + relLower)) {
                match = ze;
                break;
            }
        }
        if (match == null) {
            return null;
        }
        boolean[] flags = {false, false};
        ZipEntry meta = zf.getEntry(match.getName() + ".mcmeta");
        if (meta != null) {
            try (InputStream in = zf.getInputStream(meta)) {
                flags = parseMcmetaText(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
        }
        try (InputStream in = zf.getInputStream(match)) {
            return decodePng(binding.samplerName(), in.readAllBytes(), flags[0], flags[1]);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static boolean[] readMcmetaFlags(Path texturePath) {
        Path meta = texturePath.resolveSibling(texturePath.getFileName().toString() + ".mcmeta");
        if (!Files.isRegularFile(meta)) {
            return new boolean[]{false, false};
        }
        try {
            return parseMcmetaText(Files.readString(meta, StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            return new boolean[]{false, false};
        }
    }

    static boolean[] parseMcmetaText(String text) {
        if (text == null || text.isEmpty()) {
            return new boolean[]{false, false};
        }
        String compact = text.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        boolean blur = compact.contains("\"blur\":true");
        boolean clamp = compact.contains("\"clamp\":true");
        return new boolean[]{blur, clamp};
    }

    public static RgbaTextureData decodePng(String name, byte[] pngBytes, boolean blur, boolean clamp) {
        if (pngBytes == null || pngBytes.length == 0) {
            return null;
        }
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(pngBytes));
            if (img == null) {
                return null;
            }
            int w = img.getWidth();
            int h = img.getHeight();
            if (w <= 0 || h <= 0) {
                return null;
            }
            int[] argb = new int[w * h];
            img.getRGB(0, 0, w, h, argb, 0, w);
            byte[] rgba = new byte[w * h * 4];
            for (int i = 0; i < argb.length; i++) {
                int p = argb[i];
                int o = i * 4;
                rgba[o] = (byte) ((p >>> 16) & 0xFF);
                rgba[o + 1] = (byte) ((p >>> 8) & 0xFF);
                rgba[o + 2] = (byte) (p & 0xFF);
                rgba[o + 3] = (byte) ((p >>> 24) & 0xFF);
            }
            return new RgbaTextureData(name, w, h, rgba, blur, clamp);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static String normalizeTexturePath(String raw) {
        String s = raw == null ? "" : raw.trim().replace('\\', '/');
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        return s;
    }
}
