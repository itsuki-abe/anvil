package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.config.AnvilConfigHolder;
import net.minecraft.client.renderer.CloudRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(CloudRenderer.class)
public abstract class CloudRendererMixin {
    @ModifyVariable(
        method = "prepare(ILnet/minecraft/client/CloudStatus;FILnet/minecraft/world/phys/Vec3;JF)V",
        at = @At("HEAD"),
        argsOnly = true,
        ordinal = 0
    )
    private float anvil$applyCloudHeightOffset(float cloudHeight) {
        int offset = AnvilConfigHolder.get().cloudHeightOffset();
        return offset != 0 ? cloudHeight + (float) offset : cloudHeight;
    }
}
