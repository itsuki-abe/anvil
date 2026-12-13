package dev.itsuki.anvil.harness.spatialv2;

import java.util.Objects;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SpatialV2HarnessSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilHarness-spatialv2");

    private SpatialV2HarnessSuite() {}

    public static void runParityAndFaultSuite(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        LOGGER.info("SpatialV2HarnessSuite parity/fault stub-pending");
    }

    public static void runBenchmarkSuite(ServerLevel level, String loader) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(loader, "loader");
        LOGGER.info("SpatialV2HarnessSuite benchmark stub-pending on {}", loader);
    }
}
