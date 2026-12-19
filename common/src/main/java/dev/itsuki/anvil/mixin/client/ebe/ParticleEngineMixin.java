package dev.itsuki.anvil.mixin.client.ebe;

import dev.itsuki.anvil.client.ebe.AnvilParticleCuller;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {
    @Shadow
    protected ClientLevel level;

    @Inject(method = "add(Lnet/minecraft/client/particle/Particle;)V", at = @At("HEAD"), cancellable = true)
    private void anvil$applyParticleBudget(Particle particle, CallbackInfo ci) {
        if (!AnvilParticleCuller.shouldAllowParticleSpawn()) {
            ci.cancel();
        }
    }

    @Inject(
        method = "extract(Lnet/minecraft/client/renderer/state/level/ParticlesRenderState;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/Camera;F)V",
        at = @At("HEAD")
    )
    private void anvil$beginParticleExtract(
        ParticlesRenderState renderState,
        Frustum frustum,
        Camera camera,
        float partialTick,
        CallbackInfo ci
    ) {
        AnvilParticleCuller.beginExtract(this.level, camera, frustum);
    }
}
