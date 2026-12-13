package dev.itsuki.anvil.harness.lightredstone;

import java.util.Objects;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LightRedstoneHarnessSuite {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilHarness-lightredstone");

    private LightRedstoneHarnessSuite() {}

    public static void runParityAndFaultSuite(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        LOGGER.info("LightRedstoneHarnessSuite parity/fault stub-pending");
    }

    public static void runBenchmarkSuite(ServerLevel level, String loader) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(loader, "loader");
        LOGGER.info("LightRedstoneHarnessSuite benchmark stub-pending on {}", loader);
    }
}
