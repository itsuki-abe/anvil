package dev.itsuki.anvil.mixin.client.ebe;

import dev.itsuki.anvil.client.ebe.AnvilMoreCulling;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ItemFrame;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin<T extends Entity> {
    @Inject(
        method = "shouldRender(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDF)Z",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$cullDistantItemFrame(
        T entity,
        Frustum frustum,
        double camX,
        double camY,
        double camZ,
        float partialTick,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (entity instanceof ItemFrame) {
            double dx = entity.getX() - camX;
            double dy = entity.getY() - camY;
            double dz = entity.getZ() - camZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (AnvilMoreCulling.shouldCullByDistance(distSq, AnvilConfigHolder.get().itemFrameCullDistance())) {
                cir.setReturnValue(false);
            }
        }
    }
}
