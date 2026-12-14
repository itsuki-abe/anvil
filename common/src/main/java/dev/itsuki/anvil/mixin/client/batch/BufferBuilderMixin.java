package dev.itsuki.anvil.mixin.client.batch;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import dev.itsuki.anvil.client.batch.AnvilBatchBufferBuilder;
import dev.itsuki.anvil.client.batch.AnvilBatchPacker;
import dev.itsuki.anvil.client.batch.BatchLayouts;
import dev.itsuki.anvil.client.platform.ClientPlatformHooks;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(BufferBuilder.class)
public abstract class BufferBuilderMixin implements VertexConsumer, AnvilBatchBufferBuilder {
    @Shadow
    @Final
    private ByteBufferBuilder buffer;

    @Shadow
    private long vertexPointer;

    @Shadow
    private int vertices;

    @Shadow
    @Final
    private PrimitiveTopology primitiveTopology;

    @Shadow
    @Final
    private boolean blockFormat;

    @Shadow
    @Final
    private boolean entityFormat;

    @Shadow
    @Final
    private int vertexSize;

    @Shadow
    private int elementsToFill;

    @Shadow
    private boolean building;

    @Override
    public int anvil$batchFormatKind() {
        if (!this.building || this.elementsToFill != 0 || this.primitiveTopology == PrimitiveTopology.LINES) {
            return -1;
        }
        if (this.entityFormat) {
            return BatchLayouts.ANVIL_BATCH_FMT_ENTITY_36B;
        }
        if (this.blockFormat) {
            return BatchLayouts.ANVIL_BATCH_FMT_BLOCK_28B;
        }
        return -1;
    }

    @Override
    public long anvil$reserveBatchQuads(int quadCount) {
        if (quadCount <= 0 || !this.building || this.elementsToFill != 0 || this.primitiveTopology == PrimitiveTopology.LINES) {
            return 0L;
        }
        long addedVertices = (long) quadCount * 4L;
        if ((long) this.vertices + addedVertices > 16777215L) {
            return 0L;
        }
        long totalBytes = addedVertices * (long) this.vertexSize;
        if (totalBytes > Integer.MAX_VALUE) {
            return 0L;
        }
        int addVertsInt = (int) addedVertices;
        long basePtr = this.buffer.reserve((int) totalBytes);
        this.vertices += addVertsInt;
        this.vertexPointer = basePtr + (long) (addVertsInt - 1) * (long) this.vertexSize;
        return basePtr;
    }

    @Override
    public void putBakedQuad(PoseStack.Pose pose, BakedQuad quad, QuadInstance quadInstance) {
        if (AnvilBatchPacker.isBatchImmediateActive() && ClientPlatformHooks.current().isStandardVanillaQuad(quad)) {
            int fmt = this.anvil$batchFormatKind();
            if (fmt >= 0 && AnvilBatchPacker.tryPackSingleQuad(this, fmt, pose, quad, quadInstance)) {
                return;
            }
        }
        VertexConsumer.super.putBakedQuad(pose, quad, quadInstance);
    }
}
