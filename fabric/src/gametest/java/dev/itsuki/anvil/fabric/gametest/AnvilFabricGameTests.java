package dev.itsuki.anvil.fabric.gametest;

import dev.itsuki.anvil.harness.AnvilBenchRunner;
import dev.itsuki.anvil.harness.ParityOracle;
import dev.itsuki.anvil.harness.asset.AssetHarnessSuite;
import dev.itsuki.anvil.harness.lightredstone.LightRedstoneHarnessSuite;
import dev.itsuki.anvil.harness.network.NetworkHarnessSuite;
import dev.itsuki.anvil.harness.spatialv2.SpatialV2HarnessSuite;
import dev.itsuki.anvil.harness.worldgen.WorldgenHarnessSuite;
import java.nio.file.Path;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AnvilFabricGameTests {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilFabricGameTests");

    @GameTest(maxTicks = 400)
    public void verifyLiveShadowAndReplayParity(GameTestHelper helper) {
        BlockPos anchor = helper.absolutePos(new BlockPos(8, 4, 8));
        ParityOracle.ParityVerdict verdict = ParityOracle.runLiveShadowAndReplaySuite(helper.getLevel(), anchor);
        if (!verdict.passed()) {
            throw helper.assertionException("Anvil ParityOracle failed: " + verdict.diagnostic());
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 400)
    public void verifyNegativeFaultControls(GameTestHelper helper) {
        BlockPos anchor = helper.absolutePos(new BlockPos(64, 4, 8));
        ParityOracle.runNegativeFaultControlsSuite(helper.getLevel(), anchor);
        helper.succeed();
    }

    @GameTest(maxTicks = 800)
    public void runVettedAlternatingBroadphaseBenchmark(GameTestHelper helper) {
        BlockPos anchor = helper.absolutePos(new BlockPos(128, 4, 8));
        AnvilBenchRunner.BenchReport report = AnvilBenchRunner.runCrowdedBroadphaseBench(
            helper.getLevel(),
            anchor,
            Path.of("anvil-bench-fabric.json")
        );
        if (report.errorCount() != 0 || !report.checksumMatched() || report.nativeWorkStats().queriesExecuted() <= 0L) {
            throw helper.assertionException("AnvilBenchRunner failed verification: " + report);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 1600)
    public void anvilPhase1ModulesParityAndBench(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        try {
            WorldgenHarnessSuite.runParityAndFaultSuite(level);
            LightRedstoneHarnessSuite.runParityAndFaultSuite(level);
            AssetHarnessSuite.runParityAndFaultSuite(level);
            NetworkHarnessSuite.runParityAndFaultSuite(level);
            SpatialV2HarnessSuite.runParityAndFaultSuite(level);

            WorldgenHarnessSuite.runBenchmarkSuite(level, "fabric");
            LightRedstoneHarnessSuite.runBenchmarkSuite(level, "fabric");
            AssetHarnessSuite.runBenchmarkSuite(level, "fabric");
            NetworkHarnessSuite.runBenchmarkSuite(level, "fabric");
            SpatialV2HarnessSuite.runBenchmarkSuite(level, "fabric");
        } catch (Throwable t) {
            LOGGER.error("Phase 1 slice harness failed on Fabric", t);
            throw helper.assertionException("Phase 1 slice harness failed: " + t);
        }
        helper.succeed();
    }
}
