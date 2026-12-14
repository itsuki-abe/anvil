package dev.itsuki.anvil.client.batch;

import com.mojang.blaze3d.platform.Transparency;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import dev.itsuki.anvil.mixin.client.batch.PoseAccessor;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Runtime;
import org.joml.Vector3fc;

public final class AnvilBatchPacker {
    private static final boolean IS_LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    private static final int RUNTIME_FMA_FLAG = Runtime.HAS_Math_fma ? BatchLayouts.ANVIL_BATCH_FLAG_USE_FMA : 0;
    private static final int INITIAL_QUAD_CAPACITY = 256;
    private static final Direction[] BLOCK_DIRECTIONS = Direction.values();
    private static final Field TRUSTED_NORMALS_FIELD = resolveTrustedNormalsField();

    private static final CopyOnWriteArrayList<Scratch> ALL_SCRATCHES = new CopyOnWriteArrayList<>();
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(() -> {
        Scratch s = new Scratch(true);
        ALL_SCRATCHES.add(s);
        return s;
    });
    private static Scratch primaryThreadScratch;
    private static volatile int faultMode = BatchLayouts.ANVIL_BATCH_FAULT_NONE;

    private AnvilBatchPacker() {}

    public static boolean isBatchImmediateActive() {
        return IS_LITTLE_ENDIAN && ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.BATCH_IMMEDIATE);
    }

    public static int currentFaultMode() {
        return faultMode;
    }

    public static void setFaultMode(int mode) {
        if (mode < BatchLayouts.ANVIL_BATCH_FAULT_NONE || mode > BatchLayouts.ANVIL_BATCH_FAULT_INVERT_TRANSPARENCY) {
            throw new IllegalArgumentException("Invalid batch fault mode: " + mode);
        }
        faultMode = mode;
    }

    public static void resetStats() {
        for (Scratch s : ALL_SCRATCHES) {
            s.resetCounters();
        }
    }

    public static BatchStatsSnapshot snapshotStats() {
        long q = 0L;
        long v = 0L;
        long p = 0L;
        long simd = 0L;
        for (Scratch s : ALL_SCRATCHES) {
            q += s.quadsPacked.get();
            v += s.verticesEmitted.get();
            p += s.pixelsProcessed.get();
            simd += s.simdVectorsEvaluated.get();
        }
        return new BatchStatsSnapshot(q, v, p, simd);
    }

    public static boolean isTrustedNormals(PoseStack.Pose pose) {
        if (((Object) pose) instanceof PoseAccessor accessor) {
            return accessor.anvilGetTrustedNormals();
        }
        try {
            return TRUSTED_NORMALS_FIELD.getBoolean(pose);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Unable to read PoseStack.Pose.trustedNormals", e);
        }
    }

    public static int defaultFlags(PoseStack.Pose pose) {
        int flags = RUNTIME_FMA_FLAG;
        if (isTrustedNormals(pose)) {
            flags |= BatchLayouts.ANVIL_BATCH_FLAG_TRUSTED_NORMALS;
        }
        return flags;
    }

    public static void writePoseHeader(
        MemorySegment poseHdrSeg,
        PoseStack.Pose pose,
        int formatKind,
        int flags,
        int fault
    ) {
        Matrix4f m = pose.pose();
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 0L, m.m00());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 4L, m.m01());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 8L, m.m02());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 12L, m.m03());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 16L, m.m10());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 20L, m.m11());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 24L, m.m12());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 28L, m.m13());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 32L, m.m20());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 36L, m.m21());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 40L, m.m22());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 44L, m.m23());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 48L, m.m30());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 52L, m.m31());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 56L, m.m32());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 60L, m.m33());

        Matrix3f n = pose.normal();
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 64L, n.m00());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 68L, n.m01());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 72L, n.m02());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 76L, n.m10());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 80L, n.m11());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 84L, n.m12());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 88L, n.m20());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 92L, n.m21());
        poseHdrSeg.set(ValueLayout.JAVA_FLOAT, 96L, n.m22());

        poseHdrSeg.set(ValueLayout.JAVA_INT, 100L, m.properties());
        poseHdrSeg.set(ValueLayout.JAVA_INT, 104L, formatKind);
        poseHdrSeg.set(ValueLayout.JAVA_INT, 108L, flags);
        poseHdrSeg.set(ValueLayout.JAVA_INT, 112L, fault);
        poseHdrSeg.set(ValueLayout.JAVA_INT, 116L, 0);
    }

    private static void writePoseHeaderBuf(
        ByteBuffer buf,
        PoseStack.Pose pose,
        int formatKind,
        int flags,
        int fault
    ) {
        Matrix4f m = pose.pose();
        buf.putFloat(0, m.m00());
        buf.putFloat(4, m.m01());
        buf.putFloat(8, m.m02());
        buf.putFloat(12, m.m03());
        buf.putFloat(16, m.m10());
        buf.putFloat(20, m.m11());
        buf.putFloat(24, m.m12());
        buf.putFloat(28, m.m13());
        buf.putFloat(32, m.m20());
        buf.putFloat(36, m.m21());
        buf.putFloat(40, m.m22());
        buf.putFloat(44, m.m23());
        buf.putFloat(48, m.m30());
        buf.putFloat(52, m.m31());
        buf.putFloat(56, m.m32());
        buf.putFloat(60, m.m33());

        if (formatKind == BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B) {
            Matrix3f n = pose.normal();
            buf.putFloat(64, n.m00());
            buf.putFloat(68, n.m01());
            buf.putFloat(72, n.m02());
            buf.putFloat(76, n.m10());
            buf.putFloat(80, n.m11());
            buf.putFloat(84, n.m12());
            buf.putFloat(88, n.m20());
            buf.putFloat(92, n.m21());
            buf.putFloat(96, n.m22());
        }

        buf.putInt(100, m.properties());
        buf.putInt(104, formatKind);
        buf.putInt(108, flags);
        buf.putInt(112, fault);
        buf.putInt(116, 0);
    }

    public static void stageQuad(
        MemorySegment quadsSeg,
        int index,
        BakedQuad quad,
        QuadInstance quadInstance
    ) {
        stageQuadExplicit(
            quadsSeg,
            index,
            quad,
            quadInstance.getLightCoords(0),
            quadInstance.getLightCoords(1),
            quadInstance.getLightCoords(2),
            quadInstance.getLightCoords(3),
            quadInstance.getBrightness(0),
            quadInstance.getBrightness(1),
            quadInstance.getBrightness(2),
            quadInstance.getBrightness(3),
            quadInstance.getColor(),
            quadInstance.overlayCoords()
        );
    }

    public static void stageQuadExplicit(
        MemorySegment quadsSeg,
        int index,
        BakedQuad quad,
        int light0,
        int light1,
        int light2,
        int light3,
        short b0,
        short b1,
        short b2,
        short b3,
        int colorArgb,
        int overlayCoords
    ) {
        long base = (long) index * 128L;
        Vector3fc p0 = quad.position0();
        Vector3fc p1 = quad.position1();
        Vector3fc p2 = quad.position2();
        Vector3fc p3 = quad.position3();

        quadsSeg.set(ValueLayout.JAVA_FLOAT, base, p0.x());
        quadsSeg.set(ValueLayout.JAVA_FLOAT, base + 4L, p0.y());
        quadsSeg.set(ValueLayout.JAVA_FLOAT, base + 8L, p0.z());
        quadsSeg.set(ValueLayout.JAVA_FLOAT, base + 12L, p1.x());
        quadsSeg.set(ValueLayout.JAVA_FLOAT, base + 16L, p1.y());
        quadsSeg.set(ValueLayout.JAVA_FLOAT, base + 20L, p1.z());
        quadsSeg.set(ValueLayout.JAVA_FLOAT, base + 24L, p2.x());
        quadsSeg.set(ValueLayout.JAVA_FLOAT, base + 28L, p2.y());
        quadsSeg.set(ValueLayout.JAVA_FLOAT, base + 32L, p2.z());
        quadsSeg.set(ValueLayout.JAVA_FLOAT, base + 36L, p3.x());
        quadsSeg.set(ValueLayout.JAVA_FLOAT, base + 40L, p3.y());
        quadsSeg.set(ValueLayout.JAVA_FLOAT, base + 44L, p3.z());

        quadsSeg.set(ValueLayout.JAVA_LONG, base + 48L, quad.packedUV0());
        quadsSeg.set(ValueLayout.JAVA_LONG, base + 56L, quad.packedUV1());
        quadsSeg.set(ValueLayout.JAVA_LONG, base + 64L, quad.packedUV2());
        quadsSeg.set(ValueLayout.JAVA_LONG, base + 72L, quad.packedUV3());

        quadsSeg.set(ValueLayout.JAVA_INT, base + 80L, light0);
        quadsSeg.set(ValueLayout.JAVA_INT, base + 84L, light1);
        quadsSeg.set(ValueLayout.JAVA_INT, base + 88L, light2);
        quadsSeg.set(ValueLayout.JAVA_INT, base + 92L, light3);

        quadsSeg.set(ValueLayout.JAVA_INT, base + 96L, (int) b0);
        quadsSeg.set(ValueLayout.JAVA_INT, base + 100L, (int) b1);
        quadsSeg.set(ValueLayout.JAVA_INT, base + 104L, (int) b2);
        quadsSeg.set(ValueLayout.JAVA_INT, base + 108L, (int) b3);

        quadsSeg.set(ValueLayout.JAVA_INT, base + 112L, colorArgb);
        quadsSeg.set(ValueLayout.JAVA_INT, base + 116L, overlayCoords);
        quadsSeg.set(ValueLayout.JAVA_INT, base + 120L, quad.materialInfo().lightEmission());
        quadsSeg.set(ValueLayout.JAVA_INT, base + 124L, quad.direction().ordinal());
    }

    private static void stageQuadBuf(
        ByteBuffer buf,
        int index,
        BakedQuad quad,
        int light0,
        int light1,
        int light2,
        int light3,
        short b0,
        short b1,
        short b2,
        short b3,
        int colorArgb,
        int overlayCoords
    ) {
        int base = index << 7;
        Vector3fc p0 = quad.position0();
        Vector3fc p1 = quad.position1();
        Vector3fc p2 = quad.position2();
        Vector3fc p3 = quad.position3();

        buf.putFloat(base, p0.x());
        buf.putFloat(base + 4, p0.y());
        buf.putFloat(base + 8, p0.z());
        buf.putFloat(base + 12, p1.x());
        buf.putFloat(base + 16, p1.y());
        buf.putFloat(base + 20, p1.z());
        buf.putFloat(base + 24, p2.x());
        buf.putFloat(base + 28, p2.y());
        buf.putFloat(base + 32, p2.z());
        buf.putFloat(base + 36, p3.x());
        buf.putFloat(base + 40, p3.y());
        buf.putFloat(base + 44, p3.z());

        buf.putLong(base + 48, quad.packedUV0());
        buf.putLong(base + 56, quad.packedUV1());
        buf.putLong(base + 64, quad.packedUV2());
        buf.putLong(base + 72, quad.packedUV3());

        buf.putInt(base + 80, light0);
        buf.putInt(base + 84, light1);
        buf.putInt(base + 88, light2);
        buf.putInt(base + 92, light3);

        buf.putInt(base + 96, (int) b0);
        buf.putInt(base + 100, (int) b1);
        buf.putInt(base + 104, (int) b2);
        buf.putInt(base + 108, (int) b3);

        buf.putInt(base + 112, colorArgb);
        buf.putInt(base + 116, overlayCoords);
        buf.putInt(base + 120, quad.materialInfo().lightEmission());
        buf.putInt(base + 124, quad.direction().ordinal());
    }

    public static int packQuadsDirect(
        BatchNative api,
        PoseStack.Pose pose,
        int formatKind,
        int flags,
        int fault,
        List<BakedQuad> quads,
        List<QuadInstance> quadInstances,
        MemorySegment dstSeg
    ) {
        if (quads.size() != quadInstances.size()) {
            throw new IllegalArgumentException("quads and quadInstances size mismatch");
        }
        int count = quads.size();
        Scratch scratch = acquireScratch();
        try {
            writePoseHeaderBuf(scratch.poseHdrBuf, pose, formatKind, flags, fault);
            ByteBuffer stagedBuf = scratch.ensureQuadCapacity(Math.max(1, count));
            for (int i = 0; i < count; i++) {
                QuadInstance qi = quadInstances.get(i);
                stageQuadBuf(
                    stagedBuf,
                    i,
                    quads.get(i),
                    qi.getLightCoords(0),
                    qi.getLightCoords(1),
                    qi.getLightCoords(2),
                    qi.getLightCoords(3),
                    qi.getBrightness(0),
                    qi.getBrightness(1),
                    qi.getBrightness(2),
                    qi.getBrightness(3),
                    qi.getColor(),
                    qi.overlayCoords()
                );
            }
            int rc = api.packBakedQuadsRaw(
                scratch.poseHdrSeg,
                scratch.quadsSeg,
                count,
                dstSeg,
                (int) Math.min(Integer.MAX_VALUE, dstSeg.byteSize()),
                scratch.statsSeg
            );
            if (rc == AnvilLayouts.ANVIL_OK) {
                scratch.recordStatsFromBuf();
            }
            return rc;
        } finally {
            releaseScratch(scratch);
        }
    }

    public static boolean tryPackSingleQuad(
        AnvilBatchBufferBuilder bb,
        int formatKind,
        PoseStack.Pose pose,
        BakedQuad quad,
        QuadInstance quadInstance
    ) {
        if (!BatchNative.isRuntimeAvailable()) {
            return false;
        }
        int quadBytes = formatKind == BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B
            ? BatchLayouts.ENTITY_QUAD_BYTES
            : BatchLayouts.BLOCK_QUAD_BYTES;
        Scratch scratch = acquireScratch();
        try {
            writePoseHeaderBuf(scratch.poseHdrBuf, pose, formatKind, defaultFlags(pose), faultMode);
            stageQuadBuf(
                scratch.quadsBuf,
                0,
                quad,
                quadInstance.getLightCoords(0),
                quadInstance.getLightCoords(1),
                quadInstance.getLightCoords(2),
                quadInstance.getLightCoords(3),
                quadInstance.getBrightness(0),
                quadInstance.getBrightness(1),
                quadInstance.getBrightness(2),
                quadInstance.getBrightness(3),
                quadInstance.getColor(),
                quadInstance.overlayCoords()
            );
            long dstAddr = bb.anvil$reserveBatchQuads(1);
            if (dstAddr == 0L) {
                return false;
            }
            int rc = BatchNative.runtimePackBakedQuadsAddr(
                scratch.poseHdrAddr,
                scratch.quadsAddr,
                1,
                dstAddr,
                quadBytes,
                scratch.statsAddr
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new IllegalStateException("anvil_batch_pack_baked_quads failed after reserve: rc=" + rc);
            }
            scratch.recordStatsFromBuf();
            return true;
        } finally {
            releaseScratch(scratch);
        }
    }

    public static boolean tryPackItemQuadRun(
        AnvilBatchBufferBuilder bb,
        int formatKind,
        PoseStack.Pose pose,
        List<BakedQuad> quads,
        int startIdx,
        int endIdx,
        QuadInstance quadInstance,
        int[] tintLayers,
        boolean hasFixedColor,
        int fixedColor
    ) {
        int runCount = endIdx - startIdx;
        if (runCount <= 0) {
            return true;
        }
        if (!BatchNative.isRuntimeAvailable()) {
            return false;
        }
        int quadBytes = formatKind == BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B
            ? BatchLayouts.ENTITY_QUAD_BYTES
            : BatchLayouts.BLOCK_QUAD_BYTES;
        long totalBytesLong = (long) runCount * (long) quadBytes;
        if (totalBytesLong > Integer.MAX_VALUE) {
            return false;
        }
        int totalBytes = (int) totalBytesLong;

        Scratch scratch = acquireScratch();
        try {
            writePoseHeaderBuf(scratch.poseHdrBuf, pose, formatKind, defaultFlags(pose), faultMode);
            ByteBuffer stagedBuf = scratch.ensureQuadCapacity(runCount);

            int l0 = quadInstance.getLightCoords(0);
            int l1 = quadInstance.getLightCoords(1);
            int l2 = quadInstance.getLightCoords(2);
            int l3 = quadInstance.getLightCoords(3);
            short b0 = quadInstance.getBrightness(0);
            short b1 = quadInstance.getBrightness(1);
            short b2 = quadInstance.getBrightness(2);
            short b3 = quadInstance.getBrightness(3);
            int overlay = quadInstance.overlayCoords();
            int lastColor = fixedColor;

            for (int i = 0; i < runCount; i++) {
                BakedQuad quad = quads.get(startIdx + i);
                int color;
                if (hasFixedColor) {
                    color = fixedColor;
                } else {
                    BakedQuad.MaterialInfo mat = quad.materialInfo();
                    if (mat.isTinted()) {
                        int tintIdx = mat.tintIndex();
                        color = (tintIdx >= 0 && tintIdx < tintLayers.length) ? tintLayers[tintIdx] : -1;
                    } else {
                        color = -1;
                    }
                    lastColor = color;
                }
                stageQuadBuf(stagedBuf, i, quad, l0, l1, l2, l3, b0, b1, b2, b3, color, overlay);
            }

            long dstAddr = bb.anvil$reserveBatchQuads(runCount);
            if (dstAddr == 0L) {
                return false;
            }
            quadInstance.setColor(lastColor);
            int rc = BatchNative.runtimePackBakedQuadsAddr(
                scratch.poseHdrAddr,
                scratch.quadsAddr,
                runCount,
                dstAddr,
                totalBytes,
                scratch.statsAddr
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new IllegalStateException("anvil_batch_pack_baked_quads run failed after reserve: rc=" + rc);
            }
            scratch.recordStatsFromBuf();
            return true;
        } finally {
            releaseScratch(scratch);
        }
    }

    public static boolean tryPackBlockModelSubmit(
        AnvilBatchBufferBuilder bb,
        int formatKind,
        PoseStack.Pose pose,
        List<BlockStateModelPart> modelParts,
        QuadInstance quadInstance,
        int tintColor,
        int[] tintLayers
    ) {
        if (!BatchNative.isRuntimeAvailable()) {
            return false;
        }
        int totalQuads = 0;
        for (int p = 0, pLen = modelParts.size(); p < pLen; p++) {
            BlockStateModelPart part = modelParts.get(p);
            for (Direction dir : BLOCK_DIRECTIONS) {
                totalQuads += part.getQuads(dir).size();
            }
            totalQuads += part.getQuads(null).size();
        }
        if (totalQuads == 0) {
            return true;
        }
        int quadBytes = formatKind == BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B
            ? BatchLayouts.ENTITY_QUAD_BYTES
            : BatchLayouts.BLOCK_QUAD_BYTES;
        long totalBytesLong = (long) totalQuads * (long) quadBytes;
        if (totalBytesLong > Integer.MAX_VALUE) {
            return false;
        }
        int totalBytes = (int) totalBytesLong;

        Scratch scratch = acquireScratch();
        try {
            writePoseHeaderBuf(scratch.poseHdrBuf, pose, formatKind, defaultFlags(pose), faultMode);
            ByteBuffer stagedBuf = scratch.ensureQuadCapacity(totalQuads);

            int l0 = quadInstance.getLightCoords(0);
            int l1 = quadInstance.getLightCoords(1);
            int l2 = quadInstance.getLightCoords(2);
            int l3 = quadInstance.getLightCoords(3);
            short b0 = quadInstance.getBrightness(0);
            short b1 = quadInstance.getBrightness(1);
            short b2 = quadInstance.getBrightness(2);
            short b3 = quadInstance.getBrightness(3);
            int overlay = quadInstance.overlayCoords();

            int cursor = 0;
            int lastColor = tintColor;
            for (int p = 0, pLen = modelParts.size(); p < pLen; p++) {
                BlockStateModelPart part = modelParts.get(p);
                for (Direction dir : BLOCK_DIRECTIONS) {
                    List<BakedQuad> dirQuads = part.getQuads(dir);
                    for (int q = 0, qLen = dirQuads.size(); q < qLen; q++) {
                        BakedQuad quad = dirQuads.get(q);
                        lastColor = resolveBlockQuadColor(quad, tintColor, tintLayers);
                        stageQuadBuf(stagedBuf, cursor++, quad, l0, l1, l2, l3, b0, b1, b2, b3, lastColor, overlay);
                    }
                }
                List<BakedQuad> unculled = part.getQuads(null);
                for (int q = 0, qLen = unculled.size(); q < qLen; q++) {
                    BakedQuad quad = unculled.get(q);
                    lastColor = resolveBlockQuadColor(quad, tintColor, tintLayers);
                    stageQuadBuf(stagedBuf, cursor++, quad, l0, l1, l2, l3, b0, b1, b2, b3, lastColor, overlay);
                }
            }

            long dstAddr = bb.anvil$reserveBatchQuads(cursor);
            if (dstAddr == 0L) {
                return false;
            }
            quadInstance.setColor(lastColor);
            int rc = BatchNative.runtimePackBakedQuadsAddr(
                scratch.poseHdrAddr,
                scratch.quadsAddr,
                cursor,
                dstAddr,
                totalBytes,
                scratch.statsAddr
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new IllegalStateException("anvil_batch_pack_baked_quads block submit failed: rc=" + rc);
            }
            scratch.recordStatsFromBuf();
            return true;
        } finally {
            releaseScratch(scratch);
        }
    }

    public static Transparency computeTransparencyRuntime(
        long pixelsPtr,
        int imgWidth,
        int imgHeight,
        int x0,
        int y0,
        int x1,
        int y1
    ) {
        if (!BatchNative.isRuntimeAvailable()) {
            return null;
        }
        int fault = faultMode;
        if (x0 >= x1 || y0 >= y1) {
            if (fault == BatchLayouts.ANVIL_BATCH_FAULT_INVERT_TRANSPARENCY) {
                return Transparency.TRANSPARENT_AND_TRANSLUCENT;
            }
            return Transparency.NONE;
        }
        long byteLen = (long) imgWidth * (long) imgHeight * 4L;
        Scratch scratch = acquireScratch();
        try {
            writeImageConfigBuf(scratch.imageCfgBuf, imgWidth, imgHeight, x0, y0, x1, y1, 0, fault);
            int rc = BatchNative.runtimeComputeTransparencyRgbaAddr(
                pixelsPtr,
                byteLen,
                scratch.imageCfgAddr,
                scratch.outMaskAddr,
                scratch.statsAddr
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                return null;
            }
            scratch.recordStatsFromBuf();
            int mask = scratch.outMaskBuf.getInt(0);
            boolean hasZero = (mask & BatchLayouts.ANVIL_IMAGE_ALPHA_HAS_ZERO) != 0;
            boolean hasTranslucent = (mask & BatchLayouts.ANVIL_IMAGE_ALPHA_HAS_TRANSLUCENT) != 0;
            return Transparency.of(hasZero, hasTranslucent);
        } finally {
            releaseScratch(scratch);
        }
    }

    public static Transparency computeTransparencyDirect(
        BatchNative api,
        long pixelsPtr,
        int imgWidth,
        int imgHeight,
        int x0,
        int y0,
        int x1,
        int y1,
        int fault
    ) {
        if (x0 >= x1 || y0 >= y1) {
            if (fault == BatchLayouts.ANVIL_BATCH_FAULT_INVERT_TRANSPARENCY) {
                return Transparency.TRANSPARENT_AND_TRANSLUCENT;
            }
            return Transparency.NONE;
        }
        long byteLen = (long) imgWidth * (long) imgHeight * 4L;
        Scratch scratch = acquireScratch();
        try {
            writeImageConfigBuf(scratch.imageCfgBuf, imgWidth, imgHeight, x0, y0, x1, y1, 0, fault);
            int rc = api.computeTransparencyRgbaAddr(
                pixelsPtr,
                byteLen,
                scratch.imageCfgAddr,
                scratch.outMaskAddr,
                scratch.statsAddr
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                return null;
            }
            scratch.recordStatsFromBuf();
            int mask = scratch.outMaskBuf.getInt(0);
            boolean hasZero = (mask & BatchLayouts.ANVIL_IMAGE_ALPHA_HAS_ZERO) != 0;
            boolean hasTranslucent = (mask & BatchLayouts.ANVIL_IMAGE_ALPHA_HAS_TRANSLUCENT) != 0;
            return Transparency.of(hasZero, hasTranslucent);
        } finally {
            releaseScratch(scratch);
        }
    }

    public static int[] abgrToArgbCopyRuntime(long pixelsPtr, int pixelCount) {
        if (!BatchNative.isRuntimeAvailable() || pixelCount < 0) {
            return null;
        }
        int[] out = new int[pixelCount];
        if (pixelCount == 0) {
            return out;
        }
        MemorySegment dstSeg = MemorySegment.ofArray(out);
        Scratch scratch = acquireScratch();
        try {
            int rc = BatchNative.runtimeAbgrToArgbCopyAddr(pixelsPtr, dstSeg, pixelCount, faultMode, scratch.statsAddr);
            if (rc != AnvilLayouts.ANVIL_OK) {
                return null;
            }
            scratch.recordStatsFromBuf();
            return out;
        } finally {
            releaseScratch(scratch);
        }
    }

    public static int[] abgrToArgbCopyDirect(BatchNative api, long pixelsPtr, int pixelCount, int fault) {
        if (pixelCount < 0) {
            return null;
        }
        int[] out = new int[pixelCount];
        if (pixelCount == 0) {
            return out;
        }
        MemorySegment dstSeg = MemorySegment.ofArray(out);
        Scratch scratch = acquireScratch();
        try {
            int rc = api.abgrToArgbCopyAddr(pixelsPtr, dstSeg, pixelCount, fault, scratch.statsAddr);
            if (rc != AnvilLayouts.ANVIL_OK) {
                return null;
            }
            scratch.recordStatsFromBuf();
            return out;
        } finally {
            releaseScratch(scratch);
        }
    }

    public static boolean fillRectRuntime(
        long pixelsPtr,
        int imgWidth,
        int imgHeight,
        int x0,
        int y0,
        int x1,
        int y1,
        int colorArgb
    ) {
        if (!BatchNative.isRuntimeAvailable()) {
            return false;
        }
        long byteLen = (long) imgWidth * (long) imgHeight * 4L;
        Scratch scratch = acquireScratch();
        try {
            writeImageConfigBuf(scratch.imageCfgBuf, imgWidth, imgHeight, x0, y0, x1, y1, colorArgb, faultMode);
            int rc = BatchNative.runtimeFillRectRgbaAddr(pixelsPtr, byteLen, scratch.imageCfgAddr, scratch.statsAddr);
            if (rc != AnvilLayouts.ANVIL_OK) {
                return false;
            }
            scratch.recordStatsFromBuf();
            return true;
        } finally {
            releaseScratch(scratch);
        }
    }

    public static boolean fillRectDirect(
        BatchNative api,
        long pixelsPtr,
        int imgWidth,
        int imgHeight,
        int x0,
        int y0,
        int x1,
        int y1,
        int colorArgb,
        int fault
    ) {
        long byteLen = (long) imgWidth * (long) imgHeight * 4L;
        Scratch scratch = acquireScratch();
        try {
            writeImageConfigBuf(scratch.imageCfgBuf, imgWidth, imgHeight, x0, y0, x1, y1, colorArgb, fault);
            int rc = api.fillRectRgbaAddr(pixelsPtr, byteLen, scratch.imageCfgAddr, scratch.statsAddr);
            if (rc != AnvilLayouts.ANVIL_OK) {
                return false;
            }
            scratch.recordStatsFromBuf();
            return true;
        } finally {
            releaseScratch(scratch);
        }
    }

    private static int resolveBlockQuadColor(BakedQuad quad, int tintColor, int[] tintLayers) {
        int tintIndex = quad.materialInfo().tintIndex();
        if (tintIndex != -1 && tintIndex < tintLayers.length) {
            return ARGB.multiply(tintColor, tintLayers[tintIndex]);
        }
        return tintColor;
    }

    private static void writeImageConfigBuf(
        ByteBuffer cfgBuf,
        int imgWidth,
        int imgHeight,
        int x0,
        int y0,
        int x1,
        int y1,
        int colorArgb,
        int fault
    ) {
        cfgBuf.putInt(0, imgWidth);
        cfgBuf.putInt(4, imgHeight);
        cfgBuf.putInt(8, x0);
        cfgBuf.putInt(12, y0);
        cfgBuf.putInt(16, x1);
        cfgBuf.putInt(20, y1);
        cfgBuf.putInt(24, colorArgb);
        cfgBuf.putInt(28, fault);
    }

    private static Scratch acquireScratch() {
        Thread current = Thread.currentThread();
        Scratch fast = primaryThreadScratch;
        if (fast != null && fast.ownerThread == current && !fast.busy) {
            fast.busy = true;
            return fast;
        }
        Scratch tl = SCRATCH.get();
        if (primaryThreadScratch == null && tl.ownerThread == current) {
            primaryThreadScratch = tl;
        }
        if (!tl.busy) {
            tl.busy = true;
            return tl;
        }
        Scratch temp = new Scratch(false);
        temp.busy = true;
        return temp;
    }

    private static void releaseScratch(Scratch scratch) {
        scratch.busy = false;
        if (!scratch.registered) {
            Scratch owner = SCRATCH.get();
            owner.mergeCountersFrom(scratch);
        }
    }

    private static Field resolveTrustedNormalsField() {
        try {
            Field f = PoseStack.Pose.class.getDeclaredField("trustedNormals");
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("Missing PoseStack.Pose.trustedNormals field", e);
        }
    }

    private static ByteBuffer allocateAlignedDirectBuffer(int byteLen) {
        int align = (int) BatchLayouts.SIMD_BYTE_ALIGNMENT;
        ByteBuffer raw = ByteBuffer.allocateDirect(byteLen + align);
        long addr = MemorySegment.ofBuffer(raw).address();
        int pad = (int) ((align - (addr & (align - 1L))) & (align - 1L));
        return raw.slice(pad, byteLen).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static final class Scratch {
        final Thread ownerThread;
        final boolean registered;
        final ByteBuffer slabBuf;
        final ByteBuffer poseHdrBuf;
        final ByteBuffer imageCfgBuf;
        final ByteBuffer outMaskBuf;
        final ByteBuffer statsBuf;
        final MemorySegment poseHdrSeg;
        final MemorySegment statsSeg;
        final long poseHdrAddr;
        final long imageCfgAddr;
        final long outMaskAddr;
        final long statsAddr;

        ByteBuffer quadsBuf;
        MemorySegment quadsSeg;
        long quadsAddr;
        int quadCapacity;
        boolean busy;

        final AtomicLong quadsPacked = new AtomicLong();
        final AtomicLong verticesEmitted = new AtomicLong();
        final AtomicLong pixelsProcessed = new AtomicLong();
        final AtomicLong simdVectorsEvaluated = new AtomicLong();

        Scratch(boolean registered) {
            this.ownerThread = Thread.currentThread();
            this.registered = registered;
            this.slabBuf = allocateAlignedDirectBuffer(256);
            this.poseHdrBuf = slabBuf.slice(0, (int) BatchLayouts.BATCH_POSE_HEADER_LAYOUT.byteSize()).order(ByteOrder.LITTLE_ENDIAN);
            this.imageCfgBuf = slabBuf.slice(128, (int) BatchLayouts.IMAGE_OP_CONFIG_LAYOUT.byteSize()).order(ByteOrder.LITTLE_ENDIAN);
            this.outMaskBuf = slabBuf.slice(160, Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            this.statsBuf = slabBuf.slice(192, (int) BatchLayouts.BATCH_STATS_LAYOUT.byteSize()).order(ByteOrder.LITTLE_ENDIAN);

            this.poseHdrSeg = MemorySegment.ofBuffer(this.poseHdrBuf);
            this.statsSeg = MemorySegment.ofBuffer(this.statsBuf);
            this.poseHdrAddr = this.poseHdrSeg.address();
            this.imageCfgAddr = MemorySegment.ofBuffer(this.imageCfgBuf).address();
            this.outMaskAddr = MemorySegment.ofBuffer(this.outMaskBuf).address();
            this.statsAddr = this.statsSeg.address();

            this.quadCapacity = INITIAL_QUAD_CAPACITY;
            this.quadsBuf = allocateAlignedDirectBuffer(INITIAL_QUAD_CAPACITY * 128);
            this.quadsSeg = MemorySegment.ofBuffer(this.quadsBuf);
            this.quadsAddr = this.quadsSeg.address();
        }

        void resetCounters() {
            quadsPacked.set(0L);
            verticesEmitted.set(0L);
            pixelsProcessed.set(0L);
            simdVectorsEvaluated.set(0L);
        }

        void recordStatsFromBuf() {
            long q = statsBuf.getLong(0);
            long v = statsBuf.getLong(8);
            long p = statsBuf.getLong(16);
            long s = statsBuf.getLong(24);
            if (q != 0L) {
                quadsPacked.setOpaque(quadsPacked.getPlain() + q);
            }
            if (v != 0L) {
                verticesEmitted.setOpaque(verticesEmitted.getPlain() + v);
            }
            if (p != 0L) {
                pixelsProcessed.setOpaque(pixelsProcessed.getPlain() + p);
            }
            if (s != 0L) {
                simdVectorsEvaluated.setOpaque(simdVectorsEvaluated.getPlain() + s);
            }
        }

        void mergeCountersFrom(Scratch other) {
            long q = other.quadsPacked.getPlain();
            long v = other.verticesEmitted.getPlain();
            long p = other.pixelsProcessed.getPlain();
            long s = other.simdVectorsEvaluated.getPlain();
            if (q != 0L) {
                quadsPacked.setOpaque(quadsPacked.getPlain() + q);
            }
            if (v != 0L) {
                verticesEmitted.setOpaque(verticesEmitted.getPlain() + v);
            }
            if (p != 0L) {
                pixelsProcessed.setOpaque(pixelsProcessed.getPlain() + p);
            }
            if (s != 0L) {
                simdVectorsEvaluated.setOpaque(simdVectorsEvaluated.getPlain() + s);
            }
        }

        ByteBuffer ensureQuadCapacity(int requiredQuads) {
            if (requiredQuads <= quadCapacity) {
                return quadsBuf;
            }
            int nextCap = quadCapacity;
            while (nextCap < requiredQuads) {
                int doubled = nextCap << 1;
                if (doubled <= 0) {
                    nextCap = requiredQuads;
                    break;
                }
                nextCap = doubled;
            }
            long byteLen = (long) nextCap * 128L;
            if (byteLen > Integer.MAX_VALUE - 64L) {
                throw new IllegalArgumentException("Quad batch exceeds DirectByteBuffer limit: " + requiredQuads);
            }
            this.quadsBuf = allocateAlignedDirectBuffer((int) byteLen);
            this.quadsSeg = MemorySegment.ofBuffer(this.quadsBuf);
            this.quadsAddr = this.quadsSeg.address();
            this.quadCapacity = nextCap;
            return this.quadsBuf;
        }
    }
}
