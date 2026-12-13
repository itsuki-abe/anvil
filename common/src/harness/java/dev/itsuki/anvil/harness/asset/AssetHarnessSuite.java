package dev.itsuki.anvil.harness.asset;

import java.util.Objects;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AssetHarnessSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilHarness-asset");

    private AssetHarnessSuite() {}

    public static void runParityAndFaultSuite(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        LOGGER.info("AssetHarnessSuite parity/fault stub-pending");
    }

    public static void runBenchmarkSuite(ServerLevel level, String loader) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(loader, "loader");
        LOGGER.info("AssetHarnessSuite benchmark stub-pending on {}", loader);
    }
}
