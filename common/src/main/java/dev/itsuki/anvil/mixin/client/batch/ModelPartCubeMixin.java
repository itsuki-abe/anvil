package dev.itsuki.anvil.mixin.client.batch;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.itsuki.anvil.client.batch.AnvilBatchBufferBuilder;
import dev.itsuki.anvil.client.batch.AnvilBatchPacker;
import dev.itsuki.anvil.client.batch.BatchLayouts;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.util.ARGB;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelPart.Cube.class)
public abstract class ModelPartCubeMixin {
    @Shadow
    @Final
    public ModelPart.Polygon[] polygons;

    @Unique
    private float[] anvil$flatNormals;

    @Unique
    private float[] anvil$flatPosUv;

    @Unique
    private int anvil$flatPolyCount;

    @Unique
    private boolean anvil$flatReady;

    @Unique
    private boolean anvil$flatAllQuads;

    @Unique
    private boolean anvil$ensureFlatCache() {
        if (this.anvil$flatReady) {
            return this.anvil$flatAllQuads;
        }
        ModelPart.Polygon[] polys = this.polygons;
        if (polys == null || polys.length == 0) {
            this.anvil$flatPolyCount = 0;
            this.anvil$flatAllQuads = true;
            this.anvil$flatReady = true;
            return true;
        }
        int count = polys.length;
        for (int i = 0; i < count; i++) {
            ModelPart.Polygon poly = polys[i];
            if (poly == null || poly.normal() == null) {
                this.anvil$flatAllQuads = false;
                this.anvil$flatReady = true;
                return false;
            }
            ModelPart.Vertex[] verts = poly.vertices();
            if (verts == null || verts.length != 4) {
                this.anvil$flatAllQuads = false;
                this.anvil$flatReady = true;
                return false;
            }
            for (int v = 0; v < 4; v++) {
                if (verts[v] == null) {
                    this.anvil$flatAllQuads = false;
                    this.anvil$flatReady = true;
                    return false;
                }
            }
        }
        float[] normals = new float[count * 3];
        float[] posUv = new float[count * 20];
        for (int i = 0; i < count; i++) {
            ModelPart.Polygon poly = polys[i];
            Vector3fc n = poly.normal();
            int nBase = i * 3;
            normals[nBase] = n.x();
            normals[nBase + 1] = n.y();
            normals[nBase + 2] = n.z();

            ModelPart.Vertex[] verts = poly.vertices();
            int vBase = i * 20;
            for (int v = 0; v < 4; v++) {
                ModelPart.Vertex vert = verts[v];
                int o = vBase + v * 5;
                posUv[o] = vert.worldX();
                posUv[o + 1] = vert.worldY();
                posUv[o + 2] = vert.worldZ();
                posUv[o + 3] = vert.u();
                posUv[o + 4] = vert.v();
            }
        }
        this.anvil$flatNormals = normals;
        this.anvil$flatPosUv = posUv;
        this.anvil$flatPolyCount = count;
        this.anvil$flatAllQuads = true;
        this.anvil$flatReady = true;
        return true;
    }

    @Unique
    private static int anvil$packNormal(float nx, float ny, float nz) {
        int bx = ((int) (Math.clamp(nx, -1.0F, 1.0F) * 127.0F)) & 0xFF;
        int by = ((int) (Math.clamp(ny, -1.0F, 1.0F) * 127.0F)) & 0xFF;
        int bz = ((int) (Math.clamp(nz, -1.0F, 1.0F) * 127.0F)) & 0xFF;
        return bx | (by << 8) | (bz << 16);
    }

