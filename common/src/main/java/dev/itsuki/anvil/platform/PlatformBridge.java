package dev.itsuki.anvil.platform;

import java.nio.file.Path;
import java.util.ServiceLoader;

public interface PlatformBridge {
    String loaderName();

    boolean isModLoaded(String modId);

    Path cacheDir();

    default Path gameDir() {
        return Path.of(".");
    }

    default boolean isClientEnvironment() {
        return false;
    }

    static PlatformBridge current() {
        return Holder.INSTANCE;
    }

    private static PlatformBridge load() {
        ServiceLoader<PlatformBridge> loader = ServiceLoader.load(
            PlatformBridge.class,
            PlatformBridge.class.getClassLoader()
        );
        for (PlatformBridge bridge : loader) {
            return bridge;
        }
        return StandalonePlatformBridge.INSTANCE;
    }

    final class Holder {
        private static final PlatformBridge INSTANCE = load();

        private Holder() {}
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
            return false;
        }

        @Override
        public Path cacheDir() {
            String user = System.getProperty("user.name", "default");
            return Path.of(System.getProperty("java.io.tmpdir"), "anvil-natives-" + user);
        }
    }
}
