package dev.itsuki.anvil.mixin.client.ebe;

import dev.itsuki.anvil.client.culling.AnvilBatchCullBuffer;
import dev.itsuki.anvil.client.ebe.AnvilParticleCuller;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticleGroupRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(QuadParticleGroup.class)
public abstract class QuadParticleGroupMixin extends ParticleGroup<SingleQuadParticle> {
    @Shadow
    @Final
    private QuadParticleRenderState particleTypeRenderState;

    protected QuadParticleGroupMixin() {
        super(null);
    }

    @Inject(
        method = "extractRenderState(Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/Camera;F)Lnet/minecraft/client/renderer/state/level/ParticleGroupRenderState;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$batchCullQuadParticles(
        Frustum frustum,
        Camera camera,
        float partialTick,
        CallbackInfoReturnable<ParticleGroupRenderState> cir
    ) {
        if (!AnvilParticleCuller.isOcclusionCullingActive()) {
            return;
        }
        int count = this.particles.size();
        if (count < AnvilParticleCuller.MIN_BATCH_SIZE) {
            return;
        }
        AnvilBatchCullBuffer buffer = AnvilParticleCuller.batchBuffer();
        buffer.ensureCapacity(count);
        List<SingleQuadParticle> staged = new ArrayList<>(count);
        int idx = 0;
        for (SingleQuadParticle p : this.particles) {
            AABB box = p.getBoundingBox();
            buffer.stageBox(idx++, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
            staged.add(p);
        }
        int sectionCount = AnvilParticleCuller.currentSectionCount();
        MemorySegment sections = sectionCount > 0
            ? AnvilParticleCuller.occlusionCache().sortedSectionsSegmentFast()
            : MemorySegment.NULL;
        int rc = AnvilParticleCuller.executeBatchCull(
            buffer,
            idx,
            frustum,
            AnvilParticleCuller.currentCamX(),
            AnvilParticleCuller.currentCamY(),
            AnvilParticleCuller.currentCamZ(),
            sections,
            sectionCount
        );
        if (rc != AnvilLayouts.ANVIL_OK) {
            return;
        }
        int culled = 0;
        for (int i = 0; i < idx; i++) {
            if (buffer.isVisibleCached(i)) {
                staged.get(i).extract(this.particleTypeRenderState, camera, partialTick);
            } else {
                culled++;
            }
        }
        AnvilParticleCuller.recordBatchStats(idx, culled);
        cir.setReturnValue(this.particleTypeRenderState);
    }
}
