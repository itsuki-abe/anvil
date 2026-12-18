package dev.itsuki.anvil.client.batch;

import com.mojang.blaze3d.platform.Transparency;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import dev.itsuki.anvil.mixin.client.batch.PoseAccessor;
import dev.itsuki.anvil.client.platform.ClientPlatformHooks;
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
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import org.lwjgl.system.MemoryUtil;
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
        return IS_LITTLE_ENDIAN
            && !Boolean.getBoolean("anvil.forceJavaFallback")
            && ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.BATCH_IMMEDIATE);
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

    private static long packIntPairLE(int lo, int hi) {
        return ((long) lo & 0xFFFF_FFFFL) | ((long) hi << 32);
    }

    public static long[] buildQuadTemplate(BakedQuad quad) {
        Vector3fc p0 = quad.position0();
        Vector3fc p1 = quad.position1();
        Vector3fc p2 = quad.position2();
        Vector3fc p3 = quad.position3();
        BakedQuad.MaterialInfo mat = quad.materialInfo();
        Direction dir = quad.direction();
        int emission = mat != null ? mat.lightEmission() : 0;
        int dirOrd = dir != null ? dir.ordinal() : 0;
        return new long[] {
            packIntPairLE(Float.floatToRawIntBits(p0.x()), Float.floatToRawIntBits(p0.y())),
            packIntPairLE(Float.floatToRawIntBits(p0.z()), Float.floatToRawIntBits(p1.x())),
            packIntPairLE(Float.floatToRawIntBits(p1.y()), Float.floatToRawIntBits(p1.z())),
            packIntPairLE(Float.floatToRawIntBits(p2.x()), Float.floatToRawIntBits(p2.y())),
            packIntPairLE(Float.floatToRawIntBits(p2.z()), Float.floatToRawIntBits(p3.x())),
            packIntPairLE(Float.floatToRawIntBits(p3.y()), Float.floatToRawIntBits(p3.z())),
            quad.packedUV0(),
            quad.packedUV1(),
            quad.packedUV2(),
            quad.packedUV3(),
            packIntPairLE(emission, dirOrd)
        };
    }

    private static int resolveCardinalDirectionOrdinal(Vector3fc n) {
        float nx = n.x();
        float ny = n.y();
        float nz = n.z();
        if (nx == 0.0F && nz == 0.0F) {
            if (ny == -1.0F) {
                return 0;
            }
            if (ny == 1.0F) {
                return 1;
            }
            return -1;
        }
        if (nx == 0.0F && ny == 0.0F) {
            if (nz == -1.0F) {
                return 2;
            }
            if (nz == 1.0F) {
                return 3;
            }
            return -1;
        }
        if (ny == 0.0F && nz == 0.0F) {
            if (nx == -1.0F) {
                return 4;
            }
            if (nx == 1.0F) {
                return 5;
            }
        }
        return -1;
    }

    public static long[] buildModelCubeTemplate(ModelPart.Polygon[] polygons) {
        if (polygons == null) {
            return null;
        }
        int count = polygons.length;
        if (count == 0) {
            return new long[0];
        }
        long[] out = new long[count * 11];
        for (int i = 0; i < count; i++) {
            ModelPart.Polygon poly = polygons[i];
            if (poly == null || poly.normal() == null) {
                return null;
            }
            int dirOrd = resolveCardinalDirectionOrdinal(poly.normal());
            if (dirOrd < 0) {
                return null;
            }
            ModelPart.Vertex[] verts = poly.vertices();
            if (verts == null || verts.length != 4) {
                return null;
            }
            ModelPart.Vertex v0 = verts[0];
            ModelPart.Vertex v1 = verts[1];
            ModelPart.Vertex v2 = verts[2];
            ModelPart.Vertex v3 = verts[3];
            if (v0 == null || v1 == null || v2 == null || v3 == null) {
                return null;
            }
            int base = i * 11;
            out[base] = packIntPairLE(Float.floatToRawIntBits(v0.worldX()), Float.floatToRawIntBits(v0.worldY()));
            out[base + 1] = packIntPairLE(Float.floatToRawIntBits(v0.worldZ()), Float.floatToRawIntBits(v1.worldX()));
            out[base + 2] = packIntPairLE(Float.floatToRawIntBits(v1.worldY()), Float.floatToRawIntBits(v1.worldZ()));
            out[base + 3] = packIntPairLE(Float.floatToRawIntBits(v2.worldX()), Float.floatToRawIntBits(v2.worldY()));
            out[base + 4] = packIntPairLE(Float.floatToRawIntBits(v2.worldZ()), Float.floatToRawIntBits(v3.worldX()));
            out[base + 5] = packIntPairLE(Float.floatToRawIntBits(v3.worldY()), Float.floatToRawIntBits(v3.worldZ()));
            out[base + 6] = UVPair.pack(v0.u(), v0.v());
            out[base + 7] = UVPair.pack(v1.u(), v1.v());
            out[base + 8] = UVPair.pack(v2.u(), v2.v());
            out[base + 9] = UVPair.pack(v3.u(), v3.v());
            out[base + 10] = packIntPairLE(0, dirOrd);
        }
        return out;
    }

    private static void stageTemplateBuf(
        ByteBuffer buf,
        long baseAddr,
        int index,
        long[] tmpl,
        int tmplOffset,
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
        if (IS_LITTLE_ENDIAN && baseAddr != 0L) {
            long addr = baseAddr + ((long) index << 7);
            MemoryUtil.memPutLong(addr, tmpl[tmplOffset]);
            MemoryUtil.memPutLong(addr + 8L, tmpl[tmplOffset + 1]);
            MemoryUtil.memPutLong(addr + 16L, tmpl[tmplOffset + 2]);
            MemoryUtil.memPutLong(addr + 24L, tmpl[tmplOffset + 3]);
            MemoryUtil.memPutLong(addr + 32L, tmpl[tmplOffset + 4]);
            MemoryUtil.memPutLong(addr + 40L, tmpl[tmplOffset + 5]);
            MemoryUtil.memPutLong(addr + 48L, tmpl[tmplOffset + 6]);
            MemoryUtil.memPutLong(addr + 56L, tmpl[tmplOffset + 7]);
            MemoryUtil.memPutLong(addr + 64L, tmpl[tmplOffset + 8]);
            MemoryUtil.memPutLong(addr + 72L, tmpl[tmplOffset + 9]);
            MemoryUtil.memPutLong(addr + 80L, packIntPairLE(light0, light1));
            MemoryUtil.memPutLong(addr + 88L, packIntPairLE(light2, light3));
            MemoryUtil.memPutLong(addr + 96L, packIntPairLE((int) b0, (int) b1));
            MemoryUtil.memPutLong(addr + 104L, packIntPairLE((int) b2, (int) b3));
            MemoryUtil.memPutLong(addr + 112L, packIntPairLE(colorArgb, overlayCoords));
            MemoryUtil.memPutLong(addr + 120L, tmpl[tmplOffset + 10]);
            return;
        }
        int base = index << 7;
        buf.putLong(base, tmpl[tmplOffset]);
        buf.putLong(base + 8, tmpl[tmplOffset + 1]);
        buf.putLong(base + 16, tmpl[tmplOffset + 2]);
        buf.putLong(base + 24, tmpl[tmplOffset + 3]);
        buf.putLong(base + 32, tmpl[tmplOffset + 4]);
        buf.putLong(base + 40, tmpl[tmplOffset + 5]);
        buf.putLong(base + 48, tmpl[tmplOffset + 6]);
        buf.putLong(base + 56, tmpl[tmplOffset + 7]);
        buf.putLong(base + 64, tmpl[tmplOffset + 8]);
        buf.putLong(base + 72, tmpl[tmplOffset + 9]);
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
        buf.putLong(base + 120, tmpl[tmplOffset + 10]);
    }

    private static void stageQuadBuf(
        ByteBuffer buf,
        long baseAddr,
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
        if (((Object) quad) instanceof AnvilBakedQuadTemplateAccess tmplAcc) {
            long[] tmpl = tmplAcc.anvil$getOrBuildQuadTemplate();
            stageTemplateBuf(
                buf,
                baseAddr,
                index,
                tmpl,
                0,
                light0,
                light1,
                light2,
                light3,
                b0,
                b1,
                b2,
                b3,
                colorArgb,
                overlayCoords
            );
            return;
        }
        Vector3fc p0 = quad.position0();
        Vector3fc p1 = quad.position1();
        Vector3fc p2 = quad.position2();
        Vector3fc p3 = quad.position3();
        if (IS_LITTLE_ENDIAN && baseAddr != 0L) {
            long addr = baseAddr + ((long) index << 7);
            MemoryUtil.memPutLong(addr, packIntPairLE(Float.floatToRawIntBits(p0.x()), Float.floatToRawIntBits(p0.y())));
            MemoryUtil.memPutLong(addr + 8L, packIntPairLE(Float.floatToRawIntBits(p0.z()), Float.floatToRawIntBits(p1.x())));
            MemoryUtil.memPutLong(addr + 16L, packIntPairLE(Float.floatToRawIntBits(p1.y()), Float.floatToRawIntBits(p1.z())));
            MemoryUtil.memPutLong(addr + 24L, packIntPairLE(Float.floatToRawIntBits(p2.x()), Float.floatToRawIntBits(p2.y())));
            MemoryUtil.memPutLong(addr + 32L, packIntPairLE(Float.floatToRawIntBits(p2.z()), Float.floatToRawIntBits(p3.x())));
            MemoryUtil.memPutLong(addr + 40L, packIntPairLE(Float.floatToRawIntBits(p3.y()), Float.floatToRawIntBits(p3.z())));
            MemoryUtil.memPutLong(addr + 48L, quad.packedUV0());
            MemoryUtil.memPutLong(addr + 56L, quad.packedUV1());
            MemoryUtil.memPutLong(addr + 64L, quad.packedUV2());
            MemoryUtil.memPutLong(addr + 72L, quad.packedUV3());
            MemoryUtil.memPutLong(addr + 80L, packIntPairLE(light0, light1));
            MemoryUtil.memPutLong(addr + 88L, packIntPairLE(light2, light3));
            MemoryUtil.memPutLong(addr + 96L, packIntPairLE((int) b0, (int) b1));
            MemoryUtil.memPutLong(addr + 104L, packIntPairLE((int) b2, (int) b3));
            MemoryUtil.memPutLong(addr + 112L, packIntPairLE(colorArgb, overlayCoords));
            MemoryUtil.memPutLong(addr + 120L, packIntPairLE(quad.materialInfo().lightEmission(), quad.direction().ordinal()));
            return;
        }

        int base = index << 7;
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
        ClientPlatformHooks hooks = ClientPlatformHooks.current();
        for (int i = 0; i < count; i++) {
            if (!hooks.isStandardVanillaQuad(quads.get(i))) {
                return AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED;
            }
        }
        Scratch scratch = acquireScratch();
        try {
            writePoseHeaderBuf(scratch.poseHdrBuf, pose, formatKind, flags, fault);
            ByteBuffer stagedBuf = scratch.ensureQuadCapacity(Math.max(1, count));
            for (int i = 0; i < count; i++) {
                QuadInstance qi = quadInstances.get(i);
                stageQuadBuf(
                    stagedBuf,
                    scratch.quadsAddr,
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
        if (!BatchNative.isRuntimeAvailable() || !ClientPlatformHooks.current().isStandardVanillaQuad(quad)) {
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
                scratch.quadsAddr,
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
        ClientPlatformHooks hooks = ClientPlatformHooks.current();
        for (int i = startIdx; i < endIdx; i++) {
            if (!hooks.isStandardVanillaQuad(quads.get(i))) {
                return false;
            }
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
                stageQuadBuf(stagedBuf, scratch.quadsAddr, i, quad, l0, l1, l2, l3, b0, b1, b2, b3, color, overlay);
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
        ClientPlatformHooks hooks = ClientPlatformHooks.current();
        int totalQuads = 0;
        for (int p = 0, pLen = modelParts.size(); p < pLen; p++) {
            BlockStateModelPart part = modelParts.get(p);
            for (Direction dir : BLOCK_DIRECTIONS) {
                List<BakedQuad> dirQuads = part.getQuads(dir);
                for (int q = 0, qLen = dirQuads.size(); q < qLen; q++) {
                    if (!hooks.isStandardVanillaQuad(dirQuads.get(q))) {
                        return false;
                    }
                }
                totalQuads += dirQuads.size();
            }
            List<BakedQuad> unculled = part.getQuads(null);
            for (int q = 0, qLen = unculled.size(); q < qLen; q++) {
                if (!hooks.isStandardVanillaQuad(unculled.get(q))) {
                    return false;
                }
            }
            totalQuads += unculled.size();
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
                        stageQuadBuf(stagedBuf, scratch.quadsAddr, cursor++, quad, l0, l1, l2, l3, b0, b1, b2, b3, lastColor, overlay);
                    }
                }
                List<BakedQuad> unculled = part.getQuads(null);
                for (int q = 0, qLen = unculled.size(); q < qLen; q++) {
                    BakedQuad quad = unculled.get(q);
                    lastColor = resolveBlockQuadColor(quad, tintColor, tintLayers);
                    stageQuadBuf(stagedBuf, scratch.quadsAddr, cursor++, quad, l0, l1, l2, l3, b0, b1, b2, b3, lastColor, overlay);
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

    public static int packQuadTemplatesDirect(
        BatchNative api,
        PoseStack.Pose pose,
        int formatKind,
        int flags,
        int fault,
        List<long[]> templates,
        List<QuadInstance> quadInstances,
        MemorySegment dstSeg
    ) {
        if (templates.size() != quadInstances.size()) {
            throw new IllegalArgumentException("templates and quadInstances size mismatch");
        }
        int count = templates.size();
        Scratch scratch = acquireScratch();
        try {
            writePoseHeaderBuf(scratch.poseHdrBuf, pose, formatKind, flags, fault);
            ByteBuffer stagedBuf = scratch.ensureQuadCapacity(Math.max(1, count));
            long baseAddr = scratch.quadsAddr;
            for (int i = 0; i < count; i++) {
                QuadInstance qi = quadInstances.get(i);
                stageTemplateBuf(
                    stagedBuf,
                    baseAddr,
                    i,
                    templates.get(i),
                    0,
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

    public static int packModelCubeDirect(
        BatchNative api,
        PoseStack.Pose pose,
        int formatKind,
        int flags,
        int fault,
        long[] cubeTemplate,
        int polyCount,
        int light,
        int overlay,
        int colorArgb,
        MemorySegment dstSeg
    ) {
        Scratch scratch = acquireScratch();
        try {
            writePoseHeaderBuf(scratch.poseHdrBuf, pose, formatKind, flags, fault);
            ByteBuffer stagedBuf = scratch.ensureQuadCapacity(Math.max(1, polyCount));
            long baseAddr = scratch.quadsAddr;
            short fullBright = (short) 255;
            for (int i = 0; i < polyCount; i++) {
                stageTemplateBuf(
                    stagedBuf,
                    baseAddr,
                    i,
                    cubeTemplate,
                    i * 11,
                    light,
                    light,
                    light,
                    light,
                    fullBright,
                    fullBright,
                    fullBright,
                    fullBright,
                    colorArgb,
                    overlay
                );
            }
            int rc = api.packBakedQuadsRaw(
                scratch.poseHdrSeg,
                scratch.quadsSeg,
                polyCount,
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

    public static boolean tryPackModelCubeRuntime(
        AnvilBatchBufferBuilder bb,
        int formatKind,
        PoseStack.Pose pose,
        long[] cubeTemplate,
        int polyCount,
        int light,
        int overlay,
        int colorArgb
    ) {
        if (polyCount <= 0) {
            return true;
        }
        if (!BatchNative.isRuntimeAvailable()) {
            return false;
        }
        int quadBytes = formatKind == BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B
            ? BatchLayouts.ENTITY_QUAD_BYTES
            : BatchLayouts.BLOCK_QUAD_BYTES;
        long totalBytesLong = (long) polyCount * (long) quadBytes;
        if (totalBytesLong > Integer.MAX_VALUE) {
            return false;
        }
        int totalBytes = (int) totalBytesLong;

        Scratch scratch = acquireScratch();
        try {
            writePoseHeaderBuf(scratch.poseHdrBuf, pose, formatKind, defaultFlags(pose), faultMode);
            ByteBuffer stagedBuf = scratch.ensureQuadCapacity(polyCount);
            long baseAddr = scratch.quadsAddr;
            long lightPair = packIntPairLE(light, light);
            long brightPair = packIntPairLE(255, 255);
            long colorOverlayPair = packIntPairLE(colorArgb, overlay);

            if (IS_LITTLE_ENDIAN && baseAddr != 0L) {
                long addr = baseAddr;
                for (int i = 0; i < polyCount; i++) {
                    int tOff = i * 11;
                    MemoryUtil.memPutLong(addr, cubeTemplate[tOff]);
                    MemoryUtil.memPutLong(addr + 8L, cubeTemplate[tOff + 1]);
                    MemoryUtil.memPutLong(addr + 16L, cubeTemplate[tOff + 2]);
                    MemoryUtil.memPutLong(addr + 24L, cubeTemplate[tOff + 3]);
                    MemoryUtil.memPutLong(addr + 32L, cubeTemplate[tOff + 4]);
                    MemoryUtil.memPutLong(addr + 40L, cubeTemplate[tOff + 5]);
                    MemoryUtil.memPutLong(addr + 48L, cubeTemplate[tOff + 6]);
                    MemoryUtil.memPutLong(addr + 56L, cubeTemplate[tOff + 7]);
                    MemoryUtil.memPutLong(addr + 64L, cubeTemplate[tOff + 8]);
                    MemoryUtil.memPutLong(addr + 72L, cubeTemplate[tOff + 9]);
                    MemoryUtil.memPutLong(addr + 80L, lightPair);
                    MemoryUtil.memPutLong(addr + 88L, lightPair);
                    MemoryUtil.memPutLong(addr + 96L, brightPair);
                    MemoryUtil.memPutLong(addr + 104L, brightPair);
                    MemoryUtil.memPutLong(addr + 112L, colorOverlayPair);
                    MemoryUtil.memPutLong(addr + 120L, cubeTemplate[tOff + 10]);
                    addr += 128L;
                }
            } else {
                short fullBright = (short) 255;
                for (int i = 0; i < polyCount; i++) {
                    stageTemplateBuf(
                        stagedBuf,
                        0L,
                        i,
                        cubeTemplate,
                        i * 11,
                        light,
                        light,
                        light,
                        light,
                        fullBright,
                        fullBright,
                        fullBright,
                        fullBright,
                        colorArgb,
                        overlay
                    );
                }
            }

            long dstAddr = bb.anvil$reserveBatchQuads(polyCount);
            if (dstAddr == 0L) {
                return false;
            }
            int rc = BatchNative.runtimePackBakedQuadsAddr(
                scratch.poseHdrAddr,
                baseAddr,
                polyCount,
                dstAddr,
                totalBytes,
                scratch.statsAddr
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                throw new IllegalStateException("anvil_batch_pack_baked_quads model cube failed: rc=" + rc);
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
