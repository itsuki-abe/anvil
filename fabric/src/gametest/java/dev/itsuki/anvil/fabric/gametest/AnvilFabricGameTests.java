package dev.itsuki.anvil.fabric.gametest;

import dev.itsuki.anvil.harness.AnvilBenchRunner;
import dev.itsuki.anvil.harness.ParityOracle;
import java.nio.file.Path;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;

public final class AnvilFabricGameTests {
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
}
