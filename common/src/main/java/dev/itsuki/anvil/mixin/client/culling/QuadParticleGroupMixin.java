package dev.itsuki.anvil.mixin.client.culling;

import dev.itsuki.anvil.AnvilStrictParity;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.util.Objects;
import net.minecraft.CrashReport;
import net.minecraft.CrashReportCategory;
import net.minecraft.ReportedException;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticleGroupRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(QuadParticleGroup.class)
public abstract class QuadParticleGroupMixin extends ParticleGroup<SingleQuadParticle> {
    @Unique
    private static final double ANVIL_PARTICLE_MAX_DIST_SQ = 4096.0D;

    @Unique
    private static final double ANVIL_PARTICLE_CLOSE_EXEMPT_SQ = 256.0D;

    @Shadow
    @Final
    private ParticleRenderType particleType;

    @Shadow
    @Final
    private QuadParticleRenderState particleTypeRenderState;

    protected QuadParticleGroupMixin(ParticleEngine engine) {
        super(engine);
    }

    @Inject(
        method = "extractRenderState(Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/Camera;F)Lnet/minecraft/client/renderer/state/level/ParticleGroupRenderState;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$extractRenderStateCulled(
        Frustum frustum,
        Camera camera,
        float partialTick,
        CallbackInfoReturnable<ParticleGroupRenderState> cir
    ) {
        if (AnvilStrictParity.isEnabled()) {
            return;
        }
        if (((Object) this).getClass() != QuadParticleGroup.class) {
            return;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)) {
            return;
        }
        if (this.particles.isEmpty()) {
            cir.setReturnValue(this.particleTypeRenderState);
            return;
        }

        Vec3 camPos = camera.position();
        double camX = camPos.x;
        double camY = camPos.y;
        double camZ = camPos.z;

        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LevelRenderer levelRenderer = mc.levelRenderer;
        long fadeDurationMs = Util.toMillis(mc.options.chunkSectionFadeInTime().get());

        BlockPos.MutableBlockPos sectionPos = new BlockPos.MutableBlockPos();
        int lastSecX = Integer.MIN_VALUE;
        int lastSecY = Integer.MIN_VALUE;
        int lastSecZ = Integer.MIN_VALUE;
        boolean lastSecVisible = true;

        for (SingleQuadParticle particle : this.particles) {
            ParticleAccessor acc = (ParticleAccessor) particle;
            double px = acc.anvil$getX();
            double py = acc.anvil$getY();
            double pz = acc.anvil$getZ();

            double dx = px - camX;
            double dy = py - camY;
            double dz = pz - camZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > ANVIL_PARTICLE_MAX_DIST_SQ) {
                continue;
            }
            if (!frustum.pointInFrustum(px, py, pz)) {
                continue;
            }
            if (distSq >= ANVIL_PARTICLE_CLOSE_EXEMPT_SQ && level != null && levelRenderer != null) {
                int bx = Mth.floor(px);
                int by = Mth.floor(py);
                int bz = Mth.floor(pz);
                if (!level.isOutsideBuildHeight(by)) {
                    int sx = bx >> 4;
                    int sy = by >> 4;
                    int sz = bz >> 4;
                    if (sx != lastSecX || sy != lastSecY || sz != lastSecZ) {
                        lastSecX = sx;
                        lastSecY = sy;
                        lastSecZ = sz;
                        sectionPos.set(bx, by, bz);
                        lastSecVisible = levelRenderer.isSectionCompiledAndVisible(sectionPos, fadeDurationMs);
                    }
                    if (!lastSecVisible) {
                        continue;
                    }
                }
            }

            try {
                particle.extract(this.particleTypeRenderState, camera, partialTick);
            } catch (Throwable throwable) {
                CrashReport report = CrashReport.forThrowable(throwable, "Rendering Particle");
                CrashReportCategory category = report.addCategory("Particle being rendered");
                Objects.requireNonNull(particle);
                category.setDetail("Particle", particle::toString);
                ParticleRenderType renderType = this.particleType;
                Objects.requireNonNull(renderType);
                category.setDetail("Particle Type", renderType::toString);
                throw new ReportedException(report);
            }
        }

        cir.setReturnValue(this.particleTypeRenderState);
    }
}
