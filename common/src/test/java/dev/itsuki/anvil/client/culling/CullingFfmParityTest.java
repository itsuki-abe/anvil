package dev.itsuki.anvil.client.culling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.ArmorStandRenderer;
import net.minecraft.client.renderer.entity.EndCrystalRenderer;
import net.minecraft.client.renderer.entity.FallingBlockRenderer;
import net.minecraft.client.renderer.entity.FishingHookRenderer;
import net.minecraft.client.renderer.entity.GuardianRenderer;
import net.minecraft.client.renderer.entity.ShulkerRenderer;
import net.minecraft.client.renderer.entity.ZombieRenderer;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CullingFfmParityTest {

    private record KeyedSection(long key, MemorySegment words) implements Comparable<KeyedSection> {
        @Override
        public int compareTo(KeyedSection other) {
            return Long.compare(this.key, other.key);
        }
    }

    private static MemorySegment buildSortedSectionsTable(Arena arena, KeyedSection... entries) {
        KeyedSection[] sorted = Arrays.copyOf(entries, entries.length);
        Arrays.sort(sorted);
        MemorySegment table = arena.allocate(
            (long) sorted.length * CullingLayouts.OPAQUE_SECTION_ENTRY_LAYOUT.byteSize(),
            CullingLayouts.SIMD_BYTE_ALIGNMENT
        );
        for (int i = 0; i < sorted.length; i++) {
            long base = (long) i * 16L;
            table.set(ValueLayout.JAVA_LONG, base, sorted[i].key());
            table.set(ValueLayout.ADDRESS, base + 8L, sorted[i].words());
        }
        return table;
    }

    private static boolean vanillaFrustumReference(
        Frustum frustum,
        double inflateMargin,
        double x0,
        double y0,
        double z0,
        double x1,
        double y1,
        double z1,
        double fallbackCx,
        double fallbackCy,
        double fallbackCz
    ) {
        AABB box = new AABB(
            x0 - inflateMargin,
            y0 - inflateMargin,
            z0 - inflateMargin,
            x1 + inflateMargin,
            y1 + inflateMargin,
            z1 + inflateMargin
        );
        if (box.hasNaN() || box.getSize() == 0.0D) {
            box = new AABB(
                fallbackCx - 2.0D,
                fallbackCy - 2.0D,
                fallbackCz - 2.0D,
                fallbackCx + 2.0D,
                fallbackCy + 2.0D,
                fallbackCz + 2.0D
            );
        }
        return frustum.isVisible(box);
    }

    @Test
    void zeroDiffFrustumParityAgainstVanillaFrustumAndJomlAcross10000RandomBoxesAndFaults(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, CullingFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        CullingNative bindings = CullingNative.bind(loaded.lookup());
        assertEquals(AnvilLayouts.ANVIL_ABI_VERSION, bindings.abiVersion());

        Random rng = new Random(0x2604_C011_51CE_BEEFL);
        try (AnvilBatchCullBuffer buffer = new AnvilBatchCullBuffer()) {
            final int countPerCamera = 505;
            buffer.ensureCapacity(countPerCamera);

            double[] rawMinX = new double[countPerCamera];
            double[] rawMinY = new double[countPerCamera];
            double[] rawMinZ = new double[countPerCamera];
            double[] rawMaxX = new double[countPerCamera];
            double[] rawMaxY = new double[countPerCamera];
            double[] rawMaxZ = new double[countPerCamera];

            for (int camIdx = 0; camIdx < 20; camIdx++) {
                double camX = (rng.nextDouble() - 0.5D) * 4096.0D;
                double camY = -48.0D + rng.nextDouble() * 320.0D;
                double camZ = (rng.nextDouble() - 0.5D) * 4096.0D;
                float yawRad = (float) ((rng.nextDouble() - 0.5D) * Math.PI * 2.0D);
                float pitchRad = (float) ((rng.nextDouble() - 0.5D) * Math.PI * 0.9D);
                float fovRad = (float) Math.toRadians(35.0D + rng.nextDouble() * 75.0D);
                float aspect = 0.75F + rng.nextFloat() * 1.5F;
                float zFar = 64.0F + rng.nextFloat() * 256.0F;
                double inflate = (camIdx & 1) == 0 ? 0.5D : 0.0D;

                Matrix4f viewRot = new Matrix4f().rotationXYZ(pitchRad, yawRad, 0.0F);
                Matrix4f proj = new Matrix4f().perspective(fovRad, aspect, 0.05F, zFar);
                Frustum frustum = new Frustum(viewRot, proj);
                frustum.prepare(camX, camY, camZ);
                Matrix4f combined = new Matrix4f(proj).mul(viewRot);

                for (int i = 0; i < countPerCamera; i++) {
                    if (i == 0 && inflate == 0.0D) {
                        rawMinX[i] = camX + 2.0D;
                        rawMinY[i] = camY;
                        rawMinZ[i] = camZ - 10.0D;
                        rawMaxX[i] = rawMinX[i];
                        rawMaxY[i] = rawMinY[i];
                        rawMaxZ[i] = rawMinZ[i];
                    } else if (i == 1) {
                        rawMinX[i] = Double.NaN;
                        rawMinY[i] = camY;
                        rawMinZ[i] = camZ;
                        rawMaxX[i] = camX;
                        rawMaxY[i] = camY;
                        rawMaxZ[i] = camZ;
                    } else {
                        double cx = camX + (rng.nextDouble() - 0.5D) * 180.0D;
                        double cy = camY + (rng.nextDouble() - 0.5D) * 120.0D;
                        double cz = camZ + (rng.nextDouble() - 0.5D) * 180.0D;
                        double hx = 0.1D + rng.nextDouble() * 3.0D;
                        double hy = 0.1D + rng.nextDouble() * 3.0D;
                        double hz = 0.1D + rng.nextDouble() * 3.0D;
                        rawMinX[i] = cx - hx;
                        rawMinY[i] = cy - hy;
                        rawMinZ[i] = cz - hz;
                        rawMaxX[i] = cx + hx;
                        rawMaxY[i] = cy + hy;
                        rawMaxZ[i] = cz + hz;
                    }
                    buffer.stageBox(i, rawMinX[i], rawMinY[i], rawMinZ[i], rawMaxX[i], rawMaxY[i], rawMaxZ[i]);
                }

                buffer.writeParams(
                    camX,
                    camY,
                    camZ,
                    inflate,
                    16.0D,
                    combined,
                    128,
                    0,
                    CullingLayouts.ANVIL_CULL_FAULT_NONE
                );

                int rc = bindings.cullAabbsRaw(
                    buffer.paramsSegment(),
                    buffer.minX(),
                    buffer.minY(),
                    buffer.minZ(),
                    buffer.maxX(),
                    buffer.maxY(),
                    buffer.maxZ(),
                    countPerCamera,
                    MemorySegment.NULL,
                    0,
                    buffer.visibleFlags(),
                    buffer.statsSegment()
                );
                assertEquals(AnvilLayouts.ANVIL_OK, rc);

                CullingStatsSnapshot stats = CullingNative.readStats(buffer.statsSegment());
                assertEquals(countPerCamera, stats.candidatesTested());
                long expectedPassed = 0L;

                for (int i = 0; i < countPerCamera; i++) {
                    double fcx = Double.isNaN(rawMinX[i]) ? rawMaxX[i] : 0.5D * (rawMinX[i] + rawMaxX[i]);
                    double fcy = 0.5D * (rawMinY[i] + rawMaxY[i]);
                    double fcz = 0.5D * (rawMinZ[i] + rawMaxZ[i]);
                    boolean expected = vanillaFrustumReference(
                        frustum,
                        inflate,
                        rawMinX[i],
                        rawMinY[i],
                        rawMinZ[i],
                        rawMaxX[i],
                        rawMaxY[i],
                        rawMaxZ[i],
                        fcx,
                        fcy,
                        fcz
                    );
                    if (expected) {
                        expectedPassed++;
                    }
                    assertEquals(expected, buffer.isVisible(i), "Mismatch at cam=" + camIdx + " box=" + i);
                }
                assertEquals(expectedPassed, stats.frustumPassed());

                buffer.writeParams(
                    camX,
                    camY,
                    camZ,
                    inflate,
                    16.0D,
                    combined,
                    128,
                    0,
                    CullingLayouts.ANVIL_CULL_FAULT_INVERT_FRUSTUM
                );
                int invRc = bindings.cullAabbsRaw(
                    buffer.paramsSegment(),
                    buffer.minX(),
                    buffer.minY(),
                    buffer.minZ(),
                    buffer.maxX(),
                    buffer.maxY(),
                    buffer.maxZ(),
                    countPerCamera,
                    MemorySegment.NULL,
                    0,
                    buffer.visibleFlags(),
                    buffer.statsSegment()
                );
                assertEquals(AnvilLayouts.ANVIL_OK, invRc);
                CullingStatsSnapshot invStats = CullingNative.readStats(buffer.statsSegment());
                assertEquals(countPerCamera - expectedPassed, invStats.frustumPassed());
            }
        }
    }

    @Test
    void conservativeNineRayDdaOccludesBehindSolidStoneWallAndPreservesPeepholesSlitsAndBlockEntities(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, CullingFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        CullingNative bindings = CullingNative.bind(loaded.lookup());

        Matrix4f viewRot = new Matrix4f().rotationXYZ((float) Math.toRadians(10.0D), (float) Math.PI, 0.0F);
        Matrix4f proj = new Matrix4f().perspective((float) Math.toRadians(70.0D), 16.0F / 9.0F, 0.05F, 256.0F);
        Matrix4f combined = new Matrix4f(proj).mul(viewRot);

        try (Arena arena = Arena.ofConfined(); AnvilBatchCullBuffer buffer = new AnvilBatchCullBuffer()) {
            MemorySegment zeroWords = arena.allocate(CullingLayouts.OPAQUE_WORDS_BYTE_SIZE, CullingLayouts.SIMD_BYTE_ALIGNMENT);
            zeroWords.fill((byte) 0);
            MemorySegment floorNear = arena.allocate(CullingLayouts.OPAQUE_WORDS_BYTE_SIZE, CullingLayouts.SIMD_BYTE_ALIGNMENT);
            floorNear.fill((byte) 0);
            MemorySegment floorFar = arena.allocate(CullingLayouts.OPAQUE_WORDS_BYTE_SIZE, CullingLayouts.SIMD_BYTE_ALIGNMENT);
            floorFar.fill((byte) 0);
            MemorySegment wallSec = arena.allocate(CullingLayouts.OPAQUE_WORDS_BYTE_SIZE, CullingLayouts.SIMD_BYTE_ALIGNMENT);
            wallSec.fill((byte) 0);
            MemorySegment negWallSec = arena.allocate(CullingLayouts.OPAQUE_WORDS_BYTE_SIZE, CullingLayouts.SIMD_BYTE_ALIGNMENT);
            negWallSec.fill((byte) 0);

            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    AnvilClientOcclusionCache.setOpaqueVoxelBit(floorNear, x, 63, z);
                    AnvilClientOcclusionCache.setOpaqueVoxelBit(floorFar, x, 63, 16 + z);
                }
            }

            for (int x = 1; x <= 15; x++) {
                for (int y = 64; y <= 72; y++) {
                    for (int z = 21; z <= 22; z++) {
                        if (x == 12 && y == 66) {
                            continue;
                        }
                        if (x == 4 && y >= 65 && y <= 67) {
                            continue;
                        }
                        AnvilClientOcclusionCache.setOpaqueVoxelBit(wallSec, x, y, z);
                    }
                }
            }
            for (int x = -4; x <= -1; x++) {
                for (int y = 64; y <= 72; y++) {
                    for (int z = 21; z <= 22; z++) {
                        AnvilClientOcclusionCache.setOpaqueVoxelBit(negWallSec, x, y, z);
                    }
                }
            }

            MemorySegment table = buildSortedSectionsTable(
                arena,
                new KeyedSection(SectionPos.asLong(0, 3, 0), floorNear),
                new KeyedSection(SectionPos.asLong(0, 4, 0), zeroWords),
                new KeyedSection(SectionPos.asLong(-1, 4, 0), zeroWords),
                new KeyedSection(SectionPos.asLong(0, 3, 1), floorFar),
                new KeyedSection(SectionPos.asLong(0, 4, 1), wallSec),
                new KeyedSection(SectionPos.asLong(-1, 4, 1), negWallSec)
            );

            buffer.stageBox(0, 10.25D, 64.0D, 12.25D, 10.75D, 65.975D, 12.75D);
            buffer.stageBox(1, 8.25D, 64.0D, 25.25D, 8.75D, 65.975D, 25.75D);
            buffer.stageBox(2, 13.25D, 65.8D, 25.25D, 13.75D, 66.8D, 25.75D);
            buffer.stageBox(3, 3.20D, 65.2D, 25.25D, 3.70D, 66.9D, 25.75D);
            buffer.stageBox(4, -2.75D, 64.0D, 25.25D, -2.25D, 65.975D, 25.75D);

            buffer.writeParams(
                8.5D,
                66.0D,
                8.5D,
                0.5D,
                16.0D,
                combined,
                128,
                CullingLayouts.ANVIL_CULL_FLAG_ENABLE_OCCLUSION,
                CullingLayouts.ANVIL_CULL_FAULT_NONE
            );

            int rc = bindings.cullAabbsRaw(
                buffer.paramsSegment(),
                buffer.minX(),
                buffer.minY(),
                buffer.minZ(),
                buffer.maxX(),
                buffer.maxY(),
                buffer.maxZ(),
                5,
                table,
                6,
                buffer.visibleFlags(),
                buffer.statsSegment()
            );
            assertEquals(AnvilLayouts.ANVIL_OK, rc);
            assertTrue(buffer.isVisible(0));
            assertFalse(buffer.isVisible(1));
            assertTrue(buffer.isVisible(2));
            assertTrue(buffer.isVisible(3));
            assertFalse(buffer.isVisible(4));

            CullingStatsSnapshot stats = CullingNative.readStats(buffer.statsSegment());
            assertEquals(2L, stats.occlusionCulled());
            assertTrue(stats.ddaRaysCast() >= 18L);

            AnvilClientOcclusionCache.setOpaqueVoxelBit(wallSec, 10, 64, 17);
            AnvilClientOcclusionCache.setOpaqueVoxelBit(wallSec, 8, 64, 29);

            buffer.stageBox(0, 10.0D, 64.0D, 17.0D, 11.0D, 65.0D, 18.0D);
            buffer.stageBox(1, 8.0D, 64.0D, 29.0D, 9.0D, 65.0D, 30.0D);
            buffer.writeParams(
                8.5D,
                66.0D,
                8.5D,
                1.0D,
                16.0D,
                combined,
                128,
                CullingLayouts.ANVIL_CULL_FLAG_ENABLE_OCCLUSION | CullingLayouts.ANVIL_CULL_FLAG_EXCLUDE_TARGET_VOXEL,
                CullingLayouts.ANVIL_CULL_FAULT_NONE
            );

            int beRc = bindings.cullAabbsRaw(
                buffer.paramsSegment(),
                buffer.minX(),
                buffer.minY(),
                buffer.minZ(),
                buffer.maxX(),
                buffer.maxY(),
                buffer.maxZ(),
                2,
                table,
                6,
                buffer.visibleFlags(),
                buffer.statsSegment()
            );
            assertEquals(AnvilLayouts.ANVIL_OK, beRc);
            assertTrue(buffer.isVisible(0));
            assertFalse(buffer.isVisible(1));

            buffer.writeParams(
                8.5D,
                66.0D,
                8.5D,
                1.0D,
                16.0D,
                combined,
                128,
                CullingLayouts.ANVIL_CULL_FLAG_ENABLE_OCCLUSION | CullingLayouts.ANVIL_CULL_FLAG_EXCLUDE_TARGET_VOXEL,
                CullingLayouts.ANVIL_CULL_FAULT_FORCE_OCCLUDED
            );
            int faultRc = bindings.cullAabbsRaw(
                buffer.paramsSegment(),
                buffer.minX(),
                buffer.minY(),
                buffer.minZ(),
                buffer.maxX(),
                buffer.maxY(),
                buffer.maxZ(),
                2,
                table,
                6,
                buffer.visibleFlags(),
                buffer.statsSegment()
            );
            assertEquals(AnvilLayouts.ANVIL_OK, faultRc);
            assertFalse(buffer.isVisible(0));
            assertFalse(buffer.isVisible(1));
        }
    }

    @Test
    void dynamicFpsFastQuitAndClassifierContracts(@TempDir Path tempDir) throws Exception {
        assertEquals(120, AnvilDynamicFpsController.evaluateLimit(120, 120, false, true, true, false, false, 1, 15));
        assertEquals(15, AnvilDynamicFpsController.evaluateLimit(120, 120, false, false, true, false, false, 1, 15));
        assertEquals(1, AnvilDynamicFpsController.evaluateLimit(120, 10, true, false, true, false, false, 1, 15));
        assertEquals(120, AnvilDynamicFpsController.evaluateLimit(120, 120, false, false, true, false, true, 1, 15));
        assertEquals(10, AnvilDynamicFpsController.evaluateLimit(120, 10, true, false, true, true, false, 1, 15));
        assertEquals(120, AnvilDynamicFpsController.evaluateLimit(120, 120, false, false, false, false, false, 1, 15));

        assertTrue(AnvilFastQuitManager.isBypassed(true, false, true));
        assertTrue(AnvilFastQuitManager.isBypassed(true, true, false));
        assertTrue(AnvilFastQuitManager.isBypassed(false, false, false));
        assertFalse(AnvilFastQuitManager.isBypassed(true, false, false));

        AnvilFastQuitManager fq = new AnvilFastQuitManager();
        Path worldA = tempDir.resolve("saves/worldA");
        Path worldB = tempDir.resolve("saves/worldB");
        AtomicBoolean doneA = new AtomicBoolean(false);
        AtomicBoolean doneB = new AtomicBoolean(false);
        CountDownLatch started = new CountDownLatch(1);

        Thread bgA = new Thread(() -> {
            started.countDown();
            try {
                Thread.sleep(40L);
            } catch (InterruptedException ignored) {
            }
            doneA.set(true);
        }, "test-fastquit-save-a");
        bgA.start();
        assertTrue(started.await(2, TimeUnit.SECONDS));

        fq.registerSavingTask(worldA, doneA::get, () -> {
            try {
                bgA.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        fq.registerSavingTask(worldB, doneB::get, () -> doneB.set(true));

        assertTrue(fq.isSaving(worldA.resolve("../worldA")));
        assertEquals(2, fq.activeSavingCount());

        fq.awaitWorldDirectory(worldA);
        assertTrue(doneA.get());
        assertFalse(fq.isSaving(worldA));
        assertTrue(fq.isSaving(worldB));

        fq.awaitAll();
        assertTrue(doneB.get());
        assertEquals(0, fq.activeSavingCount());

        assertTrue(AnvilEntityCullClassifier.hasCustomShouldRender(EndCrystalRenderer.class));
        assertTrue(AnvilEntityCullClassifier.hasCustomShouldRender(GuardianRenderer.class));
        assertTrue(AnvilEntityCullClassifier.hasCustomShouldRender(ShulkerRenderer.class));
        assertTrue(AnvilEntityCullClassifier.hasCustomShouldRender(FallingBlockRenderer.class));
        assertTrue(AnvilEntityCullClassifier.hasCustomShouldRender(FishingHookRenderer.class));
        assertFalse(AnvilEntityCullClassifier.hasCustomShouldRender(ArmorStandRenderer.class));
        assertFalse(AnvilEntityCullClassifier.hasCustomShouldRender(ZombieRenderer.class));
    }
}
