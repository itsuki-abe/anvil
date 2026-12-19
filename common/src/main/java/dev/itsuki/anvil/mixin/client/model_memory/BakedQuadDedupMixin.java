package dev.itsuki.anvil.mixin.client.model_memory;

import dev.itsuki.anvil.client.modelmem.AnvilModelDedupPool;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BakedQuad.class)
public abstract class BakedQuadDedupMixin {
    @Shadow
    @Final
    @Mutable
    private Vector3fc position0;

    @Shadow
    @Final
    @Mutable
    private Vector3fc position1;

    @Shadow
    @Final
    @Mutable
    private Vector3fc position2;

    @Shadow
    @Final
    @Mutable
    private Vector3fc position3;

    @Inject(
        method = "<init>(Lorg/joml/Vector3fc;Lorg/joml/Vector3fc;Lorg/joml/Vector3fc;Lorg/joml/Vector3fc;JJJJLnet/minecraft/core/Direction;Lnet/minecraft/client/resources/model/geometry/BakedQuad$MaterialInfo;)V",
        at = @At("RETURN")
    )
    private void anvil$dedupQuadPositions(
        Vector3fc p0,
        Vector3fc p1,
        Vector3fc p2,
        Vector3fc p3,
        long uv0,
        long uv1,
        long uv2,
        long uv3,
        Direction direction,
        BakedQuad.MaterialInfo materialInfo,
        CallbackInfo ci
    ) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.OFFHEAP_CORE)) {
            return;
        }
        this.position0 = AnvilModelDedupPool.internVector3fc(this.position0);
        this.position1 = AnvilModelDedupPool.internVector3fc(this.position1);
        this.position2 = AnvilModelDedupPool.internVector3fc(this.position2);
        this.position3 = AnvilModelDedupPool.internVector3fc(this.position3);
    }
}
