package dev.itsuki.anvil.client.batch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Transparency;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import dev.itsuki.anvil.spatial.v2.SpatialV2Native;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Matrix4f;
import org.joml.Runtime;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryUtil;

class BatchFfmParityTest {
    @Test
    void ffmBakedQuadZeroByteParitySimdOverridesAndFaultControls(@TempDir Path tempDir) throws Exception {
        BatchLayouts.verifyLayouts();
        NativeLoadResult loaded = NativeLoader.load(tempDir, BatchFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        BatchNative api = BatchNative.bind(loaded.lookup());
        SpatialV2Native simdCtl = SpatialV2Native.bind(loaded.lookup());
        AnvilBatchPacker.resetStats();

        try (Arena arena = Arena.ofConfined()) {
            verifyInvalidArgsAndBufferTooSmall(api, arena);

            List<PoseStack> poses = buildDiversePoses();
            SplittableRandom rng = new SplittableRandom(0xC0FFEE_2640L);
            List<BakedQuad> quads = buildDiverseQuads(rng, 25);
            List<QuadInstance> instances = buildDiverseQuadInstances(rng, 25);

            int[] simdModes = simdCtl.hardwareSimdLevel() == 1 ? new int[] {0, 1, 2} : new int[] {0, 1};
            try {
                for (int simdMode : simdModes) {
                    assertEquals(AnvilLayouts.ANVIL_OK, simdCtl.setSimdOverrideRaw(simdMode));
                    for (PoseStack stack : poses) {
                        PoseStack.Pose pose = stack.last();
                        assertZeroByteQuadParity(api, arena, pose, DefaultVertexFormat.ENTITY, BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B, quads, instances);
                        assertZeroByteQuadParity(api, arena, pose, DefaultVertexFormat.BLOCK, BatchLayouts.ANVIL_BATCH_FMT_BLOCK_28B, quads, instances);
                    }
                }
            } finally {
                simdCtl.setSimdOverrideRaw(0);
            }

            verifyMixedBatchAndScalarSequence(api, arena, poses.get(3).last(), quads, instances);
            verifyQuadFaultControl(api, arena, poses.get(2).last(), quads, instances);
        }

        BatchStatsSnapshot snap = AnvilBatchPacker.snapshotStats();
        assertTrue(snap.quadsPacked() > 0L);
        assertEquals(snap.quadsPacked() * 4L, snap.verticesEmitted());
        assertTrue(snap.simdVectorsEvaluated() > 0L);
    }

    @Test
    void ffmNativeImageTransparencyGetPixelsFillRectParityAndFaults(@TempDir Path tempDir) throws Exception {
        NativeLoadResult loaded = NativeLoader.load(tempDir, BatchFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        BatchNative api = BatchNative.bind(loaded.lookup());
        SpatialV2Native simdCtl = SpatialV2Native.bind(loaded.lookup());
        Field pixelsField = NativeImage.class.getDeclaredField("pixels");
        pixelsField.setAccessible(true);

        int[][] dims = {
            {1, 1},
            {7, 5},
            {8, 8},
            {19, 11},
            {33, 9},
            {65, 17}
        };

        int[] simdModes = simdCtl.hardwareSimdLevel() == 1 ? new int[] {0, 1, 2} : new int[] {0, 1};
        SplittableRandom rng = new SplittableRandom(0xBA7C4_1234L);

        try {
            for (int simdMode : simdModes) {
                assertEquals(AnvilLayouts.ANVIL_OK, simdCtl.setSimdOverrideRaw(simdMode));
                for (int[] dim : dims) {
                    int w = dim[0];
                    int h = dim[1];
                    try (NativeImage vanillaImg = new NativeImage(NativeImage.Format.RGBA, w, h, true);
                         NativeImage nativeImg = new NativeImage(NativeImage.Format.RGBA, w, h, true)) {
                        long vanillaPtr = pixelsField.getLong(vanillaImg);
                        long nativePtr = pixelsField.getLong(nativeImg);

                        for (int y = 0; y < h; y++) {
                            for (int x = 0; x < w; x++) {
                                int mode = (x + y * 3) & 3;
                                int alpha = switch (mode) {
                                    case 0 -> 0xFF;
                                    case 1 -> 0x00;
                                    case 2 -> 1 + rng.nextInt(254);
                                    default -> 0xFF;
                                };
                                int argb = (alpha << 24) | (rng.nextInt(0x1000000));
                                vanillaImg.setPixel(x, y, argb);
                                nativeImg.setPixel(x, y, argb);
                            }
                        }

                        assertEquals(
                            vanillaImg.computeTransparency(),
                            AnvilBatchPacker.computeTransparencyDirect(api, nativePtr, w, h, 0, 0, w, h, BatchLayouts.ANVIL_BATCH_FAULT_NONE)
                        );

                        int sx0 = w / 4;
                        int sy0 = h / 4;
                        int sx1 = Math.max(sx0, w - (w / 5));
                        int sy1 = Math.max(sy0, h - (h / 5));
                        assertEquals(
                            vanillaImg.computeTransparency(sx0, sy0, sx1, sy1),
                            AnvilBatchPacker.computeTransparencyDirect(api, nativePtr, w, h, sx0, sy0, sx1, sy1, BatchLayouts.ANVIL_BATCH_FAULT_NONE)
                        );

                        assertArrayEquals(
                            vanillaImg.getPixels(),
                            AnvilBatchPacker.abgrToArgbCopyDirect(api, nativePtr, w * h, BatchLayouts.ANVIL_BATCH_FAULT_NONE)
                        );

                        int fillColor = 0xCC3478DE;
                        int fw = Math.max(1, w - sx0);
                        int fh = Math.max(1, h - sy0);
                        vanillaImg.fillRect(sx0, sy0, fw, fh, fillColor);
                        assertTrue(AnvilBatchPacker.fillRectDirect(
                            api,
                            nativePtr,
                            w,
                            h,
                            sx0,
                            sy0,
                            sx0 + fw,
                            sy0 + fh,
                            fillColor,
                            BatchLayouts.ANVIL_BATCH_FAULT_NONE
                        ));

                        assertArrayEquals(vanillaImg.getPixels(), nativeImg.getPixels());
                        long byteLen = (long) w * (long) h * 4L;
                        byte[] vanillaRaw = toBytes(MemoryUtil.memByteBuffer(vanillaPtr, (int) byteLen));
                        byte[] nativeRaw = toBytes(MemoryUtil.memByteBuffer(nativePtr, (int) byteLen));
                        assertArrayEquals(vanillaRaw, nativeRaw);

                        Transparency clean = vanillaImg.computeTransparency();
                        Transparency inverted = AnvilBatchPacker.computeTransparencyDirect(
                            api,
                            nativePtr,
                            w,
                            h,
                            0,
                            0,
                            w,
                            h,
                            BatchLayouts.ANVIL_BATCH_FAULT_INVERT_TRANSPARENCY
                        );
                        assertNotNull(inverted);
                        assertNotEquals(clean, inverted);
                        assertEquals(!clean.hasTransparent(), inverted.hasTransparent());
                        assertEquals(!clean.hasTranslucent(), inverted.hasTranslucent());
                    }
                }
            }

            for (int alphaKind = 0; alphaKind < 4; alphaKind++) {
                try (NativeImage img = new NativeImage(NativeImage.Format.RGBA, 17, 5, true)) {
                    long ptr = pixelsField.getLong(img);
                    for (int y = 0; y < 5; y++) {
                        for (int x = 0; x < 17; x++) {
                            int a = switch (alphaKind) {
                                case 0 -> 255;
                                case 1 -> (x == 16 && y == 4) ? 0 : 255;
                                case 2 -> (x == 16 && y == 4) ? 128 : 255;
                                default -> (x == 0) ? 0 : ((x == 16) ? 64 : 255);
                            };
                            img.setPixel(x, y, (a << 24) | 0x224466);
                        }
                    }
                    assertEquals(
                        img.computeTransparency(),
                        AnvilBatchPacker.computeTransparencyDirect(api, ptr, 17, 5, 0, 0, 17, 5, BatchLayouts.ANVIL_BATCH_FAULT_NONE)
                    );
                }
            }
        } finally {
            simdCtl.setSimdOverrideRaw(0);
        }
    }

    private static void verifyInvalidArgsAndBufferTooSmall(BatchNative api, Arena arena) {
        MemorySegment poseSeg = arena.allocate(BatchLayouts.BATCH_POSE_HEADER_LAYOUT, 64L);
        MemorySegment quadSeg = arena.allocate(BatchLayouts.BAKED_QUAD_INPUT_LAYOUT, 64L);
        MemorySegment dstSeg = arena.allocate(256L, 64L);
        MemorySegment cfgSeg = arena.allocate(BatchLayouts.IMAGE_OP_CONFIG_LAYOUT, 64L);
        MemorySegment maskSeg = arena.allocate(ValueLayout.JAVA_INT);

        assertEquals(
            AnvilLayouts.ANVIL_ERR_INVALID_ARG,
            api.packBakedQuadsRaw(MemorySegment.NULL, quadSeg, 1, dstSeg, 144, MemorySegment.NULL)
        );
        assertEquals(
            AnvilLayouts.ANVIL_ERR_INVALID_ARG,
            api.packBakedQuadsRaw(poseSeg, MemorySegment.NULL, 1, dstSeg, 144, MemorySegment.NULL)
        );
        assertEquals(
            AnvilLayouts.ANVIL_OK,
            api.packBakedQuadsRaw(poseSeg, MemorySegment.NULL, 0, MemorySegment.NULL, 0, MemorySegment.NULL)
        );
        assertEquals(
            AnvilLayouts.ANVIL_ERR_BUFFER_TOO_SMALL,
            api.packBakedQuadsRaw(poseSeg, quadSeg, 1, dstSeg, 143, MemorySegment.NULL)
        );
        assertEquals(
            AnvilLayouts.ANVIL_ERR_INVALID_ARG,
            api.computeTransparencyRgbaRaw(MemorySegment.NULL, 0L, cfgSeg, maskSeg, MemorySegment.NULL)
        );
        assertEquals(
            AnvilLayouts.ANVIL_ERR_INVALID_ARG,
            api.abgrToArgbCopyRaw(MemorySegment.NULL, dstSeg, 1, 0, MemorySegment.NULL)
        );
        assertEquals(
            AnvilLayouts.ANVIL_ERR_INVALID_ARG,
            api.fillRectRgbaRaw(MemorySegment.NULL, 0L, cfgSeg, MemorySegment.NULL)
        );
    }

    private static void assertZeroByteQuadParity(
        BatchNative api,
        Arena arena,
        PoseStack.Pose pose,
        VertexFormat format,
        int formatKind,
        List<BakedQuad> quads,
        List<QuadInstance> instances
    ) throws Exception {
        int vertexBytes = format.getVertexSize();
        int totalBytes = quads.size() * 4 * vertexBytes;

        byte[] vanillaBytes;
        try (ByteBufferBuilder byteBuf = new ByteBufferBuilder(totalBytes + 256)) {
            Field ptrField = ByteBufferBuilder.class.getDeclaredField("pointer");
            ptrField.setAccessible(true);
            long basePtr = ptrField.getLong(byteBuf);
            MemoryUtil.memSet(basePtr, 0xA5, totalBytes + 64);

            BufferBuilder bb = new BufferBuilder(byteBuf, PrimitiveTopology.QUADS, format);
            for (int i = 0; i < quads.size(); i++) {
                bb.putBakedQuad(pose, quads.get(i), instances.get(i));
            }
            try (MeshData mesh = bb.buildOrThrow()) {
                vanillaBytes = toBytes(mesh.vertexBuffer());
            }
        }

        MemorySegment nativeDst = arena.allocate(totalBytes, 64L);
        nativeDst.fill((byte) 0xA5);

        int flags = (Runtime.HAS_Math_fma ? BatchLayouts.ANVIL_BATCH_FLAG_USE_FMA : 0)
            | (AnvilBatchPacker.isTrustedNormals(pose) ? BatchLayouts.ANVIL_BATCH_FLAG_TRUSTED_NORMALS : 0);

        int rc = AnvilBatchPacker.packQuadsDirect(
            api,
            pose,
            formatKind,
            flags,
            BatchLayouts.ANVIL_BATCH_FAULT_NONE,
            quads,
            instances,
            nativeDst
        );
        assertEquals(AnvilLayouts.ANVIL_OK, rc);

        byte[] nativeBytes = nativeDst.toArray(ValueLayout.JAVA_BYTE);
        assertEquals(totalBytes, vanillaBytes.length);
        assertArrayEquals(vanillaBytes, nativeBytes);
    }

    private static void verifyMixedBatchAndScalarSequence(
        BatchNative api,
        Arena arena,
        PoseStack.Pose pose,
        List<BakedQuad> quads,
        List<QuadInstance> instances
    ) {
        byte[] vanillaBytes;
        try (ByteBufferBuilder byteBuf = new ByteBufferBuilder(4096)) {
            BufferBuilder bb = new BufferBuilder(byteBuf, PrimitiveTopology.QUADS, DefaultVertexFormat.BLOCK);
            bb.putBakedQuad(pose, quads.get(0), instances.get(0));
            for (int v = 0; v < 4; v++) {
                bb.addVertex(1.0f + v, 2.0f, 3.0f).setColor(0xFF112233).setUv(0.25f, 0.5f).setLight(0x00F000F0);
            }
            bb.putBakedQuad(pose, quads.get(1), instances.get(1));
            try (MeshData mesh = bb.buildOrThrow()) {
                vanillaBytes = toBytes(mesh.vertexBuffer());
            }
        }

        byte[] mixedBytes;
        try (ByteBufferBuilder byteBuf = new ByteBufferBuilder(4096)) {
            BufferBuilder bb = new BufferBuilder(byteBuf, PrimitiveTopology.QUADS, DefaultVertexFormat.BLOCK);
            MemorySegment seg0 = arena.allocate(BatchLayouts.BLOCK_QUAD_BYTES, 64L);
            int flags = AnvilBatchPacker.defaultFlags(pose);
            assertEquals(
                AnvilLayouts.ANVIL_OK,
                AnvilBatchPacker.packQuadsDirect(
                    api,
                    pose,
                    BatchLayouts.ANVIL_BATCH_FMT_BLOCK_28B,
                    flags,
                    BatchLayouts.ANVIL_BATCH_FAULT_NONE,
                    List.of(quads.get(0)),
                    List.of(instances.get(0)),
                    seg0
                )
            );
            long dst0 = byteBuf.reserve(BatchLayouts.BLOCK_QUAD_BYTES);
            MemorySegment.copy(seg0, 0L, MemorySegment.ofAddress(dst0).reinterpret(BatchLayouts.BLOCK_QUAD_BYTES), 0L, BatchLayouts.BLOCK_QUAD_BYTES);
            setBufferBuilderVertexCount(bb, 4, dst0 + 3L * 28L);

            for (int v = 0; v < 4; v++) {
                bb.addVertex(1.0f + v, 2.0f, 3.0f).setColor(0xFF112233).setUv(0.25f, 0.5f).setLight(0x00F000F0);
            }

            MemorySegment seg1 = arena.allocate(BatchLayouts.BLOCK_QUAD_BYTES, 64L);
            assertEquals(
                AnvilLayouts.ANVIL_OK,
                AnvilBatchPacker.packQuadsDirect(
                    api,
                    pose,
                    BatchLayouts.ANVIL_BATCH_FMT_BLOCK_28B,
                    flags,
                    BatchLayouts.ANVIL_BATCH_FAULT_NONE,
                    List.of(quads.get(1)),
                    List.of(instances.get(1)),
                    seg1
                )
            );
            long dst1 = byteBuf.reserve(BatchLayouts.BLOCK_QUAD_BYTES);
            MemorySegment.copy(seg1, 0L, MemorySegment.ofAddress(dst1).reinterpret(BatchLayouts.BLOCK_QUAD_BYTES), 0L, BatchLayouts.BLOCK_QUAD_BYTES);
            setBufferBuilderVertexCount(bb, 12, dst1 + 3L * 28L);

            try (MeshData mesh = bb.buildOrThrow()) {
                mixedBytes = toBytes(mesh.vertexBuffer());
            }
        }
        assertArrayEquals(vanillaBytes, mixedBytes);
    }

    private static void setBufferBuilderVertexCount(BufferBuilder bb, int totalVerts, long lastPtr) {
        try {
            Field vField = BufferBuilder.class.getDeclaredField("vertices");
            vField.setAccessible(true);
            vField.setInt(bb, totalVerts);
            Field pField = BufferBuilder.class.getDeclaredField("vertexPointer");
            pField.setAccessible(true);
            pField.setLong(bb, lastPtr);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    private static void verifyQuadFaultControl(
        BatchNative api,
        Arena arena,
        PoseStack.Pose pose,
        List<BakedQuad> quads,
        List<QuadInstance> instances
    ) {
        int totalBytes = quads.size() * BatchLayouts.ENTITY_QUAD_BYTES;
        MemorySegment cleanSeg = arena.allocate(totalBytes, 64L);
        MemorySegment faultSeg = arena.allocate(totalBytes, 64L);
        cleanSeg.fill((byte) 0x5A);
        faultSeg.fill((byte) 0x5A);

        int flags = AnvilBatchPacker.defaultFlags(pose);
        assertEquals(
            AnvilLayouts.ANVIL_OK,
            AnvilBatchPacker.packQuadsDirect(api, pose, BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B, flags, BatchLayouts.ANVIL_BATCH_FAULT_NONE, quads, instances, cleanSeg)
        );
        assertEquals(
            AnvilLayouts.ANVIL_OK,
            AnvilBatchPacker.packQuadsDirect(api, pose, BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B, flags, BatchLayouts.ANVIL_BATCH_FAULT_FLIP_Y_AND_SWAP_RB, quads, instances, faultSeg)
        );
        assertFalse(Arrays.equals(cleanSeg.toArray(ValueLayout.JAVA_BYTE), faultSeg.toArray(ValueLayout.JAVA_BYTE)));
        float cleanY = cleanSeg.get(ValueLayout.JAVA_FLOAT, 4L);
        float faultY = faultSeg.get(ValueLayout.JAVA_FLOAT, 4L);
        assertEquals(-cleanY, faultY);
    }

    private static List<PoseStack> buildDiversePoses() {
        List<PoseStack> list = new ArrayList<>();

        PoseStack identity = new PoseStack();
        list.add(identity);

        PoseStack translated = new PoseStack();
        translated.translate(12.375f, -4.125f, 99.5f);
        list.add(translated);

        PoseStack uniformNeg = new PoseStack();
        uniformNeg.translate(-3.5f, 7.25f, 1.125f);
        uniformNeg.last().rotateDegrees(Axis.YP, 37.5f);
        uniformNeg.scale(-2.0f, 2.0f, 2.0f);
        list.add(uniformNeg);

        PoseStack nonUniformShear = new PoseStack();
        nonUniformShear.translate(0.75f, -1.5f, 2.25f);
        nonUniformShear.last().rotateDegrees(Axis.XP, -23.0f);
        nonUniformShear.scale(0.35f, 2.75f, -1.15f);
        Matrix4f shear = new Matrix4f()
            .m01(0.45f)
            .m12(-0.30f)
            .m20(0.25f);
        nonUniformShear.mulPose(shear);
        list.add(nonUniformShear);

        PoseStack degenerateZero = new PoseStack();
        degenerateZero.scale(0.0f, 0.0f, 0.0f);
        list.add(degenerateZero);

        return list;
    }

    private static List<BakedQuad> buildDiverseQuads(SplittableRandom rng, int count) {
        Direction[] dirs = Direction.values();
        List<BakedQuad> quads = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Vector3f p0 = new Vector3f((float) rng.nextDouble(-2.0, 2.0), (float) rng.nextDouble(-2.0, 2.0), (float) rng.nextDouble(-2.0, 2.0));
            Vector3f p1 = new Vector3f((float) rng.nextDouble(-2.0, 2.0), (float) rng.nextDouble(-2.0, 2.0), (float) rng.nextDouble(-2.0, 2.0));
            Vector3f p2 = new Vector3f((float) rng.nextDouble(-2.0, 2.0), (float) rng.nextDouble(-2.0, 2.0), (float) rng.nextDouble(-2.0, 2.0));
            Vector3f p3 = new Vector3f((float) rng.nextDouble(-2.0, 2.0), (float) rng.nextDouble(-2.0, 2.0), (float) rng.nextDouble(-2.0, 2.0));
            long uv0 = UVPair.pack((float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0));
            long uv1 = UVPair.pack((float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0));
            long uv2 = UVPair.pack((float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0));
            long uv3 = UVPair.pack((float) rng.nextDouble(0.0, 1.0), (float) rng.nextDouble(0.0, 1.0));
            Direction dir = dirs[i % dirs.length];
            int emission = i % 16;
            BakedQuad.MaterialInfo mat = new BakedQuad.MaterialInfo(null, null, null, null, null, (i % 3) - 1, null, emission);
            quads.add(new BakedQuad(p0, p1, p2, p3, uv0, uv1, uv2, uv3, dir, mat));
        }
        return quads;
    }

    private static List<QuadInstance> buildDiverseQuadInstances(SplittableRandom rng, int count) {
        short[] sampleBrightness = {(short) 255, (short) 180, (short) 64, (short) 0, (short) -25, (short) 310, (short) 1};
        List<QuadInstance> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            QuadInstance qi = new QuadInstance();
            for (int v = 0; v < 4; v++) {
                qi.setBrightness(v, sampleBrightness[(i + v) % sampleBrightness.length]);
                int blk = rng.nextInt(16);
                int sky = rng.nextInt(16);
                qi.setLightCoords(v, (blk << 4) | (sky << 20));
            }
            qi.setOverlayCoords((rng.nextInt(16) << 16) | rng.nextInt(16));
            int a = (i % 5 == 0) ? 0x80 : 0xFF;
            int r = 16 + rng.nextInt(240);
            int g = 16 + rng.nextInt(240);
            int b = (r ^ 0x7F) & 0xFF;
            qi.setColor((a << 24) | (r << 16) | (g << 8) | b);
            list.add(qi);
        }
        return list;
    }

    private static byte[] toBytes(ByteBuffer buf) {
        ByteBuffer dup = buf.duplicate();
        byte[] out = new byte[dup.remaining()];
        dup.get(out);
        return out;
    }

    @Test
    void bakedQuadTemplateCacheAndModelPartCubeAvx2BatchMatchVanillaAtZeroByteDiff(@TempDir Path tempDir) throws Exception {
        try (java.io.InputStream manifestIn = BatchFfmParityTest.class.getClassLoader()
            .getResourceAsStream("META-INF/anvil-client-mixins/batch.txt")) {
            assertNotNull(manifestIn);
            String manifest = new String(manifestIn.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(manifest.contains("BakedQuadMixin"));
        }

        NativeLoadResult loaded = NativeLoader.load(tempDir, BatchFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        BatchNative api = BatchNative.bind(loaded.lookup());
        SpatialV2Native simdCtl = SpatialV2Native.bind(loaded.lookup());

        SplittableRandom rng = new SplittableRandom(0xBA7C4_2640L);
        List<BakedQuad> quads = buildDiverseQuads(rng, 19);
        List<QuadInstance> instances = buildDiverseQuadInstances(rng, 19);
        List<long[]> templates = new ArrayList<>(quads.size());
        for (BakedQuad q : quads) {
            long[] tmpl = AnvilBatchPacker.buildQuadTemplate(q);
            assertNotNull(tmpl);
            assertEquals(11, tmpl.length);
            templates.add(tmpl);
        }

        net.minecraft.client.model.geom.ModelPart.Cube normalCube = new net.minecraft.client.model.geom.ModelPart.Cube(
            4, 8, -3.5F, -2.0F, -1.25F, 7.0F, 5.0F, 4.0F, 0.25F, 0.5F, 0.125F, false, 64.0F, 32.0F,
            java.util.EnumSet.allOf(Direction.class)
        );
        net.minecraft.client.model.geom.ModelPart.Cube mirroredCube = new net.minecraft.client.model.geom.ModelPart.Cube(
            12, 6, -4.0F, 0.0F, -2.0F, 8.0F, 12.0F, 4.0F, 0.0F, 0.0F, 0.0F, true, 64.0F, 64.0F,
            java.util.EnumSet.of(Direction.NORTH, Direction.EAST, Direction.WEST, Direction.UP)
        );

        long[] normalCubeTmpl = AnvilBatchPacker.buildModelCubeTemplate(normalCube.polygons);
        long[] mirroredCubeTmpl = AnvilBatchPacker.buildModelCubeTemplate(mirroredCube.polygons);
        assertNotNull(normalCubeTmpl);
        assertEquals(normalCube.polygons.length * 11, normalCubeTmpl.length);
        assertNotNull(mirroredCubeTmpl);
        assertEquals(mirroredCube.polygons.length * 11, mirroredCubeTmpl.length);

        net.minecraft.client.model.geom.ModelPart.Vertex[] customVerts = normalCube.polygons[0].vertices();
        net.minecraft.client.model.geom.ModelPart.Polygon nonCardinalPoly =
            new net.minecraft.client.model.geom.ModelPart.Polygon(customVerts, new Vector3f(0.70710677F, 0.70710677F, 0.0F));
        org.junit.jupiter.api.Assertions.assertNull(
            AnvilBatchPacker.buildModelCubeTemplate(new net.minecraft.client.model.geom.ModelPart.Polygon[] { nonCardinalPoly })
        );

        List<PoseStack> poses = buildDiversePoses();
        int[] simdModes = simdCtl.hardwareSimdLevel() == 1 ? new int[] {0, 1, 2} : new int[] {0, 1};
        Field ptrField = ByteBufferBuilder.class.getDeclaredField("pointer");
        ptrField.setAccessible(true);

        try (Arena arena = Arena.ofConfined()) {
            try {
                for (int simdMode : simdModes) {
                    assertEquals(AnvilLayouts.ANVIL_OK, simdCtl.setSimdOverrideRaw(simdMode));
                    for (PoseStack stack : poses) {
                        PoseStack.Pose pose = stack.last();
                        int flags = (Runtime.HAS_Math_fma ? BatchLayouts.ANVIL_BATCH_FLAG_USE_FMA : 0)
                            | (AnvilBatchPacker.isTrustedNormals(pose) ? BatchLayouts.ANVIL_BATCH_FLAG_TRUSTED_NORMALS : 0);

                        int entityTotal = quads.size() * BatchLayouts.ENTITY_QUAD_BYTES;
                        MemorySegment uncachedSeg = arena.allocate(entityTotal, 64L);
                        MemorySegment cachedSeg = arena.allocate(entityTotal, 64L);
                        uncachedSeg.fill((byte) 0xA5);
                        cachedSeg.fill((byte) 0xA5);

                        assertEquals(AnvilLayouts.ANVIL_OK, AnvilBatchPacker.packQuadsDirect(
                            api, pose, BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B, flags, BatchLayouts.ANVIL_BATCH_FAULT_NONE,
                            quads, instances, uncachedSeg
                        ));
                        assertEquals(AnvilLayouts.ANVIL_OK, AnvilBatchPacker.packQuadTemplatesDirect(
                            api, pose, BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B, flags, BatchLayouts.ANVIL_BATCH_FAULT_NONE,
                            templates, instances, cachedSeg
                        ));
                        assertArrayEquals(
                            uncachedSeg.toArray(ValueLayout.JAVA_BYTE),
                            cachedSeg.toArray(ValueLayout.JAVA_BYTE)
                        );

                        for (net.minecraft.client.model.geom.ModelPart.Cube cube : List.of(normalCube, mirroredCube)) {
                            long[] cubeTmpl = cube == normalCube ? normalCubeTmpl : mirroredCubeTmpl;
                            int polyCount = cube.polygons.length;
                            int light = 0x00D00090;
                            int overlay = 0x000A0003;
                            int color = 0xCC4488EE;

                            for (int fmtKind : new int[] {
                                BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B,
                                BatchLayouts.ANVIL_BATCH_FMT_BLOCK_28B
                            }) {
                                VertexFormat vfmt = fmtKind == BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B
                                    ? DefaultVertexFormat.ENTITY
                                    : DefaultVertexFormat.BLOCK;
                                int cubeBytes = polyCount * 4 * vfmt.getVertexSize();

                                byte[] vanillaCubeBytes;
                                try (ByteBufferBuilder bbb = new ByteBufferBuilder(cubeBytes + 256)) {
                                    long basePtr = ptrField.getLong(bbb);
                                    MemoryUtil.memSet(basePtr, 0xA5, cubeBytes + 64);
                                    BufferBuilder bb = new BufferBuilder(bbb, PrimitiveTopology.QUADS, vfmt);
                                    cube.compile(pose, bb, light, overlay, color);
                                    try (MeshData md = bb.buildOrThrow()) {
                                        vanillaCubeBytes = toBytes(md.vertexBuffer());
                                    }
                                }

                                MemorySegment nativeCubeDst = arena.allocate(cubeBytes, 64L);
                                nativeCubeDst.fill((byte) 0xA5);
                                assertEquals(AnvilLayouts.ANVIL_OK, AnvilBatchPacker.packModelCubeDirect(
                                    api,
                                    pose,
                                    fmtKind,
                                    flags,
                                    BatchLayouts.ANVIL_BATCH_FAULT_NONE,
                                    cubeTmpl,
                                    polyCount,
                                    light,
                                    overlay,
                                    color,
                                    nativeCubeDst
                                ));
                                assertArrayEquals(
                                    vanillaCubeBytes,
                                    nativeCubeDst.toArray(ValueLayout.JAVA_BYTE)
                                );
                            }
                        }
                    }
                }
            } finally {
                simdCtl.setSimdOverrideRaw(0);
            }
        }
    }
}
