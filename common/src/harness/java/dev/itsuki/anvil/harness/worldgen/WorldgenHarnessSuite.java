package dev.itsuki.anvil.harness.worldgen;

import java.util.Objects;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class WorldgenHarnessSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilHarness-worldgen");

    private WorldgenHarnessSuite() {}

    public static void runParityAndFaultSuite(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        LOGGER.info("WorldgenHarnessSuite parity/fault stub-pending");
    }

    public static void runBenchmarkSuite(ServerLevel level, String loader) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(loader, "loader");
        LOGGER.info("WorldgenHarnessSuite benchmark stub-pending on {}", loader);
    }
}
