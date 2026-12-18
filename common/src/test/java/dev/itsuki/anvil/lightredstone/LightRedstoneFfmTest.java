package dev.itsuki.anvil.lightredstone;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.ModuleState;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LightRedstoneFfmTest {
    @Test
    void mixinDiscoveryHonorsLightRedstoneManifestAndLithiumYield() {
        ModuleRegistry activeReg = new ModuleRegistry();
        activeReg.evaluateEarly(mod -> false, key -> null);
        activeReg.activateRuntime(true, "ok");
        assertEquals(ModuleState.ACTIVE_NATIVE, activeReg.state(AnvilModuleId.LIGHTING_REDSTONE));

        List<String> discovered = activeReg.discoverDynamicMixins(
            LightRedstoneFfmTest.class.getClassLoader(),
            ModuleRegistry.class
        );
        assertNotNull(discovered);
        assertTrue(discovered.contains("lightredstone.DataLayerMixin"));
        assertTrue(discovered.contains("lightredstone.LayerLightSectionStorageMixin"));
        assertTrue(discovered.contains("lightredstone.SkyLightSectionStorageMixin"));
        assertTrue(discovered.contains("lightredstone.LevelChunkSectionMixin"));
        assertTrue(discovered.contains("lightredstone.LightEngineMixin"));
        assertTrue(discovered.contains("lightredstone.AnvilLightLevelThreadAccessor"));
        assertTrue(discovered.contains("lightredstone.RedstoneWireBlockAccessor"));
        assertTrue(discovered.contains("lightredstone.RedstoneWireEvaluatorAccessor"));
        assertTrue(discovered.contains("lightredstone.RedstoneWireBlockMixin"));
        assertTrue(discovered.contains("lightredstone.DefaultRedstoneWireEvaluatorMixin"));

        ModuleRegistry lithiumReg = new ModuleRegistry();
        lithiumReg.evaluateEarly("lithium"::equals, key -> null);
        lithiumReg.activateRuntime(true, "ok");
        assertEquals(ModuleState.YIELDED_CONFLICT, lithiumReg.state(AnvilModuleId.ENTITY_SPATIAL));
        assertEquals(ModuleState.ACTIVE_NATIVE, lithiumReg.state(AnvilModuleId.LIGHTING_REDSTONE));

        for (String conflictMod : List.of("scalablelux", "starlight", "alternate-current", "alternate_current")) {
            ModuleRegistry yieldedReg = new ModuleRegistry();
            yieldedReg.evaluateEarly(conflictMod::equals, key -> null);
            assertEquals(ModuleState.YIELDED_CONFLICT, yieldedReg.state(AnvilModuleId.LIGHTING_REDSTONE));
            List<String> yieldedMixins = yieldedReg.discoverDynamicMixins(
                LightRedstoneFfmTest.class.getClassLoader(),
                ModuleRegistry.class
            );
            if (yieldedMixins != null) {
                assertFalse(yieldedMixins.stream().anyMatch(m -> m.startsWith("lightredstone.")));
            }
        }

        Map<String, String> disabledProps = Map.of("anvil.module.lighting_redstone", "false");
        ModuleRegistry disabledReg = new ModuleRegistry();
        disabledReg.evaluateEarly(mod -> false, disabledProps::get);
        assertEquals(ModuleState.DISABLED_CONFIG, disabledReg.state(AnvilModuleId.LIGHTING_REDSTONE));
        assertFalse(disabledReg.shouldApplyMixin("dev.itsuki.anvil.mixin.lightredstone.LightEngineMixin"));
        assertFalse(disabledReg.shouldApplyMixin("dev.itsuki.anvil.mixin.lightredstone.DefaultRedstoneWireEvaluatorMixin"));
    }

    @Test
    void ffmContextRefCountDataLayerParityBoundaryFallbackAndFaultModes(@TempDir Path tempDir) {
        LightRedstoneLayouts.verifyLayouts();

        NativeLoadResult loaded = NativeLoader.load(tempDir, LightRedstoneFfmTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        AnvilNative coreNative = AnvilNative.bind(loaded.lookup());
        LightRedstoneNative lightNative = LightRedstoneNative.bind(loaded.lookup());

        MemorySegment engine = coreNative.createEngine(0L);
        long baselineBytes = coreNative.allocatedBytes(engine);
        assertTrue(baselineBytes > 0L);

        MemorySegment ctx = lightNative.createContext(engine, 128);
        assertTrue(coreNative.allocatedBytes(engine) > baselineBytes);
        lightNative.destroyContext(ctx);
        assertEquals(baselineBytes, coreNative.allocatedBytes(engine));

        MemorySegment survivingCtx = lightNative.createContext(engine, 64);
        coreNative.destroyEngine(engine);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment nibblesNeg = arena.allocate(2048L, 8L);
            MemorySegment nibblesPos = arena.allocate(2048L, 8L);
            MemorySegment propsNeg = arena.allocate(4096L, 8L);
            MemorySegment propsPos = arena.allocate(4096L, 8L);
            nibblesNeg.fill((byte) 0);
            nibblesPos.fill((byte) 0);
            propsNeg.fill((byte) 1);
            propsPos.fill((byte) 1);

            setProp(propsNeg, 15, 0, 15, 1, 15);
            setProp(propsPos, 5, 0, 15, 1, 9);
            setProp(propsPos, 1, 0, 15, 15, 0);

            long secNegKey = SectionPos.asLong(-1, -2, 3);
            long secPosKey = SectionPos.asLong(0, -2, 3);

            MemorySegment views = arena.allocate(2L * LightRedstoneLayouts.SECTION_VIEW_BYTES, 8L);
            writeView(views, 0, secNegKey, nibblesNeg, propsNeg, 1);
            writeView(views, 1, secPosKey, nibblesPos, propsPos, 1);

            MemorySegment checkPos = arena.allocate(2L * Long.BYTES, 8L);
            checkPos.setAtIndex(ValueLayout.JAVA_LONG, 0L, BlockPos.asLong(-1, -32, 63));
            checkPos.setAtIndex(ValueLayout.JAVA_LONG, 1L, BlockPos.asLong(5, -32, 63));

            MemorySegment cfg = arena.allocate(LightRedstoneLayouts.BATCH_CONFIG_LAYOUT);
            writeCfg(cfg, 2, 2, LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE);

            MemorySegment outWork = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment outStats = arena.allocate(LightRedstoneLayouts.LIGHT_STATS_LAYOUT);

            int rc = lightNative.propagateBlockBatchRaw(survivingCtx, cfg, views, checkPos, outWork, outStats);
            assertEquals(LightRedstoneLayouts.ANVIL_OK, rc);
            assertTrue(outWork.get(ValueLayout.JAVA_INT, 0L) > 0);

            LightRedstoneStatsSnapshot stats = LightRedstoneNative.readStats(outStats);
            assertEquals(1L, stats.batchesExecuted());
            assertEquals(2L, stats.nodesChecked());
            assertTrue(stats.increaseSteps() > 0L);
            assertTrue(stats.nibblesWritten() > 0L);

            DataLayer dlNeg = toDataLayer(nibblesNeg);
            DataLayer dlPos = toDataLayer(nibblesPos);
            assertEquals(15, dlNeg.get(15, 0, 15));
            assertEquals(14, dlPos.get(0, 0, 15));
            assertEquals(0, dlPos.get(1, 0, 15));
            assertEquals(9, dlPos.get(5, 0, 15));
            assertEquals(8, dlPos.get(4, 0, 15));

            int dirtyMaskNeg = views.get(ValueLayout.JAVA_INT, 28L);
            assertNotEquals(0, dirtyMaskNeg);
            LongOpenHashSet expectedCornerNeighbors = new LongOpenHashSet();
            SectionPos.aroundAndAtBlockPos(BlockPos.asLong(-1, -32, 63), expectedCornerNeighbors::add);
            LongOpenHashSet decodedNeighbors = decodeDirtySections(secNegKey, dirtyMaskNeg);
            for (long reqSec : expectedCornerNeighbors) {
                assertTrue(decodedNeighbors.contains(reqSec));
            }

            setProp(propsPos, 1, 0, 15, 1, 0);
            MemorySegment savedNeg = arena.allocate(2048L, 8L);
            MemorySegment savedPos = arena.allocate(2048L, 8L);
            savedNeg.copyFrom(nibblesNeg);
            savedPos.copyFrom(nibblesPos);

            MemorySegment wallRemovePos = arena.allocate(ValueLayout.JAVA_LONG);
            wallRemovePos.set(ValueLayout.JAVA_LONG, 0L, BlockPos.asLong(1, -32, 63));

            writeCfg(cfg, 2, 1, LightRedstoneLayouts.ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE);
            assertEquals(
                LightRedstoneLayouts.ANVIL_OK,
                lightNative.propagateBlockBatchRaw(survivingCtx, cfg, views, wallRemovePos, outWork, outStats)
            );
            assertEquals(0, toDataLayer(nibblesPos).get(1, 0, 15));

            nibblesNeg.copyFrom(savedNeg);
            nibblesPos.copyFrom(savedPos);
            writeCfg(cfg, 2, 1, LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE);
            assertEquals(
                LightRedstoneLayouts.ANVIL_OK,
                lightNative.propagateBlockBatchRaw(survivingCtx, cfg, views, wallRemovePos, outWork, outStats)
            );
            assertEquals(13, toDataLayer(nibblesPos).get(1, 0, 15));
            assertEquals(12, toDataLayer(nibblesPos).get(2, 0, 15));

            MemorySegment airNibbles = arena.allocate(2048L, 8L);
            MemorySegment airProps = arena.allocate(4096L, 8L);
            airNibbles.fill((byte) 0);
            airProps.fill((byte) 1);
            setProp(airProps, 8, 8, 8, 1, 15);
            MemorySegment singleView = arena.allocate(LightRedstoneLayouts.SECTION_VIEW_BYTES, 8L);
            writeView(singleView, 0, SectionPos.asLong(0, 0, 0), airNibbles, airProps, 1);
            MemorySegment centerPos = arena.allocate(ValueLayout.JAVA_LONG);
            centerPos.set(ValueLayout.JAVA_LONG, 0L, BlockPos.asLong(8, 8, 8));

            writeCfg(cfg, 1, 1, LightRedstoneLayouts.ANVIL_LIGHT_FAULT_WRONG_ATTENUATION);
            assertEquals(
                LightRedstoneLayouts.ANVIL_OK,
                lightNative.propagateBlockBatchRaw(survivingCtx, cfg, singleView, centerPos, outWork, outStats)
            );
            DataLayer wrongDl = toDataLayer(airNibbles);
            assertEquals(15, wrongDl.get(8, 8, 8));
            assertEquals(13, wrongDl.get(9, 8, 8));

            airNibbles.fill((byte) 0);
            setProp(airProps, 0, 8, 8, 1, 15);
            writeView(singleView, 0, SectionPos.asLong(0, 0, 0), airNibbles, airProps, 1 | (1 << (1 + 4)));
            centerPos.set(ValueLayout.JAVA_LONG, 0L, BlockPos.asLong(0, 8, 8));
            writeCfg(cfg, 1, 1, LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE);
            assertEquals(
                LightRedstoneLayouts.ANVIL_ERR_FALLBACK_REQUIRED,
                lightNative.propagateBlockBatchRaw(survivingCtx, cfg, singleView, centerPos, outWork, outStats)
            );
            assertEquals(0, singleView.get(ValueLayout.JAVA_INT, 28L));

            airNibbles.fill((byte) 0);
            writeView(singleView, 0, SectionPos.asLong(0, 0, 0), airNibbles, airProps, 0);
            assertEquals(
                LightRedstoneLayouts.ANVIL_OK,
                lightNative.propagateBlockBatchRaw(survivingCtx, cfg, singleView, centerPos, outWork, outStats)
            );
            assertArrayEquals(new byte[2048], toDataLayer(airNibbles).getData());
        } finally {
            lightNative.destroyContext(survivingCtx);
        }
    }

    @Test
    void ffmRedstoneWireNetworkSolverParityDiodeLoopsAndFaultModes(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, LightRedstoneFfmTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        LightRedstoneNative lightNative = LightRedstoneNative.bind(loaded.lookup());

        try (Arena arena = Arena.ofConfined()) {
            int n = 18;
            MemorySegment cfg = arena.allocate(LightRedstoneLayouts.REDSTONE_BATCH_CONFIG_LAYOUT);
            MemorySegment nodes = arena.allocate((long) n * LightRedstoneLayouts.REDSTONE_WIRE_NODE_BYTES, 8L);
            MemorySegment outPowers = arena.allocate(n, 4L);
            MemorySegment outChanged = arena.allocate((long) n * Short.BYTES, 4L);
            MemorySegment outChangedCount = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment outStats = arena.allocate(LightRedstoneLayouts.REDSTONE_STATS_LAYOUT);

            nodes.fill((byte) 0);
            for (int i = 0; i < n; i++) {
                int ext = (i == 0) ? 15 : 0;
                int deg = 0;
                int[] nbrs = new int[2];
                if (i > 0) {
                    nbrs[deg++] = i - 1;
                }
                if (i + 1 < n) {
                    nbrs[deg++] = i + 1;
                }
                writeWireNode(nodes, i, 0, ext, deg, nbrs);
            }

            writeRedstoneCfg(cfg, n, LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_NONE);
            int rc = lightNative.solveWireNetworkRaw(cfg, nodes, outPowers, outChanged, outChangedCount, outStats);
            assertEquals(LightRedstoneLayouts.ANVIL_OK, rc);
            assertEquals(15, outChangedCount.get(ValueLayout.JAVA_INT, 0L));
            for (int i = 0; i < n; i++) {
                int expected = Math.max(0, 15 - i);
                assertEquals(expected, Byte.toUnsignedInt(outPowers.get(ValueLayout.JAVA_BYTE, i)));
            }
            RedstoneStatsSnapshot stats = LightRedstoneNative.readRedstoneStats(outStats);
            assertEquals(1L, stats.networksSolved());
            assertEquals(n, stats.wiresEvaluated());
            assertEquals(15L, stats.wiresChanged());

            writeRedstoneCfg(cfg, n, LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_DECAY_BY_TWO);
            assertEquals(
                LightRedstoneLayouts.ANVIL_OK,
                lightNative.solveWireNetworkRaw(cfg, nodes, outPowers, outChanged, outChangedCount, outStats)
            );
            assertEquals(15, Byte.toUnsignedInt(outPowers.get(ValueLayout.JAVA_BYTE, 0)));
            assertEquals(13, Byte.toUnsignedInt(outPowers.get(ValueLayout.JAVA_BYTE, 1)));
            assertEquals(11, Byte.toUnsignedInt(outPowers.get(ValueLayout.JAVA_BYTE, 2)));

            nodes.fill((byte) 0);
            writeWireNode(nodes, 0, 0, 14, 1, new int[] {1});
            writeWireNode(nodes, 1, 0, 0, 0, new int[0]);
            writeRedstoneCfg(cfg, 2, LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_NONE);
            assertEquals(
                LightRedstoneLayouts.ANVIL_OK,
                lightNative.solveWireNetworkRaw(cfg, nodes, outPowers, outChanged, outChangedCount, outStats)
            );
            assertEquals(14, Byte.toUnsignedInt(outPowers.get(ValueLayout.JAVA_BYTE, 0)));
            assertEquals(13, Byte.toUnsignedInt(outPowers.get(ValueLayout.JAVA_BYTE, 1)));

            nodes.fill((byte) 0);
            writeWireNode(nodes, 0, 0, 0, 1, new int[] {1});
            writeWireNode(nodes, 1, 0, 14, 0, new int[0]);
            assertEquals(
                LightRedstoneLayouts.ANVIL_OK,
                lightNative.solveWireNetworkRaw(cfg, nodes, outPowers, outChanged, outChangedCount, outStats)
            );
            assertEquals(0, Byte.toUnsignedInt(outPowers.get(ValueLayout.JAVA_BYTE, 0)));
            assertEquals(14, Byte.toUnsignedInt(outPowers.get(ValueLayout.JAVA_BYTE, 1)));

            writeRedstoneCfg(cfg, LightRedstoneLayouts.ANVIL_REDSTONE_MAX_WIRES + 1, LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_NONE);
            assertEquals(
                LightRedstoneLayouts.ANVIL_ERR_FALLBACK_REQUIRED,
                lightNative.solveWireNetworkRaw(cfg, nodes, outPowers, outChanged, outChangedCount, outStats)
            );
        }
    }

    @Test
    void ffmSkyLightPropagateColumnOpenCloseAndFaultModes(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, LightRedstoneFfmTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        AnvilNative coreNative = AnvilNative.bind(loaded.lookup());
        LightRedstoneNative lightNative = LightRedstoneNative.bind(loaded.lookup());
        MemorySegment engine = coreNative.createEngine(0L);
        MemorySegment ctx = lightNative.createContext(engine, 256);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment nibblesLow = arena.allocate(2048L, 8L);
            MemorySegment nibblesHigh = arena.allocate(2048L, 8L);
            MemorySegment propsLow = arena.allocate(4096L, 8L);
            MemorySegment propsHigh = arena.allocate(4096L, 8L);
            nibblesLow.fill((byte) 0);
            nibblesHigh.fill((byte) 0);
            propsLow.fill((byte) 1);
            propsHigh.fill((byte) 1);

            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    if (x != 8 || z != 8) {
                        setProp(propsHigh, x, 0, z, 15, 0);
                    }
                }
            }

            long secLow = SectionPos.asLong(0, 0, 0);
            long secHigh = SectionPos.asLong(0, 1, 0);
            MemorySegment views = arena.allocate(2L * LightRedstoneLayouts.SECTION_VIEW_BYTES, 8L);
            writeView(views, 0, secLow, nibblesLow, propsLow, 1);
            writeView(views, 1, secHigh, nibblesHigh, propsHigh, 1);

            MemorySegment skyNode = arena.allocate(LightRedstoneLayouts.SKY_CHECK_NODE_BYTES, 8L);
            writeSkyNode(skyNode, 0, BlockPos.asLong(8, 16, 8), 0, 17, 2, 0);

            MemorySegment cfg = arena.allocate(LightRedstoneLayouts.BATCH_CONFIG_LAYOUT);
            writeCfg(cfg, 2, 1, LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE);
            MemorySegment outWork = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment outStats = arena.allocate(LightRedstoneLayouts.LIGHT_STATS_LAYOUT);

            int rc = lightNative.propagateSkyBatchRaw(ctx, cfg, views, skyNode, outWork, outStats);
            assertEquals(LightRedstoneLayouts.ANVIL_OK, rc);
            assertTrue(outWork.get(ValueLayout.JAVA_INT, 0L) > 0);

            DataLayer dlLow = toDataLayer(nibblesLow);
            DataLayer dlHigh = toDataLayer(nibblesHigh);
            for (int y = 0; y < 16; y++) {
                assertEquals(15, dlLow.get(8, y, 8));
                assertEquals(14, dlLow.get(9, y, 8));
                assertEquals(13, dlLow.get(10, y, 8));
                assertEquals(15, dlHigh.get(8, y, 8));
            }
            assertEquals(0, dlHigh.get(9, 0, 8));

            setProp(propsHigh, 8, 0, 8, 15, 0);
            writeSkyNode(skyNode, 0, BlockPos.asLong(8, 16, 8), 17, 17, 2, 0);
            assertEquals(
                LightRedstoneLayouts.ANVIL_OK,
                lightNative.propagateSkyBatchRaw(ctx, cfg, views, skyNode, outWork, outStats)
            );
            DataLayer dlLowClosed = toDataLayer(nibblesLow);
            DataLayer dlHighClosed = toDataLayer(nibblesHigh);
            assertEquals(0, dlHighClosed.get(8, 0, 8));
            assertEquals(15, dlHighClosed.get(8, 1, 8));
            assertEquals(0, dlLowClosed.get(8, 15, 8));
            assertEquals(0, dlLowClosed.get(9, 8, 8));

            nibblesLow.fill((byte) 0);
            nibblesHigh.fill((byte) 0);
            setProp(propsHigh, 8, 0, 8, 1, 0);
            writeSkyNode(skyNode, 0, BlockPos.asLong(8, 16, 8), 0, 17, 2, 0);
            writeCfg(cfg, 2, 1, LightRedstoneLayouts.ANVIL_LIGHT_FAULT_WRONG_ATTENUATION);
            assertEquals(
                LightRedstoneLayouts.ANVIL_OK,
                lightNative.propagateSkyBatchRaw(ctx, cfg, views, skyNode, outWork, outStats)
            );
            assertEquals(13, toDataLayer(nibblesLow).get(9, 8, 8));
        } finally {
            lightNative.destroyContext(ctx);
            coreNative.destroyEngine(engine);
        }
    }

    @Test
    void inBatchClockEvictionNeverAliasesAlreadyStagedSectionProps(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, LightRedstoneFfmTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        AnvilNative coreNative = AnvilNative.bind(loaded.lookup());
        LightRedstoneNative lightNative = LightRedstoneNative.bind(loaded.lookup());
        MemorySegment engine = coreNative.createEngine(0L);

        try (AnvilBlockLightBridge bridge = new AnvilBlockLightBridge(
            lightNative,
            engine,
            Thread.currentThread()
        )) {
            byte[] propsA = new byte[4096];
            java.util.Arrays.fill(propsA, (byte) 0x0F);
            int torchIdx = (8 << 8) | (8 << 4);
            propsA[torchIdx] = (byte) 0xF1;

            byte[] propsB = new byte[4096];
            java.util.Arrays.fill(propsB, (byte) 0x01);

            LongOpenHashSet staged = new LongOpenHashSet(256);
            long seedSec = SectionPos.asLong(0, 4, 0);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        staged.add(SectionPos.offset(seedSec, dx, dy, dz));
                    }
                }
            }
            long[] iterOrder = staged.toLongArray();
            long secPosA = iterOrder[0];
            long secPosB = iterOrder[1];

            bridge.beginBatchSlotPinning();
            bridge.resolveOrStagePropsSegment(secPosA, null, propsA, 1, true, MemorySegment.NULL, 0);
            for (int i = 1; i < 512; i++) {
                bridge.resolveOrStagePropsSegment(SectionPos.asLong(100 + i, 4, 0), null, propsB, 1, true, MemorySegment.NULL, 0);
            }

            bridge.beginBatchSlotPinning();
            MemorySegment segA = bridge.resolveOrStagePropsSegment(secPosA, null, propsA, 1, true, MemorySegment.NULL, 0);
            MemorySegment segB = bridge.resolveOrStagePropsSegment(secPosB, null, propsB, 1, true, MemorySegment.NULL, 0);

            try (Arena a = Arena.ofConfined()) {
                MemorySegment views = a.allocate(2L * LightRedstoneLayouts.SECTION_VIEW_BYTES, 8L);
                MemorySegment layerA = a.allocate(2048L, 8L);
                MemorySegment layerB = a.allocate(2048L, 8L);
                layerA.fill((byte) 0);
                layerB.fill((byte) 0);

                writeView(views, 0, secPosA, layerA, segA, 1);
                writeView(views, 1, secPosB, layerB, segB, 1);

                long torchBlockPos = BlockPos.asLong(
                    SectionPos.sectionToBlockCoord(SectionPos.x(secPosA)),
                    SectionPos.sectionToBlockCoord(SectionPos.y(secPosA)) + 8,
                    SectionPos.sectionToBlockCoord(SectionPos.z(secPosA)) + 8
                );
                MemorySegment checks = a.allocate(ValueLayout.JAVA_LONG);
                checks.set(ValueLayout.JAVA_LONG, 0L, torchBlockPos);

                MemorySegment cfg = a.allocate(LightRedstoneLayouts.BATCH_CONFIG_LAYOUT);
                writeCfg(cfg, 2, 1, LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE);

                MemorySegment outWork = a.allocate(ValueLayout.JAVA_INT);
                MemorySegment ctx = lightNative.createContext(engine, 128);
                try {
                    int rc = lightNative.propagateBlockBatchRaw(ctx, cfg, views, checks, outWork, MemorySegment.NULL);
                    assertEquals(0, rc);
                } finally {
                    lightNative.destroyContext(ctx);
                }

                assertNotEquals(segA.address(), segB.address());
                assertEquals(15, toDataLayer(layerA).get(0, 8, 8));
                assertEquals(0, toDataLayer(layerA).get(1, 8, 8));

                MemorySegment overflow = a.allocate(2L * LightRedstoneLayouts.OPACITY_EMISSION_BYTES, 8L);
                bridge.beginBatchSlotPinning();
                MemorySegment pinned0 = bridge.resolveOrStagePropsSegment(secPosA, null, propsA, 1, true, overflow, 0);
                bridge.resolveOrStagePropsSegment(secPosB, null, propsB, 1, true, overflow, 0);
                for (int i = 2; i < 512; i++) {
                    bridge.resolveOrStagePropsSegment(SectionPos.asLong(100 + i, 4, 0), null, propsB, 1, true, overflow, 0);
                }
                MemorySegment spilled = bridge.resolveOrStagePropsSegment(SectionPos.asLong(999, 4, 0), null, propsB, 1, true, overflow, 0);
                assertEquals(overflow.address(), spilled.address());
                assertEquals((byte) 0xF1, pinned0.get(ValueLayout.JAVA_BYTE, torchIdx));
            }
        } finally {
            coreNative.destroyEngine(engine);
        }
    }

    private static void setProp(MemorySegment props, int lx, int ly, int lz, int opacity, int emission) {
        int idx = (ly << 8) | (lz << 4) | lx;
        props.set(ValueLayout.JAVA_BYTE, idx, (byte) ((emission << 4) | opacity));
    }

    private static void writeView(
        MemorySegment views,
        int slot,
        long sectionPos,
        MemorySegment nibbles,
        MemorySegment props,
        int lightOnBits
    ) {
        long base = (long) slot * LightRedstoneLayouts.SECTION_VIEW_BYTES;
        views.set(ValueLayout.JAVA_LONG, base, sectionPos);
        views.set(ValueLayout.ADDRESS, base + 8L, nibbles);
        views.set(ValueLayout.ADDRESS, base + 16L, props);
        views.set(ValueLayout.JAVA_INT, base + 24L, lightOnBits);
        views.set(ValueLayout.JAVA_INT, base + 28L, 0);
    }

    private static void writeCfg(MemorySegment cfg, int secCount, int checkCount, int faultMode) {
        cfg.set(ValueLayout.JAVA_INT, 0L, secCount);
        cfg.set(ValueLayout.JAVA_INT, 4L, checkCount);
        cfg.set(ValueLayout.JAVA_INT, 8L, faultMode);
        cfg.set(ValueLayout.JAVA_INT, 12L, 0);
        cfg.set(ValueLayout.JAVA_LONG, 16L, 0L);
        cfg.set(ValueLayout.JAVA_LONG, 24L, 0L);
    }

    private static void writeSkyNode(
        MemorySegment nodes,
        int slot,
        long blockPos,
        int lowestSourceY,
        int maxNeighborLowestY,
        int topSectionY,
        int bottomSectionY
    ) {
        long base = (long) slot * LightRedstoneLayouts.SKY_CHECK_NODE_BYTES;
        nodes.set(ValueLayout.JAVA_LONG, base, blockPos);
        nodes.set(ValueLayout.JAVA_INT, base + 8L, lowestSourceY);
        nodes.set(ValueLayout.JAVA_INT, base + 12L, maxNeighborLowestY);
        nodes.set(ValueLayout.JAVA_INT, base + 16L, topSectionY);
        nodes.set(ValueLayout.JAVA_INT, base + 20L, bottomSectionY);
    }

    private static void writeRedstoneCfg(MemorySegment cfg, int nodeCount, int faultMode) {
        cfg.set(ValueLayout.JAVA_INT, 0L, nodeCount);
        cfg.set(ValueLayout.JAVA_INT, 4L, faultMode);
        cfg.set(ValueLayout.JAVA_INT, 8L, 0);
        cfg.set(ValueLayout.JAVA_INT, 12L, 0);
    }

    private static void writeWireNode(
        MemorySegment nodes,
        int slot,
        int currentPower,
        int extPower,
        int neighborCount,
        int[] neighbors
    ) {
        long base = (long) slot * LightRedstoneLayouts.REDSTONE_WIRE_NODE_BYTES;
        nodes.set(ValueLayout.JAVA_BYTE, base, (byte) currentPower);
        nodes.set(ValueLayout.JAVA_BYTE, base + 1L, (byte) extPower);
        nodes.set(ValueLayout.JAVA_BYTE, base + 2L, (byte) neighborCount);
        nodes.set(ValueLayout.JAVA_BYTE, base + 3L, (byte) 0);
        for (int k = 0; k < 12; k++) {
            short v = (k < neighborCount) ? (short) neighbors[k] : (short) 0;
            nodes.set(ValueLayout.JAVA_SHORT, base + 4L + (long) k * Short.BYTES, v);
        }
        nodes.set(ValueLayout.JAVA_INT, base + 28L, 0);
    }

    private static DataLayer toDataLayer(MemorySegment seg) {
        byte[] bytes = new byte[2048];
        MemorySegment.copy(seg, ValueLayout.JAVA_BYTE, 0L, bytes, 0, 2048);
        return new DataLayer(bytes);
    }

    private static LongOpenHashSet decodeDirtySections(long secPos, int mask) {
        LongOpenHashSet out = new LongOpenHashSet();
        for (int ox = 0; ox < 3; ox++) {
            for (int oy = 0; oy < 3; oy++) {
                for (int oz = 0; oz < 3; oz++) {
                    int bit = ox * 9 + oy * 3 + oz;
                    if ((mask & (1 << bit)) != 0) {
                        out.add(SectionPos.offset(secPos, ox - 1, oy - 1, oz - 1));
                    }
                }
            }
        }
        return out;
    }
}
