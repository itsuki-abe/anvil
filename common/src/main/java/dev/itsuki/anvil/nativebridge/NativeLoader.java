package dev.itsuki.anvil.nativebridge;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class NativeLoader {
    public record TargetPlatform(String targetId, String libFileName) {
        public String resourcePath() {
            return "natives/" + targetId + "/" + libFileName;
        }
    }

    private NativeLoader() {}

    public static Optional<TargetPlatform> resolvePlatform(String osName, String osArch) {
        if (osName == null || osArch == null) {
            return Optional.empty();
        }
        String os = osName.toLowerCase(Locale.ROOT);
        String arch = osArch.toLowerCase(Locale.ROOT);

        String normArch;
        if ("amd64".equals(arch) || "x86_64".equals(arch)) {
            normArch = "x86_64";
        } else if ("aarch64".equals(arch) || "arm64".equals(arch)) {
            normArch = "aarch64";
        } else {
            return Optional.empty();
        }

        if (os.contains("linux")) {
            return Optional.of(new TargetPlatform("linux-" + normArch, "libanvil.so"));
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return Optional.of(new TargetPlatform("macos-" + normArch, "libanvil.dylib"));
        }
        if (os.startsWith("win")) {
            return Optional.of(new TargetPlatform("windows-" + normArch, "anvil.dll"));
        }
        return Optional.empty();
    }

    public static NativeLoadResult load(Path cacheRoot, ClassLoader resourceLoader) {
        return loadForPlatform(
            System.getProperty("os.name"),
            System.getProperty("os.arch"),
            Boolean.getBoolean("anvil.forceJavaFallback"),
            cacheRoot,
            resourceLoader,
            null
        );
    }

    public static NativeLoadResult loadForPlatform(
        String osName,
        String osArch,
        boolean disabledByProperty,
        Path cacheRoot,
        ClassLoader resourceLoader,
        String resourceOverridePath
    ) {
        Optional<TargetPlatform> resolved = resolvePlatform(osName, osArch);
        if (resolved.isEmpty()) {
            return NativeLoadResult.fallback("unsupported", "unsupported platform " + osName + "/" + osArch);
        }
        TargetPlatform target = resolved.get();
        if (disabledByProperty) {
            return NativeLoadResult.fallback(target.targetId(), "forced by anvil.forceJavaFallback");
        }

        String resourcePath = resourceOverridePath != null ? resourceOverridePath : target.resourcePath();
        byte[] payload;
        try (InputStream in = resourceLoader.getResourceAsStream(resourcePath)) {
            if (in == null) {
                return NativeLoadResult.fallback(target.targetId(), "missing native resource " + resourcePath);
            }
            payload = in.readAllBytes();
        } catch (IOException e) {
            return NativeLoadResult.fallback(target.targetId(), "failed reading resource: " + e.getMessage());
        }

        if (payload.length == 0) {
            return NativeLoadResult.fallback(target.targetId(), "empty native resource " + resourcePath);
        }

        String sha256 = sha256Hex(payload);
        Path targetPath;
        try {
            targetPath = extractAtomically(cacheRoot, target, payload, sha256);
        } catch (IOException e) {
            return NativeLoadResult.fallback(target.targetId(), "atomic extraction failed: " + e.getMessage());
        }

        try {
            SymbolLookup lookup = SymbolLookup.libraryLookup(targetPath, Arena.global());
            return NativeLoadResult.active(target.targetId(), targetPath, sha256, lookup);
        } catch (Throwable t) {
            return NativeLoadResult.fallback(target.targetId(), "SymbolLookup failed: " + t.getMessage());
        }
    }

    static Path extractAtomically(
        Path cacheRoot,
        TargetPlatform target,
        byte[] payload,
        String expectedSha256
    ) throws IOException {
        Path dir = cacheRoot.resolve(target.targetId());
        Files.createDirectories(dir);

        String fileName = expectedSha256.substring(0, 16) + "-" + target.libFileName();
        Path finalPath = dir.resolve(fileName);

        if (matchesFileHash(finalPath, expectedSha256)) {
            return finalPath;
        }

        long pid = ProcessHandle.current().pid();
        Path tempPath = dir.resolve(fileName + "." + pid + "." + UUID.randomUUID() + ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(
                tempPath,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE
            )) {
                ByteBuffer buf = ByteBuffer.wrap(payload);
                while (buf.hasRemaining()) {
                    channel.write(buf);
                }
                channel.force(true);
            }
            trySetExecutable(tempPath);

            try {
                Files.move(
                    tempPath,
                    finalPath,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                );
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tempPath, finalPath, StandardCopyOption.REPLACE_EXISTING);
            } catch (FileSystemException e) {
                if (!matchesFileHash(finalPath, expectedSha256)) {
                    throw e;
                }
            }
        } finally {
            Files.deleteIfExists(tempPath);
        }

        if (!matchesFileHash(finalPath, expectedSha256)) {
            throw new IOException("post-extract SHA-256 verification failed for " + finalPath);
        }
        return finalPath;
    }

    private static boolean matchesFileHash(Path path, String expectedSha256) {
        if (!Files.isRegularFile(path)) {
            return false;
        }
        try {
            byte[] existing = Files.readAllBytes(path);
            return expectedSha256.equals(sha256Hex(existing));
        } catch (IOException e) {
            return false;
        }
    }

    private static void trySetExecutable(Path path) {
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(path);
            perms.add(PosixFilePermission.OWNER_READ);
            perms.add(PosixFilePermission.OWNER_WRITE);
            perms.add(PosixFilePermission.OWNER_EXECUTE);
            Files.setPosixFilePermissions(path, perms);
        } catch (UnsupportedOperationException | IOException ignored) {
        }
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
