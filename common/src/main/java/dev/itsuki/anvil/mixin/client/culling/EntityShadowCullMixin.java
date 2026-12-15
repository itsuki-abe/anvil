package dev.itsuki.anvil.mixin.client.culling;

import dev.itsuki.anvil.AnvilStrictParity;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderer.class)
public abstract class EntityShadowCullMixin<S extends EntityRenderState> {
    @Unique
    private static final double ANVIL_SHADOW_MAX_DIST_SQ = 1024.0D;

    @Inject(
        method = "extractShadow(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/client/Minecraft;Lnet/minecraft/world/level/Level;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$cullDistantShadow(S state, Minecraft minecraft, Level level, CallbackInfo ci) {
        if (AnvilStrictParity.isEnabled()) {
            return;
        }
        if (state.distanceToCameraSq <= ANVIL_SHADOW_MAX_DIST_SQ) {
            return;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)) {
            return;
        }
        if (!state.shadowPieces.isEmpty()) {
            state.shadowPieces.clear();
        }
        state.shadowRadius = 0.0F;
        ci.cancel();
    }
}
