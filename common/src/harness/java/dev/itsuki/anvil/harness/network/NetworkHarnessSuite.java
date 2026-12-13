package dev.itsuki.anvil.harness.network;

import java.util.Objects;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class NetworkHarnessSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilHarness-network");

    private NetworkHarnessSuite() {}

    public static void runParityAndFaultSuite(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        LOGGER.info("NetworkHarnessSuite parity/fault stub-pending");
    }

    public static void runBenchmarkSuite(ServerLevel level, String loader) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(loader, "loader");
        LOGGER.info("NetworkHarnessSuite benchmark stub-pending on {}", loader);
    }
}
