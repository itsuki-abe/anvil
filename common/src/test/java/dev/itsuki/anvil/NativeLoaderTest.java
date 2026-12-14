package dev.itsuki.anvil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NativeLoaderTest {
    @Test
    void mapsAllSixSupportedOsArchTargetsAndRejectsUnknown() {
        assertEquals(
            "natives/linux-x86_64/libanvil.so",
            NativeLoader.resolvePlatform("Linux", "amd64").orElseThrow().resourcePath()
        );
        assertEquals(
            "natives/linux-aarch64/libanvil.so",
            NativeLoader.resolvePlatform("Linux", "aarch64").orElseThrow().resourcePath()
        );
        assertEquals(
            "natives/windows-x86_64/anvil.dll",
            NativeLoader.resolvePlatform("Windows 11", "x86_64").orElseThrow().resourcePath()
        );
        assertEquals(
            "natives/windows-aarch64/anvil.dll",
            NativeLoader.resolvePlatform("Windows 11", "arm64").orElseThrow().resourcePath()
        );
        assertEquals(
            "natives/macos-x86_64/libanvil.dylib",
            NativeLoader.resolvePlatform("Mac OS X", "x86_64").orElseThrow().resourcePath()
        );
        assertEquals(
            "natives/macos-aarch64/libanvil.dylib",
            NativeLoader.resolvePlatform("Darwin", "aarch64").orElseThrow().resourcePath()
        );
        assertTrue(NativeLoader.resolvePlatform("FreeBSD", "riscv64").isEmpty());
    }

    @Test
    void extractsContentAddressedNativeLibraryAtomicallyAndHealsCorruption(@TempDir Path tempDir) throws Exception {
        NativeLoadResult first = NativeLoader.load(tempDir, NativeLoaderTest.class.getClassLoader());
        assertTrue(first.available(), () -> "Expected native library to load on host, got: " + first.reason());
        assertNotNull(first.extractedPath());
        assertTrue(Files.isRegularFile(first.extractedPath()));
        assertTrue(first.extractedPath().getFileName().toString().startsWith(first.sha256().substring(0, 16) + "-"));

        byte[] goodBytes = Files.readAllBytes(first.extractedPath());
        assertEquals(first.sha256(), NativeLoader.sha256Hex(goodBytes));

        NativeLoadResult second = NativeLoader.load(tempDir, NativeLoaderTest.class.getClassLoader());
        assertTrue(second.available());
        assertEquals(first.extractedPath(), second.extractedPath());

        Path healedDir = tempDir.resolve("healed");
        Path preCorrupted = healedDir.resolve(first.targetId()).resolve(first.extractedPath().getFileName());
        Files.createDirectories(preCorrupted.getParent());
        Files.writeString(preCorrupted, "corrupted-bytes", StandardCharsets.UTF_8);

        NativeLoadResult repaired = NativeLoader.load(healedDir, NativeLoaderTest.class.getClassLoader());
        assertTrue(repaired.available());
        assertEquals(first.sha256(), NativeLoader.sha256Hex(Files.readAllBytes(repaired.extractedPath())));
    }

    @Test
    void fallsBackGracefullyWhenUnsupportedDisabledOrMissing(@TempDir Path tempDir) {
        NativeLoadResult unsupported = NativeLoader.loadForPlatform(
            "Plan9",
            "mips64",
            false,
            tempDir,
            NativeLoaderTest.class.getClassLoader(),
            null
        );
        assertFalse(unsupported.available());

        NativeLoadResult disabled = NativeLoader.loadForPlatform(
            "Linux",
            "amd64",
            true,
            tempDir,
            NativeLoaderTest.class.getClassLoader(),
            null
        );
        assertFalse(disabled.available());

        NativeLoadResult missing = NativeLoader.loadForPlatform(
            "Linux",
            "amd64",
            false,
            tempDir,
            NativeLoaderTest.class.getClassLoader(),
            "natives/nonexistent/libanvil.so"
        );
        assertFalse(missing.available());

        String prev = System.getProperty("anvil.forceJavaFallback");
        try {
            System.setProperty("anvil.forceJavaFallback", "true");
            NativeLoadResult forced = NativeLoader.load(tempDir, NativeLoaderTest.class.getClassLoader());
            assertFalse(forced.available());
            assertTrue(forced.reason().contains("anvil.forceJavaFallback"));
        } finally {
            if (prev == null) {
                System.clearProperty("anvil.forceJavaFallback");
            } else {
                System.setProperty("anvil.forceJavaFallback", prev);
            }
        }
    }

    @Test
    void reportsAbiVersion3AndExportsAllPhase2ClientSymbols(@TempDir Path tempDir) {
        assertEquals(3, AnvilLayouts.ANVIL_ABI_VERSION);
        NativeLoadResult loaded = NativeLoader.load(tempDir, NativeLoaderTest.class.getClassLoader());
        assertTrue(loaded.available(), () -> "Expected libanvil to load: " + loaded.reason());
        AnvilNative bound = AnvilNative.bind(loaded.lookup());
        assertEquals(3, bound.abiVersion());

        for (String symbol : List.of(
            "anvil_visgraph_resolve",
            "anvil_decode_pulled_quad_centroids",
            "anvil_sort_translucent_quads",
            "anvil_cull_aabbs_frustum_occlusion",
            "anvil_batch_pack_baked_quads",
            "anvil_image_compute_transparency_rgba",
            "anvil_image_abgr_to_argb_copy",
            "anvil_image_fill_rect_rgba",
            "anvil_shader_parse_properties",
            "anvil_shader_preprocess_glsl",
            "anvil_cull_shadow_cascade"
        )) {
            assertTrue(loaded.lookup().find(symbol).isPresent(), () -> "Missing C-ABI v3 symbol: " + symbol);
        }
    }
}
