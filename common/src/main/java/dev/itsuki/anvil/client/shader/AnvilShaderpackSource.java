package dev.itsuki.anvil.client.shader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class AnvilShaderpackSource {
    public record FileEntrySlice(
        String path,
        int pathOffset,
        int pathLen,
        int dataOffset,
        int dataLen
    ) {}

    private final String packName;
    private final Path sourcePath;
    private final byte[] propertiesUtf8;
    private final List<FileEntrySlice> files;
    private final byte[] blobUtf8;

    private AnvilShaderpackSource(
        String packName,
        Path sourcePath,
        byte[] propertiesUtf8,
        List<FileEntrySlice> files,
        byte[] blobUtf8
    ) {
        this.packName = packName;
        this.sourcePath = sourcePath;
        this.propertiesUtf8 = propertiesUtf8;
        this.files = files;
        this.blobUtf8 = blobUtf8;
    }

    public static AnvilShaderpackSource fromMap(String packName, Path sourcePath, Map<String, byte[]> entries) {
        Objects.requireNonNull(packName, "packName");
        Objects.requireNonNull(entries, "entries");

        byte[] props = null;
        List<Map.Entry<String, byte[]>> shaderFiles = new ArrayList<>();
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            String norm = normalizeEntryPath(entry.getKey());
            if (norm.isEmpty()) {
                continue;
            }
            if ("shaders/shaders.properties".equals(norm) || "shaders.properties".equals(norm)) {
                props = entry.getValue();
                continue;
            }
            if (isShaderTextFile(norm)) {
                shaderFiles.add(Map.entry(norm, entry.getValue()));
            }
        }
        shaderFiles.sort(Comparator.comparing(Map.Entry::getKey));

        ByteArrayOutputStream blob = new ByteArrayOutputStream();
        List<FileEntrySlice> slices = new ArrayList<>(shaderFiles.size());
        for (Map.Entry<String, byte[]> entry : shaderFiles) {
            byte[] pathBytes = entry.getKey().getBytes(StandardCharsets.UTF_8);
            byte[] dataBytes = entry.getValue();
            int pOff = blob.size();
            blob.writeBytes(pathBytes);
            int dOff = blob.size();
            blob.writeBytes(dataBytes);
            slices.add(new FileEntrySlice(entry.getKey(), pOff, pathBytes.length, dOff, dataBytes.length));
        }

        return new AnvilShaderpackSource(
            packName,
            sourcePath,
            props != null ? props.clone() : new byte[0],
            Collections.unmodifiableList(slices),
            blob.toByteArray()
        );
    }

    public static AnvilShaderpackSource load(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        if (Files.isDirectory(path)) {
            return loadDirectory(path);
        }
        String fileName = path.getFileName().toString();
        if (Files.isRegularFile(path) && fileName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            return loadZip(path);
        }
        throw new IOException("Unsupported shaderpack path: " + path);
    }

    private static AnvilShaderpackSource loadZip(Path zipPath) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipFile zf = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                if (ze.isDirectory()) {
                    continue;
                }
                String norm = normalizeEntryPath(ze.getName());
                if ("shaders/shaders.properties".equals(norm)
                    || "shaders.properties".equals(norm)
                    || isShaderTextFile(norm)) {
                    try (InputStream in = zf.getInputStream(ze)) {
                        entries.put(norm, in.readAllBytes());
                    }
                }
            }
        }
        return fromMap(zipPath.getFileName().toString(), zipPath, entries);
    }

    private static AnvilShaderpackSource loadDirectory(Path dirPath) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (Stream<Path> walk = Files.walk(dirPath)) {
            List<Path> regular = walk.filter(Files::isRegularFile).sorted().toList();
            for (Path file : regular) {
                String rel = dirPath.relativize(file).toString();
                String norm = normalizeEntryPath(rel);
                if ("shaders/shaders.properties".equals(norm)
                    || "shaders.properties".equals(norm)
                    || isShaderTextFile(norm)) {
                    entries.put(norm, Files.readAllBytes(file));
                }
            }
        }
        return fromMap(dirPath.getFileName().toString(), dirPath, entries);
    }

    private static String normalizeEntryPath(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replace('\\', '/').trim();
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        int shadersIdx = s.indexOf("shaders/");
        if (shadersIdx > 0 && s.charAt(shadersIdx - 1) == '/') {
            s = s.substring(shadersIdx);
        }
        return s;
    }

    private static boolean isShaderTextFile(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".vsh")
            || lower.endsWith(".fsh")
            || lower.endsWith(".glsl")
            || lower.endsWith(".inc")
            || lower.endsWith(".gsh")
            || lower.endsWith(".csh")
            || lower.endsWith(".tcs")
            || lower.endsWith(".tes");
    }

    public String packName() {
        return packName;
    }

    public Path sourcePath() {
        return sourcePath;
    }

    public byte[] propertiesUtf8() {
        return propertiesUtf8;
    }

    public List<FileEntrySlice> files() {
        return files;
    }

    public byte[] blobUtf8() {
        return blobUtf8;
    }

    public int findFileIndex(String candidatePath) {
        String norm = normalizeEntryPath(candidatePath);
        for (int i = 0; i < files.size(); i++) {
            String fPath = files.get(i).path();
            if (fPath.equals(norm) || fPath.equals("shaders/" + norm) || ("shaders/" + fPath).equals(norm)) {
                return i;
            }
        }
        return -1;
    }

    public String readFileDataString(int index) {
        FileEntrySlice s = files.get(index);
        return new String(blobUtf8, s.dataOffset(), s.dataLen(), StandardCharsets.UTF_8);
    }
}
