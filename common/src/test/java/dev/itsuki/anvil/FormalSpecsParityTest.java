package dev.itsuki.anvil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.itsuki.anvil.client.batch.AnvilTrackedBoundsList;
import dev.itsuki.anvil.client.batch.BatchLayouts;
import dev.itsuki.anvil.client.batch.BatchNative;
import dev.itsuki.anvil.client.chunkrender.AnvilBucketDrawEmitter;
import dev.itsuki.anvil.client.chunkrender.AnvilBucketDrawEmitter.DirectDrawGroup;
import dev.itsuki.anvil.client.chunkrender.ChunkRenderLayouts;
import dev.itsuki.anvil.client.shader.AnvilShaderpackSource;
import dev.itsuki.anvil.client.shader.AnvilShaderpackSource.FileEntrySlice;
import dev.itsuki.anvil.client.shader.ShaderLayouts;
import dev.itsuki.anvil.lightredstone.LightRedstoneLayouts;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import dev.itsuki.anvil.network.NetworkLayouts;
import dev.itsuki.anvil.network.NetworkNative;
import dev.itsuki.anvil.offheap.AnvilCompactNeighborTable;
import dev.itsuki.anvil.worldgen.pipeline.AquiferLayouts;
import dev.itsuki.anvil.worldgen.pipeline.AquiferNative;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CorruptedFrameException;
import java.lang.foreign.Arena;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.ScreenArea;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class FormalSpecsParityTest {
    private record BoxArea(ScreenRectangle bounds) implements ScreenArea {}

    private static final int[][] DIR_NORMALS = new int[][] {
        {0, -1, 0},
        {0, 1, 0},
        {0, 0, -1},
        {0, 0, 1},
        {-1, 0, 0},
        {1, 0, 0}
    };

    @Test
    void leanGeneratedVectorsMatchJavaAndNativeFfm(@TempDir Path tempDir) throws Throwable {
        NativeLoadResult loaded = NativeLoader.load(tempDir, FormalSpecsParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        SymbolLookup lookup = loaded.lookup();

        String casesEnv = System.getenv("ANVIL_FORMAL_CASES");
        if (casesEnv != null && !casesEnv.isBlank()) {
            Path dir = Path.of(casesEnv);
            JsonObject bucketJson = JsonParser.parseString(Files.readString(dir.resolve("BucketCulling.json"))).getAsJsonObject();
            JsonObject spatialJson = JsonParser.parseString(Files.readString(dir.resolve("SpatialPacking.json"))).getAsJsonObject();
            JsonObject discreteJson = JsonParser.parseString(Files.readString(dir.resolve("DiscreteKernels.json"))).getAsJsonObject();

            verifyBucketCulling(bucketJson, lookup);
            verifySpatialPacking(spatialJson);
            verifyDiscreteKernels(discreteJson, lookup);
            JsonObject phase6Json = JsonParser.parseString(Files.readString(dir.resolve("Phase6Kernels.json"))).getAsJsonObject();
            verifyPhase6Kernels(phase6Json, lookup);
        } else {
            verifyBucketCulling(buildFallbackBucketJson(), lookup);
            verifySpatialPacking(buildFallbackSpatialJson());
            verifyDiscreteKernels(buildFallbackDiscreteJson(), lookup);
        }
    }

    private static void verifyBucketCulling(JsonObject root, SymbolLookup lookup) throws Throwable {
        JsonArray visCases = root.getAsJsonArray("visMaskCases");
        assertNotNull(visCases);
        assertTrue(visCases.size() > 0);

        for (JsonElement elem : visCases) {
            JsonObject c = elem.getAsJsonObject();
            int camSecX = c.get("camSecX").getAsInt();
            int camSecY = c.get("camSecY").getAsInt();
            int camSecZ = c.get("camSecZ").getAsInt();
            int secX = c.get("secX").getAsInt();
            int secY = c.get("secY").getAsInt();
            int secZ = c.get("secZ").getAsInt();
            int expectedMask = c.get("visMask").getAsInt();

            int actualMask = AnvilBucketDrawEmitter.computeVisMask(camSecX, camSecY, camSecZ, secX, secY, secZ);
            assertEquals(expectedMask, actualMask);
            assertEquals(1, actualMask & 1);
            assertEquals(128, actualMask & 128);

            int[] camOffsets = new int[] {0, 8, 15};
            int[] blkChoices = new int[] {0, 15};
            for (int d = 0; d < 6; d++) {
                if ((actualMask & (1 << (d + 1))) == 0) {
                    int[] n = DIR_NORMALS[d];
                    for (int cox : camOffsets) {
                        for (int coy : camOffsets) {
                            for (int coz : camOffsets) {
                                int cx = camSecX * 16 + cox;
                                int cy = camSecY * 16 + coy;
                                int cz = camSecZ * 16 + coz;
                                for (int bl : blkChoices) {
                                    int px = secX * 16 + bl + (d == 5 ? 1 : 0);
                                    int py = secY * 16 + bl + (d == 1 ? 1 : 0);
                                    int pz = secZ * 16 + bl + (d == 3 ? 1 : 0);
                                    int dot = (cx - px) * n[0] + (cy - py) * n[1] + (cz - pz) * n[2];
                                    assertTrue(dot <= 0);
                                }
                            }
                        }
                    }
                }
            }
        }

        JsonArray gapCases = root.getAsJsonArray("gapMergeCases");
        assertNotNull(gapCases);
        assertTrue(gapCases.size() > 0);

        for (JsonElement elem : gapCases) {
            JsonObject c = elem.getAsJsonObject();
            JsonArray countsJson = c.getAsJsonArray("bucketCounts");
            int[] counts = new int[countsJson.size()];
            for (int i = 0; i < counts.length; i++) {
                counts[i] = countsJson.get(i).getAsInt();
            }
            int visMask = c.get("visMask").getAsInt();
            int gapThreshold = c.get("gapThreshold").getAsInt();
            int expectedMaxIndices = c.get("maxIndices").getAsInt();
            JsonArray expectedDraws = c.getAsJsonArray("draws");

            DirectDrawGroup group = new DirectDrawGroup();
            int actualMaxIndices = AnvilBucketDrawEmitter.emitBucketDraws(group, counts, visMask, gapThreshold, 7, 0);
            assertEquals(expectedMaxIndices, actualMaxIndices);
            assertEquals(expectedDraws.size(), group.drawCount);
            if (counts.length >= 7) {
                assertEquals(group.drawCount > 0, AnvilBucketDrawEmitter.hasAnyVisibleBucketFace(counts, visMask));
            }

            for (int i = 0; i < group.drawCount; i++) {
                JsonObject exp = expectedDraws.get(i).getAsJsonObject();
                int off = i * 5;
                assertEquals(exp.get("indexCount").getAsInt(), group.drawData[off]);
                assertEquals(1, group.drawData[off + 1]);
                assertEquals(0, group.drawData[off + 2]);
                assertEquals(exp.get("baseVertex").getAsInt(), group.drawData[off + 3]);
                assertEquals(7, group.drawData[off + 4]);
            }
        }

        verifyNativeMesher7Buckets(lookup);
    }

    private static void verifyNativeMesher7Buckets(SymbolLookup lookup) throws Throwable {
        MethodHandle mhMesh = Linker.nativeLinker().downcallHandle(
            lookup.find("anvil_mesh_compile_section_quads").orElseThrow(),
            ChunkRenderLayouts.FN_MESH_COMPILE_SECTION_QUADS
        );
        int oneBits = Float.floatToRawIntBits(1.0f);
        try (Arena arena = Arena.ofConfined()) {
            int vol = ChunkRenderLayouts.ANVIL_MESH_GRID_VOLUME;
            MemorySegment vFlags = arena.allocate((long) vol * Short.BYTES, 64L);
            MemorySegment vShade = arena.allocate((long) vol * Integer.BYTES, 64L);
            MemorySegment vLight = arena.allocate((long) vol * Integer.BYTES, 64L);
            for (int i = 0; i < vol; i++) {
                vShade.setAtIndex(ValueLayout.JAVA_INT, i, oneBits);
            }

            int quadCount = 7;
            long qStride = ChunkRenderLayouts.MESH_QUAD_INPUT_LAYOUT.byteSize();
            MemorySegment quadsIn = arena.allocate(qStride * quadCount, 64L);
            quadsIn.fill((byte) 0);

            int baseFlags = ChunkRenderLayouts.ANVIL_QUAD_FLAG_HAS_CULL_DIR
                | ChunkRenderLayouts.ANVIL_QUAD_FLAG_PRECHECKED_VISIBLE
                | ChunkRenderLayouts.ANVIL_QUAD_FLAG_SKIP_FAST_CULL;

            for (int q = 0; q < quadCount; q++) {
                long off = q * qStride;
                int dir = q < 6 ? q : 0;
                quadsIn.set(ValueLayout.JAVA_BYTE, off, (byte) 4);
                quadsIn.set(ValueLayout.JAVA_BYTE, off + 1L, (byte) 4);
                quadsIn.set(ValueLayout.JAVA_BYTE, off + 2L, (byte) 4);
                quadsIn.set(ValueLayout.JAVA_BYTE, off + 3L, (byte) dir);
                quadsIn.set(ValueLayout.JAVA_BYTE, off + 4L, (byte) dir);
                quadsIn.set(ValueLayout.JAVA_BYTE, off + 5L, (byte) dir);
                quadsIn.set(ValueLayout.JAVA_BYTE, off + 6L, (byte) 0);
                quadsIn.set(ValueLayout.JAVA_INT, off + 8L, baseFlags);
                quadsIn.set(ValueLayout.JAVA_INT, off + 12L, 0xFFFFFFFF);
                quadsIn.set(ValueLayout.JAVA_INT, off + 16L, q);
                quadsIn.set(ValueLayout.JAVA_INT, off + 80L, q == 6 ? ChunkRenderLayouts.ANVIL_QUAD_EXT_UNBUCKETED : 0);
            }

            MemorySegment cfg = arena.allocate(ChunkRenderLayouts.MESH_SECTION_CONFIG_LAYOUT.byteSize(), 64L);
            cfg.fill((byte) 0);
            for (int d = 0; d < 6; d++) {
                cfg.set(ValueLayout.JAVA_INT, 4L + (long) d * 4L, oneBits);
            }
            cfg.set(ValueLayout.JAVA_INT, 32L, ChunkRenderLayouts.ANVIL_MESH_CFG_FLAG_BUCKET_FACES);
            cfg.set(ValueLayout.JAVA_INT, 36L, quadCount);
            cfg.set(ValueLayout.JAVA_INT, 40L, 64);
            cfg.set(ValueLayout.JAVA_INT, 44L, 64);
            cfg.set(ValueLayout.JAVA_INT, 48L, 64);

            MemorySegment outSolid = arena.allocate(64L * 32L, 64L);
            MemorySegment outCutout = arena.allocate(64L * 32L, 64L);
            MemorySegment outTrans = arena.allocate(64L * 32L, 64L);
            MemorySegment uniqSolid = arena.allocate(64L * 4L, 64L);
            MemorySegment uniqCutout = arena.allocate(64L * 4L, 64L);
            MemorySegment uniqTrans = arena.allocate(64L * 4L, 64L);
            MemorySegment dedup = arena.allocate(3L * 16L * 4L, 64L);
            dedup.fill((byte) 0xFF);
            MemorySegment emitted = arena.allocate((long) ChunkRenderLayouts.ANVIL_MESH_EMITTED_BUCKETED_LEN * 4L, 64L);
            MemorySegment uniqCounts = arena.allocate(12L, 64L);
            MemorySegment stats = arena.allocate(ChunkRenderLayouts.MESH_SECTION_STATS_LAYOUT.byteSize(), 64L);

            int rc = (int) mhMesh.invokeExact(
                vFlags,
                vShade,
                vLight,
                quadsIn,
                cfg,
                outSolid,
                outCutout,
                outTrans,
                uniqSolid,
                uniqCutout,
                uniqTrans,
                dedup,
                16,
                emitted,
                uniqCounts,
                stats
            );
            assertEquals(AnvilLayouts.ANVIL_OK, rc);
            assertEquals(7, emitted.getAtIndex(ValueLayout.JAVA_INT, 0));
            for (int b = 0; b < 7; b++) {
                assertEquals(1, emitted.getAtIndex(ValueLayout.JAVA_INT, 3 + b));
            }
        }
    }

    private static void verifySpatialPacking(JsonObject root) {
        JsonArray secCases = root.getAsJsonArray("sectionPosCases");
        assertNotNull(secCases);
        assertTrue(secCases.size() > 0);

        for (JsonElement elem : secCases) {
            JsonObject c = elem.getAsJsonObject();
            int x = c.get("x").getAsInt();
            int y = c.get("y").getAsInt();
            int z = c.get("z").getAsInt();
            long expectedPacked = c.get("packed").getAsLong();
            long expectedLo = c.get("intervalLow").getAsLong();
            long expectedHi = c.get("intervalHigh").getAsLong();

            long actualPacked = SectionPos.asLong(x, y, z);
            assertEquals(expectedPacked, actualPacked);
            assertEquals(expectedLo, SectionPos.asLong(x, 0, 0));
            assertEquals(expectedHi, SectionPos.asLong(x, -1, -1));
            assertTrue(expectedLo <= actualPacked);
            assertTrue(actualPacked <= expectedHi);
            assertEquals(c.get("unpackX").getAsInt(), SectionPos.x(actualPacked));
            assertEquals(c.get("unpackY").getAsInt(), SectionPos.y(actualPacked));
            assertEquals(c.get("unpackZ").getAsInt(), SectionPos.z(actualPacked));
        }

        JsonArray neighborCases = root.getAsJsonArray("neighborTableCases");
        assertNotNull(neighborCases);
        assertTrue(neighborCases.size() > 0);

        for (JsonElement elem : neighborCases) {
            JsonObject c = elem.getAsJsonObject();
            JsonArray countsArr = c.getAsJsonArray("counts");
            JsonArray stridesArr = c.getAsJsonArray("strides");
            int propCount = countsArr.size();
            int[] counts = new int[propCount];
            int[] strides = new int[propCount];
            int total = 1;
            for (int i = 0; i < propCount; i++) {
                counts[i] = countsArr.get(i).getAsInt();
                strides[i] = stridesArr.get(i).getAsInt();
                total *= counts[i];
            }
            Object[] states = new Object[total];
            for (int i = 0; i < total; i++) {
                states[i] = Integer.valueOf(i);
            }
            AnvilCompactNeighborTable<Integer> table = new AnvilCompactNeighborTable<>(states, strides, counts);
            int stateIdx = c.get("stateIndex").getAsInt();
            int propIdx = c.get("propIndex").getAsInt();
            int newVal = c.get("newValueIndex").getAsInt();
            int expectedIdx = c.get("expectedIndex").getAsInt();

            int actualIdx = table.lookup(stateIdx, propIdx, newVal).intValue();
            assertEquals(expectedIdx, actualIdx);
            for (int p = 0; p < propCount; p++) {
                int oldDigit = (stateIdx / strides[p]) % counts[p];
                int newDigit = (actualIdx / strides[p]) % counts[p];
                assertEquals(p == propIdx ? newVal : oldDigit, newDigit);
            }
        }

        JsonArray tileCases = root.getAsJsonArray("tileMaskCases");
        assertNotNull(tileCases);
        assertTrue(tileCases.size() > 0);

        for (JsonElement elem : tileCases) {
            JsonObject c = elem.getAsJsonObject();
            JsonArray r1 = c.getAsJsonArray("rect1");
            JsonArray r2 = c.getAsJsonArray("rect2");
            int l1 = r1.get(0).getAsInt();
            int t1 = r1.get(1).getAsInt();
            int rr1 = r1.get(2).getAsInt();
            int b1 = r1.get(3).getAsInt();
            int l2 = r2.get(0).getAsInt();
            int t2 = r2.get(1).getAsInt();
            int rr2 = r2.get(2).getAsInt();
            int b2 = r2.get(3).getAsInt();

            long expectedMask1 = c.get("mask1").getAsLong();
            long expectedMask2 = c.get("mask2").getAsLong();
            boolean expectedMasksOverlap = c.get("masksOverlap").getAsBoolean();
            boolean expectedIntersect = c.get("rectsIntersect").getAsBoolean();

            long actualMask1 = AnvilTrackedBoundsList.computeTileMask(l1, t1, rr1, b1);
            long actualMask2 = AnvilTrackedBoundsList.computeTileMask(l2, t2, rr2, b2);
            assertEquals(expectedMask1, actualMask1);
            assertEquals(expectedMask2, actualMask2);
            assertEquals(expectedMasksOverlap, (actualMask1 & actualMask2) != 0L);
            if (expectedIntersect) {
                assertTrue((actualMask1 & actualMask2) != 0L);
            }

            long w1 = (long) rr1 - (long) l1;
            long h1 = (long) b1 - (long) t1;
            long w2 = (long) rr2 - (long) l2;
            long h2 = (long) b2 - (long) t2;
            if (w1 >= 0L && w1 <= Integer.MAX_VALUE && h1 >= 0L && h1 <= Integer.MAX_VALUE
                && w2 >= 0L && w2 <= Integer.MAX_VALUE && h2 >= 0L && h2 <= Integer.MAX_VALUE) {
                AnvilTrackedBoundsList<BoxArea> list = new AnvilTrackedBoundsList<>();
                list.add(new BoxArea(new ScreenRectangle(l1, t1, (int) w1, (int) h1)));
                for (int pad = 0; pad < 5; pad++) {
                    list.add(new BoxArea(new ScreenRectangle(-9000 - pad * 50, -9000, 10, 10)));
                }
                ScreenRectangle query = new ScreenRectangle(l2, t2, (int) w2, (int) h2);
                if (w2 > 0L && h2 > 0L && l2 > -8000) {
                    assertEquals(expectedIntersect, list.intersects(query));
                }
            }
        }
    }

    private static void verifyDiscreteKernels(JsonObject root, SymbolLookup lookup) throws Throwable {
        verifyDiv255ViaBatchNative(root.getAsJsonArray("div255Cases"), lookup);
        verifyVarint21ViaNetworkNative(
            root.getAsJsonArray("varint21RoundtripCases"),
            root.getAsJsonArray("varint21ErrorCases"),
            lookup
        );
        verifyStd140ViaShaderV4Native(root.getAsJsonObject("std140Program"), lookup);
        verifyRedstoneWireViaLightRedstoneNative(root.getAsJsonArray("redstoneWireCases"), lookup);
        verifySkyLightViaLightRedstoneNative(root.getAsJsonObject("skyLightChamber"), lookup);
    }

    private static void verifyDiv255ViaBatchNative(JsonArray cases, SymbolLookup lookup) {
        assertNotNull(cases);
        assertTrue(cases.size() > 0);
        BatchNative batchApi = BatchNative.bind(lookup);
        int oneBits = Float.floatToRawIntBits(1.0f);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment poseSeg = arena.allocate(BatchLayouts.BATCH_POSE_HEADER_LAYOUT.byteSize(), 64L);
            poseSeg.fill((byte) 0);
            poseSeg.set(ValueLayout.JAVA_INT, 0L, oneBits);
            poseSeg.set(ValueLayout.JAVA_INT, 20L, oneBits);
            poseSeg.set(ValueLayout.JAVA_INT, 40L, oneBits);
            poseSeg.set(ValueLayout.JAVA_INT, 60L, oneBits);
            poseSeg.set(ValueLayout.JAVA_INT, 64L, oneBits);
            poseSeg.set(ValueLayout.JAVA_INT, 80L, oneBits);
            poseSeg.set(ValueLayout.JAVA_INT, 96L, oneBits);
            poseSeg.set(ValueLayout.JAVA_INT, 100L, 4);
            poseSeg.set(ValueLayout.JAVA_INT, 104L, BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B);
            poseSeg.set(ValueLayout.JAVA_INT, 108L, BatchLayouts.ANVIL_BATCH_FLAG_TRUSTED_NORMALS);
            poseSeg.set(ValueLayout.JAVA_INT, 112L, BatchLayouts.ANVIL_BATCH_FAULT_NONE);

            MemorySegment quadSeg = arena.allocate(BatchLayouts.BAKED_QUAD_INPUT_LAYOUT.byteSize(), 64L);
            MemorySegment dstSeg = arena.allocate(BatchLayouts.ENTITY_QUAD_BYTES, 64L);

            for (JsonElement elem : cases) {
                JsonObject c = elem.getAsJsonObject();
                int ch = c.get("channel").getAsInt();
                int br = c.get("brightness").getAsInt();
                int expectedScaled = c.get("scaled").getAsInt();

                quadSeg.fill((byte) 0);
                for (int v = 0; v < 4; v++) {
                    quadSeg.set(ValueLayout.JAVA_INT, 96L + (long) v * 4L, br);
                }
                int argb = 0xFF000000 | ((ch & 0xFF) << 16) | ((ch & 0xFF) << 8) | (ch & 0xFF);
                quadSeg.set(ValueLayout.JAVA_INT, 112L, argb);
                dstSeg.fill((byte) 0);

                int rc = batchApi.packBakedQuadsRaw(
                    poseSeg,
                    quadSeg,
                    1,
                    dstSeg,
                    BatchLayouts.ENTITY_QUAD_BYTES,
                    MemorySegment.NULL
                );
                assertEquals(AnvilLayouts.ANVIL_OK, rc);

                for (int v = 0; v < 4; v++) {
                    int abgr = dstSeg.get(ValueLayout.JAVA_INT, (long) v * 36L + 12L);
                    assertEquals(expectedScaled, abgr & 0xFF);
                    assertEquals(expectedScaled, (abgr >>> 8) & 0xFF);
                    assertEquals(expectedScaled, (abgr >>> 16) & 0xFF);
                    assertEquals(0xFF, (abgr >>> 24) & 0xFF);
                }
            }
        }
    }

    private static void verifyVarint21ViaNetworkNative(
        JsonArray roundtripCases,
        JsonArray errorCases,
        SymbolLookup lookup
    ) throws Throwable {
        assertNotNull(roundtripCases);
        assertNotNull(errorCases);
        assertTrue(roundtripCases.size() > 0);
        assertTrue(errorCases.size() > 0);

        Linker linker = Linker.nativeLinker();
        MethodHandle mhWrite = linker.downcallHandle(
            lookup.find("anvil_net_varint21_write").orElseThrow(),
            NetworkLayouts.FN_NET_VARINT21_WRITE
        );
        MethodHandle mhTryFrame = linker.downcallHandle(
            lookup.find("anvil_net_varint21_try_frame").orElseThrow(),
            NetworkLayouts.FN_NET_VARINT21_TRY_FRAME
        );
        NetworkNative netApi = NetworkNative.bind(lookup);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate(16L, 8L);
            MemorySegment outWord0 = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment outWord1 = arena.allocate(ValueLayout.JAVA_INT);

            int overMaxRc = (int) mhWrite.invokeExact(2097152, buf, 8, outWord0, MemorySegment.NULL);
            assertTrue(overMaxRc != AnvilLayouts.ANVIL_OK);

            for (JsonElement elem : roundtripCases) {
                JsonObject c = elem.getAsJsonObject();
                int payloadLen = c.get("payloadLen").getAsInt();
                int expectedHdrBytes = c.get("headerBytes").getAsInt();
                JsonArray encArr = c.getAsJsonArray("encoded");

                buf.fill((byte) 0);
                int wRc = (int) mhWrite.invokeExact(payloadLen, buf, 8, outWord0, MemorySegment.NULL);
                assertEquals(AnvilLayouts.ANVIL_OK, wRc);
                assertEquals(expectedHdrBytes, outWord0.get(ValueLayout.JAVA_INT, 0L));
                assertEquals(expectedHdrBytes, encArr.size());

                for (int i = 0; i < expectedHdrBytes; i++) {
                    assertEquals(encArr.get(i).getAsInt(), Byte.toUnsignedInt(buf.get(ValueLayout.JAVA_BYTE, i)));
                }

                MemorySegment peekSlice = buf.asSlice(0L, expectedHdrBytes);
                int dRc = (int) mhTryFrame.invokeExact(
                    peekSlice,
                    expectedHdrBytes + payloadLen,
                    NetworkLayouts.ANVIL_NET_FAULT_NONE,
                    outWord0,
                    outWord1,
                    MemorySegment.NULL
                );
                assertEquals(AnvilLayouts.ANVIL_OK, dRc);
                assertEquals(expectedHdrBytes, outWord0.get(ValueLayout.JAVA_INT, 0L));
                assertEquals(payloadLen, outWord1.get(ValueLayout.JAVA_INT, 0L));

                int shortRc = (int) mhTryFrame.invokeExact(
                    peekSlice,
                    expectedHdrBytes + payloadLen - 1,
                    NetworkLayouts.ANVIL_NET_FAULT_NONE,
                    outWord0,
                    outWord1,
                    MemorySegment.NULL
                );
                assertEquals(NetworkLayouts.ANVIL_NET_FRAME_INCOMPLETE, shortRc);
            }

            for (JsonElement elem : errorCases) {
                JsonObject c = elem.getAsJsonObject();
                JsonArray peekArr = c.getAsJsonArray("peek");
                int readable = c.get("readable").getAsInt();
                int expectedStatus = c.get("expectedStatus").getAsInt();

                buf.fill((byte) 0);
                for (int i = 0; i < peekArr.size(); i++) {
                    buf.set(ValueLayout.JAVA_BYTE, i, (byte) peekArr.get(i).getAsInt());
                }
                MemorySegment peekSeg = buf.asSlice(0L, peekArr.size());
                int rc = (int) mhTryFrame.invokeExact(
                    peekSeg,
                    readable,
                    NetworkLayouts.ANVIL_NET_FAULT_NONE,
                    outWord0,
                    outWord1,
                    MemorySegment.NULL
                );
                assertEquals(expectedStatus, rc);

                ByteBuf nettyIn = Unpooled.directBuffer(Math.max(16, readable));
                try {
                    for (int i = 0; i < readable; i++) {
                        int b = i < peekArr.size() ? peekArr.get(i).getAsInt() : 0x42;
                        nettyIn.writeByte(b);
                    }
                    List<Object> decoded = new ArrayList<>();
                    if (expectedStatus == NetworkLayouts.ANVIL_NET_FRAME_INCOMPLETE) {
                        netApi.tryDecodeVarint21Frame(nettyIn, null, decoded);
                        assertTrue(decoded.isEmpty());
                        assertEquals(readable, nettyIn.readableBytes());
                    } else {
                        assertThrows(
                            CorruptedFrameException.class,
                            () -> netApi.tryDecodeVarint21Frame(nettyIn, null, decoded)
                        );
                    }
                } finally {
                    nettyIn.release();
                }
            }
        }
    }

    private static void verifyStd140ViaShaderV4Native(JsonObject prog, SymbolLookup lookup) throws Throwable {
        assertNotNull(prog);
        assertEquals(ShaderLayouts.ANVIL_IRIS_BUILTINS_STD140_BYTES, prog.get("irisBuiltinsBytes").getAsInt());
        int expectedPackBytes = prog.get("packUboTotalBytes").getAsInt();
        JsonArray uniforms = prog.getAsJsonArray("uniforms");
        assertNotNull(uniforms);

        List<String> lines = new ArrayList<>();
        lines.add("#version 330 compatibility");
        for (JsonElement elem : uniforms) {
            JsonObject u = elem.getAsJsonObject();
            String name = u.get("name").getAsString();
            String glslType = u.get("glslType").getAsString();
            boolean isArray = u.get("isArray").getAsBoolean();
            int arrayCount = u.get("arrayCount").getAsInt();
            if (isArray) {
                lines.add("uniform " + glslType + " " + name + "[" + arrayCount + "];");
            } else {
                lines.add("uniform " + glslType + " " + name + ";");
            }
        }
        lines.add("void main() { gl_FragColor = vec4(1.0); }");
        lines.add("");

        Map<String, byte[]> filesMap = new LinkedHashMap<>();
        filesMap.put("shaders/composite.fsh", String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
        AnvilShaderpackSource source = AnvilShaderpackSource.fromMap("formal-std140", null, filesMap);
        byte[] blob = source.blobUtf8();
        List<FileEntrySlice> files = source.files();

        MethodHandle mhPreprocessV4 = Linker.nativeLinker().downcallHandle(
            lookup.find("anvil_shader_preprocess_glsl_v4").orElseThrow(),
            ShaderLayouts.FN_SHADER_PREPROCESS_GLSL_V4
        );

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment blobSeg = arena.allocate(Math.max(16, blob.length), 8L);
            MemorySegment.copy(blob, 0, blobSeg, ValueLayout.JAVA_BYTE, 0L, blob.length);

            MemorySegment filesSeg = arena.allocate(ShaderLayouts.FILE_ENTRY_LAYOUT, files.size());
            long fileStride = ShaderLayouts.FILE_ENTRY_LAYOUT.byteSize();
            for (int i = 0; i < files.size(); i++) {
                FileEntrySlice f = files.get(i);
                long base = (long) i * fileStride;
                filesSeg.set(ValueLayout.JAVA_INT, base, f.pathOffset());
                filesSeg.set(ValueLayout.JAVA_INT, base + 4L, f.pathLen());
                filesSeg.set(ValueLayout.JAVA_INT, base + 8L, f.dataOffset());
                filesSeg.set(ValueLayout.JAVA_INT, base + 12L, f.dataLen());
            }

            MemorySegment cfgSeg = arena.allocate(ShaderLayouts.PREPROCESS_CONFIG_LAYOUT);
            cfgSeg.set(ValueLayout.JAVA_INT, 0L, source.findFileIndex("shaders/composite.fsh"));
            cfgSeg.set(ValueLayout.JAVA_INT, 4L, ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT);
            cfgSeg.set(ValueLayout.JAVA_INT, 8L, 32);
            cfgSeg.set(ValueLayout.JAVA_INT, 12L, 450);
            cfgSeg.set(ValueLayout.JAVA_INT, 16L, ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL);
            cfgSeg.set(ValueLayout.JAVA_INT, 20L, ShaderLayouts.ANVIL_SHADER_FAULT_NONE);

            int outCap = 32768;
            int uniCap = 64;
            int namesCap = 2048;
            MemorySegment outSeg = arena.allocate(outCap, 8L);
            MemorySegment outLenSeg = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment dirSeg = arena.allocate(ShaderLayouts.DIRECTIVES_LAYOUT);
            MemorySegment layoutSeg = arena.allocate(ShaderLayouts.PROGRAM_LAYOUT_V4);
            MemorySegment uniSeg = arena.allocate(ShaderLayouts.UNIFORM_VAR_LAYOUT, uniCap);
            MemorySegment namesSeg = arena.allocate(namesCap, 8L);
            MemorySegment statsSeg = arena.allocate(ShaderLayouts.SHADER_STATS_LAYOUT);

            int rc = (int) mhPreprocessV4.invokeExact(
                blobSeg,
                blob.length,
                filesSeg,
                files.size(),
                cfgSeg,
                outSeg,
                outCap,
                outLenSeg,
                dirSeg,
                layoutSeg,
                uniSeg,
                uniCap,
                namesSeg,
                namesCap,
                statsSeg
            );
            assertEquals(AnvilLayouts.ANVIL_OK, rc);

            int actualPackBytes = layoutSeg.get(ValueLayout.JAVA_INT, 0L);
            int actualUniCount = layoutSeg.get(ValueLayout.JAVA_INT, 4L);
            assertEquals(expectedPackBytes, actualPackBytes);
            assertEquals(uniforms.size(), actualUniCount);

            long uniStride = ShaderLayouts.UNIFORM_VAR_LAYOUT.byteSize();
            int prevEnd = 0;
            for (int i = 0; i < actualUniCount; i++) {
                JsonObject exp = uniforms.get(i).getAsJsonObject();
                long base = (long) i * uniStride;
                int nameOff = uniSeg.get(ValueLayout.JAVA_INT, base);
                int nameLen = uniSeg.get(ValueLayout.JAVA_INT, base + 4L);
                int typeId = uniSeg.get(ValueLayout.JAVA_INT, base + 8L);
                int std140Off = uniSeg.get(ValueLayout.JAVA_INT, base + 12L);
                int std140Size = uniSeg.get(ValueLayout.JAVA_INT, base + 16L);
                int arrayCount = uniSeg.get(ValueLayout.JAVA_INT, base + 20L);

                byte[] nameBytes = new byte[nameLen];
                MemorySegment.copy(namesSeg, ValueLayout.JAVA_BYTE, nameOff, nameBytes, 0, nameLen);
                String actualName = new String(nameBytes, StandardCharsets.UTF_8);

                assertEquals(exp.get("name").getAsString(), actualName);
                assertEquals(exp.get("glslTypeId").getAsInt(), typeId);
                assertEquals(exp.get("arrayCount").getAsInt(), arrayCount);
                assertEquals(exp.get("std140Offset").getAsInt(), std140Off);
                assertEquals(
                    exp.get("ringOffsetAfterBuiltins").getAsInt(),
                    ShaderLayouts.ANVIL_IRIS_BUILTINS_STD140_BYTES + std140Off
                );
                assertEquals(exp.get("std140Size").getAsInt(), std140Size);
                assertTrue(prevEnd <= std140Off);
                assertTrue(std140Size > 0);
                prevEnd = std140Off + std140Size;
            }
            assertTrue(prevEnd <= actualPackBytes);
        }
    }

    private static void verifyRedstoneWireViaLightRedstoneNative(JsonArray cases, SymbolLookup lookup) throws Throwable {
        assertNotNull(cases);
        assertTrue(cases.size() > 0);
        MethodHandle mhSolveWire = Linker.nativeLinker().downcallHandle(
            lookup.find("anvil_redstone_solve_wire_network").orElseThrow(),
            LightRedstoneLayouts.FN_REDSTONE_SOLVE_WIRE_NETWORK
        );

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cfg = arena.allocate(LightRedstoneLayouts.REDSTONE_BATCH_CONFIG_LAYOUT);
            MemorySegment outChangedCount = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment outStats = arena.allocate(LightRedstoneLayouts.REDSTONE_STATS_LAYOUT);

            for (JsonElement elem : cases) {
                JsonObject c = elem.getAsJsonObject();
                int n = c.get("nodeCount").getAsInt();
                JsonArray nodesJson = c.getAsJsonArray("nodes");
                JsonArray expPowers = c.getAsJsonArray("expectedPowers");
                JsonArray expChanged = c.getAsJsonArray("expectedChangedIndices");
                assertEquals(n, nodesJson.size());
                assertEquals(n, expPowers.size());

                MemorySegment nodesSeg = arena.allocate((long) Math.max(1, n) * LightRedstoneLayouts.REDSTONE_WIRE_NODE_BYTES, 8L);
                nodesSeg.fill((byte) 0);
                for (int i = 0; i < n; i++) {
                    JsonObject nd = nodesJson.get(i).getAsJsonObject();
                    int curP = nd.get("currentPower").getAsInt();
                    int extP = nd.get("extPower").getAsInt();
                    JsonArray nbrs = nd.getAsJsonArray("neighbors");
                    long base = (long) i * LightRedstoneLayouts.REDSTONE_WIRE_NODE_BYTES;
                    nodesSeg.set(ValueLayout.JAVA_BYTE, base, (byte) curP);
                    nodesSeg.set(ValueLayout.JAVA_BYTE, base + 1L, (byte) extP);
                    nodesSeg.set(ValueLayout.JAVA_BYTE, base + 2L, (byte) nbrs.size());
                    for (int k = 0; k < nbrs.size(); k++) {
                        nodesSeg.set(ValueLayout.JAVA_SHORT, base + 4L + (long) k * Short.BYTES, (short) nbrs.get(k).getAsInt());
                    }
                }

                cfg.fill((byte) 0);
                cfg.set(ValueLayout.JAVA_INT, 0L, n);
                cfg.set(ValueLayout.JAVA_INT, 4L, LightRedstoneLayouts.ANVIL_REDSTONE_FAULT_NONE);

                MemorySegment outPowers = arena.allocate(Math.max(4, n), 4L);
                MemorySegment outChanged = arena.allocate((long) Math.max(4, n) * Short.BYTES, 4L);
                outChangedCount.set(ValueLayout.JAVA_INT, 0L, 0);

                int rc = (int) mhSolveWire.invokeExact(cfg, nodesSeg, outPowers, outChanged, outChangedCount, outStats);
                assertEquals(LightRedstoneLayouts.ANVIL_OK, rc);

                for (int i = 0; i < n; i++) {
                    assertEquals(expPowers.get(i).getAsInt(), Byte.toUnsignedInt(outPowers.get(ValueLayout.JAVA_BYTE, i)));
                }
                int changedCount = outChangedCount.get(ValueLayout.JAVA_INT, 0L);
                assertEquals(expChanged.size(), changedCount);
                for (int k = 0; k < changedCount; k++) {
                    assertEquals(
                        expChanged.get(k).getAsInt(),
                        Short.toUnsignedInt(outChanged.get(ValueLayout.JAVA_SHORT, (long) k * Short.BYTES))
                    );
                }
            }
        }
    }

    private static void verifySkyLightViaLightRedstoneNative(JsonObject chamber, SymbolLookup lookup) throws Throwable {
        assertNotNull(chamber);
        Linker linker = Linker.nativeLinker();
        MethodHandle mhCreateCtx = linker.downcallHandle(
            lookup.find("anvil_light_create_context").orElseThrow(),
            LightRedstoneLayouts.FN_LIGHT_CREATE_CONTEXT
        );
        MethodHandle mhDestroyCtx = linker.downcallHandle(
            lookup.find("anvil_light_destroy_context").orElseThrow(),
            LightRedstoneLayouts.FN_LIGHT_DESTROY_CONTEXT
        );
        MethodHandle mhSkyBatch = linker.downcallHandle(
            lookup.find("anvil_light_propagate_sky_batch").orElseThrow(),
            LightRedstoneLayouts.FN_LIGHT_PROPAGATE_SKY_BATCH
        );

        AnvilNative coreNative = AnvilNative.bind(lookup);
        MemorySegment engine = coreNative.createEngine(0L);
        long baselineBytes = coreNative.allocatedBytes(engine);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment outCtx = arena.allocate(ValueLayout.ADDRESS);
            int createRc = (int) mhCreateCtx.invokeExact(engine, 256, outCtx);
            assertEquals(LightRedstoneLayouts.ANVIL_OK, createRc);
            MemorySegment ctx = outCtx.get(ValueLayout.ADDRESS, 0L);

            try {
                int z = chamber.get("z").getAsInt();
                int shaftX = chamber.get("shaftX").getAsInt();
                int openLowestSourceY = chamber.get("openLowestSourceY").getAsInt();
                int closedRoofY = chamber.get("closedRoofY").getAsInt();
                int closedLowestSourceY = chamber.get("closedLowestSourceY").getAsInt();
                int maxNeighborLowestY = chamber.get("maxNeighborLowestY").getAsInt();
                JsonArray cells = chamber.getAsJsonArray("cells");

                MemorySegment nibblesLow = arena.allocate(LightRedstoneLayouts.DATA_LAYER_BYTES, 8L);
                MemorySegment nibblesHigh = arena.allocate(LightRedstoneLayouts.DATA_LAYER_BYTES, 8L);
                MemorySegment propsLow = arena.allocate(LightRedstoneLayouts.OPACITY_EMISSION_BYTES, 8L);
                MemorySegment propsHigh = arena.allocate(LightRedstoneLayouts.OPACITY_EMISSION_BYTES, 8L);
                nibblesLow.fill((byte) 0);
                nibblesHigh.fill((byte) 0);
                propsLow.fill((byte) 0x0F);
                propsHigh.fill((byte) 0x0F);

                for (int y = 19; y <= 31; y++) {
                    setLightOpacity(propsHigh, shaftX, y & 15, z, 1);
                }
                for (JsonElement elem : cells) {
                    JsonObject cell = elem.getAsJsonObject();
                    int x = cell.get("x").getAsInt();
                    int y = cell.get("y").getAsInt();
                    int op = cell.get("openOpacity").getAsInt();
                    setLightOpacity(y < 16 ? propsLow : propsHigh, x, y & 15, z, op);
                }

                MemorySegment views = arena.allocate(2L * LightRedstoneLayouts.SECTION_VIEW_BYTES, 8L);
                writeLightSectionView(views, 0, SectionPos.asLong(0, 0, 0), nibblesLow, propsLow);
                writeLightSectionView(views, 1, SectionPos.asLong(0, 1, 0), nibblesHigh, propsHigh);

                MemorySegment skyNode = arena.allocate(LightRedstoneLayouts.SKY_CHECK_NODE_BYTES, 8L);
                writeSkyCheckNode(skyNode, BlockPos.asLong(shaftX, 16, z), openLowestSourceY, maxNeighborLowestY, 2, 0);

                MemorySegment cfg = arena.allocate(LightRedstoneLayouts.BATCH_CONFIG_LAYOUT);
                cfg.fill((byte) 0);
                cfg.set(ValueLayout.JAVA_INT, 0L, 2);
                cfg.set(ValueLayout.JAVA_INT, 4L, 1);
                cfg.set(ValueLayout.JAVA_INT, 8L, LightRedstoneLayouts.ANVIL_LIGHT_FAULT_NONE);

                MemorySegment outWork = arena.allocate(ValueLayout.JAVA_INT);
                MemorySegment outStats = arena.allocate(LightRedstoneLayouts.LIGHT_STATS_LAYOUT);

                int openRc = (int) mhSkyBatch.invokeExact(ctx, cfg, views, skyNode, outWork, outStats);
                assertEquals(LightRedstoneLayouts.ANVIL_OK, openRc);

                DataLayer dlOpenLow = copyToDataLayer(nibblesLow);
                DataLayer dlOpenHigh = copyToDataLayer(nibblesHigh);
                for (JsonElement elem : cells) {
                    JsonObject cell = elem.getAsJsonObject();
                    int x = cell.get("x").getAsInt();
                    int y = cell.get("y").getAsInt();
                    int expOpen = cell.get("expectedOpenLevel").getAsInt();
                    DataLayer dl = y < 16 ? dlOpenLow : dlOpenHigh;
                    assertEquals(expOpen, dl.get(x, y & 15, z));
                }

                for (JsonElement elem : cells) {
                    JsonObject cell = elem.getAsJsonObject();
                    int x = cell.get("x").getAsInt();
                    int y = cell.get("y").getAsInt();
                    int op = cell.get("closedOpacity").getAsInt();
                    setLightOpacity(y < 16 ? propsLow : propsHigh, x, y & 15, z, op);
                }
                views.set(ValueLayout.JAVA_INT, 28L, 0);
                views.set(ValueLayout.JAVA_INT, LightRedstoneLayouts.SECTION_VIEW_BYTES + 28L, 0);
                writeSkyCheckNode(skyNode, BlockPos.asLong(shaftX, closedRoofY, z), closedLowestSourceY, maxNeighborLowestY, 2, 0);

                int closedRc = (int) mhSkyBatch.invokeExact(ctx, cfg, views, skyNode, outWork, outStats);
                assertEquals(LightRedstoneLayouts.ANVIL_OK, closedRc);

                DataLayer dlClosedLow = copyToDataLayer(nibblesLow);
                DataLayer dlClosedHigh = copyToDataLayer(nibblesHigh);
                for (JsonElement elem : cells) {
                    JsonObject cell = elem.getAsJsonObject();
                    int x = cell.get("x").getAsInt();
                    int y = cell.get("y").getAsInt();
                    int expOpen = cell.get("expectedOpenLevel").getAsInt();
                    int expClosed = cell.get("expectedClosedLevel").getAsInt();
                    assertTrue(expClosed <= expOpen);
                    DataLayer dl = y < 16 ? dlClosedLow : dlClosedHigh;
                    assertEquals(expClosed, dl.get(x, y & 15, z));
                }
            } finally {
                mhDestroyCtx.invokeExact(ctx);
            }
            assertEquals(baselineBytes, coreNative.allocatedBytes(engine));
        } finally {
            coreNative.destroyEngine(engine);
        }
    }

    private static void setLightOpacity(MemorySegment props, int lx, int ly, int lz, int opacity) {
        int idx = (ly << 8) | (lz << 4) | lx;
        props.set(ValueLayout.JAVA_BYTE, idx, (byte) (opacity & 0xF));
    }

    private static void writeLightSectionView(
        MemorySegment views,
        int slot,
        long sectionPos,
        MemorySegment nibbles,
        MemorySegment props
    ) {
        long base = (long) slot * LightRedstoneLayouts.SECTION_VIEW_BYTES;
        views.set(ValueLayout.JAVA_LONG, base, sectionPos);
        views.set(ValueLayout.ADDRESS, base + 8L, nibbles);
        views.set(ValueLayout.ADDRESS, base + 16L, props);
        views.set(ValueLayout.JAVA_INT, base + 24L, 1);
        views.set(ValueLayout.JAVA_INT, base + 28L, 0);
    }

    private static void writeSkyCheckNode(
        MemorySegment node,
        long blockPos,
        int lowestSourceY,
        int maxNeighborLowestY,
        int topSectionY,
        int bottomSectionY
    ) {
        node.set(ValueLayout.JAVA_LONG, 0L, blockPos);
        node.set(ValueLayout.JAVA_INT, 8L, lowestSourceY);
        node.set(ValueLayout.JAVA_INT, 12L, maxNeighborLowestY);
        node.set(ValueLayout.JAVA_INT, 16L, topSectionY);
        node.set(ValueLayout.JAVA_INT, 20L, bottomSectionY);
    }

    private static DataLayer copyToDataLayer(MemorySegment seg) {
        byte[] bytes = new byte[2048];
        MemorySegment.copy(seg, ValueLayout.JAVA_BYTE, 0L, bytes, 0, 2048);
        return new DataLayer(bytes);
    }

    private static JsonObject buildFallbackBucketJson() {
        return JsonParser.parseString(
            "{\"visMaskCases\":["
                + "{\"camSecX\":0,\"camSecY\":0,\"camSecZ\":0,\"secX\":0,\"secY\":0,\"secZ\":0,\"visMask\":255},"
                + "{\"camSecX\":0,\"camSecY\":2,\"camSecZ\":0,\"secX\":0,\"secY\":0,\"secZ\":0,\"visMask\":253}"
                + "],\"gapMergeCases\":["
                + "{\"bucketCounts\":[5,16,7,17,9,0,4],\"visMask\":213,\"gapThreshold\":16,\"maxIndices\":168,"
                + "\"draws\":[{\"startFace\":0,\"faceCount\":28,\"indexCount\":168,\"baseVertex\":0},"
                + "{\"startFace\":45,\"faceCount\":13,\"indexCount\":78,\"baseVertex\":180}]}"
                + "]}"
        ).getAsJsonObject();
    }

    private static JsonObject buildFallbackSpatialJson() {
        return JsonParser.parseString(
            "{\"sectionPosCases\":["
                + "{\"x\":-2097152,\"y\":-524288,\"z\":-2097152,\"packed\":-9223369837830995968,"
                + "\"intervalLow\":-9223372036854775808,\"intervalHigh\":-9223367638808264705,"
                + "\"unpackX\":-2097152,\"unpackY\":-524288,\"unpackZ\":-2097152},"
                + "{\"x\":2097150,\"y\":524287,\"z\":2097151,\"packed\":9223365439784484863,"
                + "\"intervalLow\":9223363240761753600,\"intervalHigh\":9223367638808264703,"
                + "\"unpackX\":2097150,\"unpackY\":524287,\"unpackZ\":2097151}"
                + "],\"neighborTableCases\":["
                + "{\"counts\":[3,3,3,3,16],\"strides\":[432,144,48,16,1],"
                + "\"stateIndex\":743,\"propIndex\":3,\"newValueIndex\":2,\"expectedIndex\":759}"
                + "],\"tileMaskCases\":["
                + "{\"rect1\":[0,0,128,128],\"rect2\":[127,127,256,256],\"mask1\":1,\"mask2\":771,"
                + "\"masksOverlap\":true,\"rectsIntersect\":true},"
                + "{\"rect1\":[0,0,128,128],\"rect2\":[128,128,256,256],\"mask1\":1,\"mask2\":512,"
                + "\"masksOverlap\":false,\"rectsIntersect\":false}"
                + "]}"
        ).getAsJsonObject();
    }

    private static JsonObject buildFallbackDiscreteJson() {
        return JsonParser.parseString(
            "{\"div255Cases\":["
                + "{\"channel\":0,\"brightness\":255,\"scaled\":0},"
                + "{\"channel\":128,\"brightness\":128,\"scaled\":64},"
                + "{\"channel\":255,\"brightness\":255,\"scaled\":255}"
                + "],\"varint21RoundtripCases\":["
                + "{\"payloadLen\":1,\"headerBytes\":1,\"encoded\":[1]},"
                + "{\"payloadLen\":128,\"headerBytes\":2,\"encoded\":[128,1]},"
                + "{\"payloadLen\":2097151,\"headerBytes\":3,\"encoded\":[255,255,127]}"
                + "],\"varint21ErrorCases\":["
                + "{\"label\":\"zero\",\"peek\":[0],\"readable\":1,\"expectedStatus\":12},"
                + "{\"label\":\"wide\",\"peek\":[128,128,128],\"readable\":4,\"expectedStatus\":11},"
                + "{\"label\":\"short\",\"peek\":[5],\"readable\":5,\"expectedStatus\":10}"
                + "],\"std140Program\":{"
                + "\"irisBuiltinsBytes\":480,\"packUboTotalBytes\":80,\"uniforms\":["
                + "{\"name\":\"uVec3A\",\"glslType\":\"vec3\",\"glslTypeId\":3,\"isArray\":false,\"arrayCount\":1,"
                + "\"std140Offset\":0,\"ringOffsetAfterBuiltins\":480,\"std140Size\":12},"
                + "{\"name\":\"uFloatB\",\"glslType\":\"float\",\"glslTypeId\":1,\"isArray\":false,\"arrayCount\":1,"
                + "\"std140Offset\":12,\"ringOffsetAfterBuiltins\":492,\"std140Size\":4},"
                + "{\"name\":\"uMat4I\",\"glslType\":\"mat4\",\"glslTypeId\":19,\"isArray\":false,\"arrayCount\":1,"
                + "\"std140Offset\":16,\"ringOffsetAfterBuiltins\":496,\"std140Size\":64}"
                + "]},\"redstoneWireCases\":["
                + "{\"label\":\"diode_3\",\"nodeCount\":3,\"nodes\":["
                + "{\"currentPower\":0,\"extPower\":14,\"neighbors\":[1]},"
                + "{\"currentPower\":13,\"extPower\":0,\"neighbors\":[2]},"
                + "{\"currentPower\":0,\"extPower\":0,\"neighbors\":[1]}"
                + "],\"expectedPowers\":[14,13,12],\"expectedChangedIndices\":[0,2]}"
                + "],\"skyLightChamber\":{"
                + "\"z\":8,\"shaftX\":8,\"openLowestSourceY\":16,\"closedRoofY\":17,"
                + "\"closedLowestSourceY\":18,\"maxNeighborLowestY\":19,\"cells\":["
                + "{\"x\":8,\"y\":16,\"openOpacity\":1,\"closedOpacity\":1,\"expectedOpenLevel\":15,\"expectedClosedLevel\":0},"
                + "{\"x\":8,\"y\":17,\"openOpacity\":1,\"closedOpacity\":15,\"expectedOpenLevel\":15,\"expectedClosedLevel\":0},"
                + "{\"x\":8,\"y\":18,\"openOpacity\":1,\"closedOpacity\":1,\"expectedOpenLevel\":15,\"expectedClosedLevel\":15},"
                + "{\"x\":9,\"y\":18,\"openOpacity\":1,\"closedOpacity\":1,\"expectedOpenLevel\":14,\"expectedClosedLevel\":14}"
                + "]}}"
        ).getAsJsonObject();
    }

    private static void verifyPhase6Kernels(JsonObject phase6Json, SymbolLookup lookup) {
        AquiferLayouts.verifyLayouts();
        AquiferNative aq = AquiferNative.bind(lookup);

        int minGX = phase6Json.get("minGridX").getAsInt();
        int minGY = phase6Json.get("minGridY").getAsInt();
        int minGZ = phase6Json.get("minGridZ").getAsInt();
        int sx = phase6Json.get("gridSizeX").getAsInt();
        int sy = phase6Json.get("gridSizeY").getAsInt();
        int sz = phase6Json.get("gridSizeZ").getAsInt();

        JsonArray cacheArr = phase6Json.getAsJsonArray("cache");
        long[] cache = new long[cacheArr.size()];
        for (int i = 0; i < cache.length; i++) {
            cache[i] = cacheArr.get(i).getAsLong();
        }

        JsonArray blockPosArr = phase6Json.getAsJsonArray("blockPos");
        for (JsonElement el : blockPosArr) {
            JsonObject obj = el.getAsJsonObject();
            int x = obj.get("x").getAsInt();
            int y = obj.get("y").getAsInt();
            int z = obj.get("z").getAsInt();
            long packed = obj.get("packed").getAsLong();
            assertEquals(BlockPos.asLong(x, y, z), packed);
            assertEquals(x, BlockPos.getX(packed));
            assertEquals(y, BlockPos.getY(packed));
            assertEquals(z, BlockPos.getZ(packed));
        }

        JsonArray queries = phase6Json.getAsJsonArray("queries");
        int[] xs = new int[queries.size()];
        int[] ys = new int[queries.size()];
        int[] zs = new int[queries.size()];
        for (int i = 0; i < queries.size(); i++) {
            JsonObject q = queries.get(i).getAsJsonObject();
            int x = q.get("x").getAsInt();
            int y = q.get("y").getAsInt();
            int z = q.get("z").getAsInt();
            xs[i] = x;
            ys[i] = y;
            zs[i] = z;

            AquiferNative.Nearest4 got = aq.findNearest4(
                minGX, minGY, minGZ, sx, sy, sz, cache, x, y, z, AquiferLayouts.ANVIL_AQUIFER_FAULT_NONE
            );
            assertNotNull(got);
            assertEquals(q.get("idx1").getAsInt(), got.idx1());
            assertEquals(q.get("idx2").getAsInt(), got.idx2());
            assertEquals(q.get("idx3").getAsInt(), got.idx3());
            assertEquals(q.get("idx4").getAsInt(), got.idx4());
            assertEquals(q.get("dist1").getAsInt(), got.dist1());
            assertEquals(q.get("dist2").getAsInt(), got.dist2());
            assertEquals(q.get("dist3").getAsInt(), got.dist3());
            assertEquals(q.get("dist4").getAsInt(), got.dist4());

            double expSim12 = 1.0 - (got.dist2() - got.dist1()) / 25.0;
            assertEquals(Double.doubleToRawLongBits(expSim12), Double.doubleToRawLongBits(got.sim12()));

            AquiferNative.Nearest4 faulted = aq.findNearest4(
                minGX, minGY, minGZ, sx, sy, sz, cache, x, y, z, AquiferLayouts.ANVIL_AQUIFER_FAULT_SWAP_NEAREST
            );
            assertNotNull(faulted);
            assertEquals(got.idx1(), faulted.idx2());
            assertEquals(got.idx2(), faulted.idx1());
        }

        AquiferNative.Nearest4[] batch = aq.computeBatch(
            minGX, minGY, minGZ, sx, sy, sz, cache, xs, ys, zs, AquiferLayouts.ANVIL_AQUIFER_FAULT_NONE
        );
        assertNotNull(batch);
        assertEquals(queries.size(), batch.length);
        for (int i = 0; i < queries.size(); i++) {
            JsonObject q = queries.get(i).getAsJsonObject();
            assertEquals(q.get("idx1").getAsInt(), batch[i].idx1());
            assertEquals(q.get("dist1").getAsInt(), batch[i].dist1());
        }
    }
}