    @Inject(
        method = "compile(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$compileFast(
        PoseStack.Pose pose,
        VertexConsumer consumer,
        int light,
        int overlay,
        int color,
        CallbackInfo ci
    ) {
        if (!anvil$ensureFlatCache()) {
            return;
        }
        int polyCount = this.anvil$flatPolyCount;
        if (polyCount == 0) {
            ci.cancel();
            return;
        }

        Matrix4f m = pose.pose();
        float m00 = m.m00();
        float m01 = m.m01();
        float m02 = m.m02();
        float m10 = m.m10();
        float m11 = m.m11();
        float m12 = m.m12();
        float m20 = m.m20();
        float m21 = m.m21();
        float m22 = m.m22();
        float m30 = m.m30();
        float m31 = m.m31();
        float m32 = m.m32();

        Matrix3f nm = pose.normal();
        float n00 = nm.m00();
        float n01 = nm.m01();
        float n02 = nm.m02();
        float n10 = nm.m10();
        float n11 = nm.m11();
        float n12 = nm.m12();
        float n20 = nm.m20();
        float n21 = nm.m21();
        float n22 = nm.m22();
        boolean trustedNormals = AnvilBatchPacker.isTrustedNormals(pose);

        float[] normals = this.anvil$flatNormals;
        float[] posUv = this.anvil$flatPosUv;

        if (consumer instanceof AnvilBatchBufferBuilder bb
            && AnvilBatchPacker.isBatchImmediateActive()
            && bb.anvil$batchFormatKind() == BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B) {
            long ptr = bb.anvil$reserveBatchQuads(polyCount);
            if (ptr != 0L) {
                int abgr = ARGB.toABGR(color);
                for (int i = 0; i < polyCount; i++) {
                    int nBase = i * 3;
                    float nx = normals[nBase];
                    float ny = normals[nBase + 1];
                    float nz = normals[nBase + 2];
                    float tx = Math.fma(n00, nx, Math.fma(n10, ny, n20 * nz));
                    float ty = Math.fma(n01, nx, Math.fma(n11, ny, n21 * nz));
                    float tz = Math.fma(n02, nx, Math.fma(n12, ny, n22 * nz));
                    if (!trustedNormals) {
                        float lenSq = Math.fma(tx, tx, Math.fma(ty, ty, tz * tz));
                        float invLen = (float) (1.0D / Math.sqrt(lenSq));
                        tx *= invLen;
                        ty *= invLen;
                        tz *= invLen;
                    }
                    int packedNormal = anvil$packNormal(tx, ty, tz);

                    int vBase = i * 20;
                    for (int v = 0; v < 4; v++) {
                        int o = vBase + v * 5;
                        float vx = posUv[o];
                        float vy = posUv[o + 1];
                        float vz = posUv[o + 2];
                        float px = Math.fma(m00, vx, Math.fma(m10, vy, Math.fma(m20, vz, m30)));
                        float py = Math.fma(m01, vx, Math.fma(m11, vy, Math.fma(m21, vz, m31)));
                        float pz = Math.fma(m02, vx, Math.fma(m12, vy, Math.fma(m22, vz, m32)));

                        MemoryUtil.memPutFloat(ptr, px);
                        MemoryUtil.memPutFloat(ptr + 4L, py);
                        MemoryUtil.memPutFloat(ptr + 8L, pz);
                        MemoryUtil.memPutInt(ptr + 12L, abgr);
                        MemoryUtil.memPutFloat(ptr + 16L, posUv[o + 3]);
                        MemoryUtil.memPutFloat(ptr + 20L, posUv[o + 4]);
                        MemoryUtil.memPutInt(ptr + 24L, overlay);
                        MemoryUtil.memPutInt(ptr + 28L, light);
                        MemoryUtil.memPutInt(ptr + 32L, packedNormal);
                        ptr += 36L;
                    }
                }
                ci.cancel();
                return;
            }
        }

        for (int i = 0; i < polyCount; i++) {
            int nBase = i * 3;
            float nx = normals[nBase];
            float ny = normals[nBase + 1];
            float nz = normals[nBase + 2];
            float tx = Math.fma(n00, nx, Math.fma(n10, ny, n20 * nz));
            float ty = Math.fma(n01, nx, Math.fma(n11, ny, n21 * nz));
            float tz = Math.fma(n02, nx, Math.fma(n12, ny, n22 * nz));
            if (!trustedNormals) {
                float lenSq = Math.fma(tx, tx, Math.fma(ty, ty, tz * tz));
                float invLen = (float) (1.0D / Math.sqrt(lenSq));
                tx *= invLen;
                ty *= invLen;
                tz *= invLen;
            }
            int vBase = i * 20;
            for (int v = 0; v < 4; v++) {
                int o = vBase + v * 5;
                float vx = posUv[o];
                float vy = posUv[o + 1];
                float vz = posUv[o + 2];
                float px = Math.fma(m00, vx, Math.fma(m10, vy, Math.fma(m20, vz, m30)));
                float py = Math.fma(m01, vx, Math.fma(m11, vy, Math.fma(m21, vz, m31)));
                float pz = Math.fma(m02, vx, Math.fma(m12, vy, Math.fma(m22, vz, m32)));
                consumer.addVertex(px, py, pz, color, posUv[o + 3], posUv[o + 4], overlay, light, tx, ty, tz);
            }
        }
        ci.cancel();
    }
}
