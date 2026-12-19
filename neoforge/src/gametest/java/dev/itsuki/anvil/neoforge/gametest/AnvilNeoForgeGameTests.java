package dev.itsuki.anvil.neoforge.gametest;

import dev.itsuki.anvil.harness.AnvilBenchRunner;
import dev.itsuki.anvil.harness.ParityOracle;
import dev.itsuki.anvil.harness.asset.AssetHarnessSuite;
import dev.itsuki.anvil.harness.lightredstone.LightRedstoneHarnessSuite;
import dev.itsuki.anvil.harness.network.NetworkHarnessSuite;
import dev.itsuki.anvil.harness.spatialv2.SpatialV2HarnessSuite;
import dev.itsuki.anvil.harness.worldgen.WorldgenHarnessSuite;
import java.nio.file.Path;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.FunctionGameTestInstance;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.TestData;
import net.minecraft.gametest.framework.TestEnvironmentDefinition;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.gametest.GameTestHooks;
import net.neoforged.neoforge.registries.RegisterEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod("anvil_gametest")
public final class AnvilNeoForgeGameTests {
    private static final Logger LOGGER = LoggerFactory.getLogger("AnvilNeoForgeGameTests");

    private static final Identifier FN_PARITY_ID = Identifier.fromNamespaceAndPath("anvil_gametest", "live_shadow_and_replay_parity");
    private static final Identifier FN_FAULTS_ID = Identifier.fromNamespaceAndPath("anvil_gametest", "negative_fault_controls");
    private static final Identifier FN_BENCH_ID = Identifier.fromNamespaceAndPath("anvil_gametest", "alternating_broadphase_bench");
    private static final Identifier FN_PHASE1_ID = Identifier.fromNamespaceAndPath("anvil_gametest", "phase1_modules_parity_and_bench");

    private static final ResourceKey<Consumer<GameTestHelper>> KEY_PARITY =
        ResourceKey.create(Registries.TEST_FUNCTION, FN_PARITY_ID);
    private static final ResourceKey<Consumer<GameTestHelper>> KEY_FAULTS =
        ResourceKey.create(Registries.TEST_FUNCTION, FN_FAULTS_ID);
    private static final ResourceKey<Consumer<GameTestHelper>> KEY_BENCH =
        ResourceKey.create(Registries.TEST_FUNCTION, FN_BENCH_ID);
    private static final ResourceKey<Consumer<GameTestHelper>> KEY_PHASE1 =
        ResourceKey.create(Registries.TEST_FUNCTION, FN_PHASE1_ID);

    public AnvilNeoForgeGameTests(IEventBus modBus) {
        if (FMLEnvironment.getDist() == Dist.CLIENT && Boolean.getBoolean("anvil.client.smokeTest")) {
            AnvilNeoForgeClientSmokeTest.register();
            return;
        }
        if (!GameTestHooks.isGametestEnabled()) {
            return;
        }
        modBus.addListener(RegisterEvent.class, event -> {
            event.register(Registries.TEST_FUNCTION, helper -> {
                helper.register(FN_PARITY_ID, AnvilNeoForgeGameTests::verifyLiveShadowAndReplayParity);
                helper.register(FN_FAULTS_ID, AnvilNeoForgeGameTests::verifyNegativeFaultControls);
                helper.register(FN_BENCH_ID, AnvilNeoForgeGameTests::runVettedAlternatingBroadphaseBenchmark);
                helper.register(FN_PHASE1_ID, AnvilNeoForgeGameTests::anvilPhase1ModulesParityAndBench);
            });
        });

        modBus.addListener(RegisterGameTestsEvent.class, event -> {
            Holder<TestEnvironmentDefinition<?>> env = event.registerEnvironment(
                Identifier.fromNamespaceAndPath("anvil_gametest", "default")
            );
            Identifier emptyStructure = Identifier.withDefaultNamespace("empty");

            event.registerTest(
                FN_PARITY_ID,
                new FunctionGameTestInstance(KEY_PARITY, new TestData<>(env, emptyStructure, 400, 0, true))
            );
            event.registerTest(
                FN_FAULTS_ID,
                new FunctionGameTestInstance(KEY_FAULTS, new TestData<>(env, emptyStructure, 400, 0, true))
            );
            event.registerTest(
                FN_BENCH_ID,
                new FunctionGameTestInstance(KEY_BENCH, new TestData<>(env, emptyStructure, 800, 0, true))
            );
            event.registerTest(
                FN_PHASE1_ID,
                new FunctionGameTestInstance(KEY_PHASE1, new TestData<>(env, emptyStructure, 1600, 0, true))
            );
        });
    }

    private static void verifyLiveShadowAndReplayParity(GameTestHelper helper) {
        BlockPos anchor = helper.absolutePos(new BlockPos(8, 4, 8));
        ParityOracle.ParityVerdict verdict = ParityOracle.runLiveShadowAndReplaySuite(helper.getLevel(), anchor);
        if (!verdict.passed()) {
            throw helper.assertionException("Anvil ParityOracle failed: " + verdict.diagnostic());
        }
        helper.succeed();
    }

    private static void verifyNegativeFaultControls(GameTestHelper helper) {
        BlockPos anchor = helper.absolutePos(new BlockPos(64, 4, 8));
        ParityOracle.runNegativeFaultControlsSuite(helper.getLevel(), anchor);
        helper.succeed();
    }

    private static void runVettedAlternatingBroadphaseBenchmark(GameTestHelper helper) {
        BlockPos anchor = helper.absolutePos(new BlockPos(128, 4, 8));
        AnvilBenchRunner.BenchReport report = AnvilBenchRunner.runCrowdedBroadphaseBench(
            helper.getLevel(),
            anchor,
            Path.of("anvil-bench-neoforge.json")
        );
        if (report.errorCount() != 0 || !report.checksumMatched() || report.nativeWorkStats().queriesExecuted() <= 0L) {
            throw helper.assertionException("AnvilBenchRunner failed verification: " + report);
        }
        helper.succeed();
    }

    private static void anvilPhase1ModulesParityAndBench(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        try {
            WorldgenHarnessSuite.runParityAndFaultSuite(level);
            LightRedstoneHarnessSuite.runParityAndFaultSuite(level);
            AssetHarnessSuite.runParityAndFaultSuite(level);
            NetworkHarnessSuite.runParityAndFaultSuite(level);
            SpatialV2HarnessSuite.runParityAndFaultSuite(level);

            WorldgenHarnessSuite.runBenchmarkSuite(level, "neoforge");
            LightRedstoneHarnessSuite.runBenchmarkSuite(level, "neoforge");
            AssetHarnessSuite.runBenchmarkSuite(level, "neoforge");
            NetworkHarnessSuite.runBenchmarkSuite(level, "neoforge");
            SpatialV2HarnessSuite.runBenchmarkSuite(level, "neoforge");
        } catch (Throwable t) {
            LOGGER.error("Phase 1 slice harness failed on NeoForge", t);
            throw helper.assertionException("Phase 1 slice harness failed: " + t);
        }
        helper.succeed();
    }
}
