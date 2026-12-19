package dev.itsuki.anvil;

import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StutterAndRd64Test {
    @Test
    void defaultsUseV2AndAlwaysDeferChunkUpdates() {
        AnvilConfig defaults = AnvilConfig.defaults();
        assertEquals(AnvilConfig.CURRENT_CONFIG_VERSION, defaults.configVersion());
        assertEquals(AnvilConfig.DeferMode.ALWAYS, defaults.deferChunkUpdates());
    }

    @Test
    void migratesPreV2NeverDeferToAlways() {
        String legacyJson = "{\"deferChunkUpdates\": \"NEVER\", \"chunkUpdateThreads\": 0}";
        assertTrue(AnvilConfig.needsMigration(legacyJson));
        AnvilConfig migrated = AnvilConfig.fromJson(legacyJson);
        assertEquals(AnvilConfig.CURRENT_CONFIG_VERSION, migrated.configVersion());
        assertEquals(AnvilConfig.DeferMode.ALWAYS, migrated.deferChunkUpdates());
    }

    @Test
    void preservesExplicitNeverInV2Config() {
        String v2Json = "{\"configVersion\": 2, \"deferChunkUpdates\": \"NEVER\", \"chunkUpdateThreads\": 6}";
        assertFalse(AnvilConfig.needsMigration(v2Json));
        AnvilConfig parsed = AnvilConfig.fromJson(v2Json);
        assertEquals(2, parsed.configVersion());
        assertEquals(AnvilConfig.DeferMode.NEVER, parsed.deferChunkUpdates());
        assertEquals(6, parsed.chunkUpdateThreads());
    }

    @Test
    void holderPersistsMigratedConfigToDisk(@TempDir Path tempDir) throws Exception {
        Path cfgDir = tempDir.resolve("config");
        Files.createDirectories(cfgDir);
        Path cfgFile = cfgDir.resolve("anvil.json");
        Files.writeString(cfgFile, "{\"deferChunkUpdates\": \"NEVER\"}", StandardCharsets.UTF_8);

        AnvilConfigHolder.initialize(tempDir, k -> null);
        assertEquals(AnvilConfig.DeferMode.ALWAYS, AnvilConfigHolder.get().deferChunkUpdates());
        assertEquals(2, AnvilConfigHolder.get().configVersion());

        String rewritten = Files.readString(cfgFile, StandardCharsets.UTF_8);
        assertFalse(AnvilConfig.needsMigration(rewritten));
        assertTrue(rewritten.contains("\"configVersion\": 2"));
        assertTrue(rewritten.contains("\"deferChunkUpdates\": \"ALWAYS\""));
    }

    @Test
    void resolvesAutoChunkUpdateThreadsSafely() {
        assertEquals(0, AnvilConfig.resolveChunkUpdateThreads(0, 4));
        assertEquals(0, AnvilConfig.resolveChunkUpdateThreads(0, 6));
        assertEquals(4, AnvilConfig.resolveChunkUpdateThreads(0, 8));
        assertEquals(8, AnvilConfig.resolveChunkUpdateThreads(0, 12));
        assertEquals(12, AnvilConfig.resolveChunkUpdateThreads(0, 16));
        assertEquals(28, AnvilConfig.resolveChunkUpdateThreads(0, 32));
        assertEquals(3, AnvilConfig.resolveChunkUpdateThreads(3, 16));
        assertEquals(16, AnvilConfig.resolveChunkUpdateThreads(16, 8));
    }
}
