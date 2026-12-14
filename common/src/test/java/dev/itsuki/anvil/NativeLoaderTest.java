package dev.itsuki.anvil;

import static org.junit.jupiter.api.Assertions.assertAll;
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
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NativeLoaderTest {
    private static final List<String> ALL_46_ABI_V4_SYMBOLS = List.of(
        "anvil_abi_version",
        "anvil_target_info",
        "anvil_engine_create",
        "anvil_engine_destroy",
        "anvil_engine_allocated_bytes",
        "anvil_world_create",
        "anvil_world_destroy",
        "anvil_world_bind_soa",
        "anvil_world_section_add_entity",
        "anvil_world_section_remove_entity",
        "anvil_world_section_set_status",
        "anvil_world_section_remove_key",
        "anvil_world_clear",
        "anvil_world_query_aabb",
        "anvil_spatial_v2_simd_level",
        "anvil_spatial_v2_hardware_simd_level",
        "anvil_spatial_v2_set_simd_override",
        "anvil_spatial_v2_collide_axis",
        "anvil_spatial_v2_collide_movement",
        "anvil_worldgen_perlin_add_to_volume",
        "anvil_light_create_context",
        "anvil_light_destroy_context",
        "anvil_light_propagate_block_batch",
        "anvil_asset_parse_json_utf8",
        "anvil_net_deflater_create",
        "anvil_net_deflater_destroy",
        "anvil_net_deflater_set_fault_mode",
        "anvil_net_zlib_compress",
        "anvil_net_zlib_decompress",
        "anvil_net_varint21_try_frame",
        "anvil_net_varint21_write",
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
        "anvil_cull_shadow_cascade",
        "anvil_mesh_compile_section_quads",
        "anvil_section_graph_scratch_bytes",
        "anvil_traverse_section_graph",
        "anvil_shader_preprocess_glsl_v4"
    );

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
    void reportsAbiVersion4AndExportsAll46Phase3Symbols(@TempDir Path tempDir) {
        assertEquals(46, ALL_46_ABI_V4_SYMBOLS.size());
        NativeLoadResult loaded = NativeLoader.load(tempDir, NativeLoaderTest.class.getClassLoader());
        assertTrue(loaded.available(), () -> "Expected libanvil to load: " + loaded.reason());
        AnvilNative bound = AnvilNative.bind(loaded.lookup());

        List<String> missing = new ArrayList<>();
        for (String symbol : ALL_46_ABI_V4_SYMBOLS) {
            if (loaded.lookup().find(symbol).isEmpty()) {
                missing.add(symbol);
            }
        }

        assertAll(
            () -> assertEquals(4, AnvilLayouts.ANVIL_ABI_VERSION),
            () -> assertEquals(4, bound.abiVersion()),
            () -> assertEquals(List.of(), missing)
        );
    }
}
