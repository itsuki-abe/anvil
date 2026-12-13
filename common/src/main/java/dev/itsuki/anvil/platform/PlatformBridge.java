package dev.itsuki.anvil.platform;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Collectors;

public interface PlatformBridge {
    String loaderName();

    boolean isModLoaded(String modId);

    Path cacheDir();

    static PlatformBridge load() {
        ServiceLoader<PlatformBridge> loader = ServiceLoader.load(
            PlatformBridge.class,
            PlatformBridge.class.getClassLoader()
        );
        for (PlatformBridge bridge : loader) {
            return bridge;
        }
        return StandalonePlatformBridge.INSTANCE;
    }

    final class StandalonePlatformBridge implements PlatformBridge {
        public static final StandalonePlatformBridge INSTANCE = new StandalonePlatformBridge();

        private StandalonePlatformBridge() {}

        @Override
        public String loaderName() {
            return "standalone";
        }

        @Override
        public boolean isModLoaded(String modId) {
            String raw = System.getProperty("anvil.test.loadedMods", "");
            if (raw.isBlank()) {
                return false;
            }
            Set<String> mods = Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
            return mods.contains(modId);
        }

        @Override
        public Path cacheDir() {
            String override = System.getProperty("anvil.cacheDir");
            if (override != null && !override.isBlank()) {
                return Path.of(override);
            }
            String user = System.getProperty("user.name", "default");
            return Path.of(System.getProperty("java.io.tmpdir"), "anvil-natives-" + user);
        }
    }
}
