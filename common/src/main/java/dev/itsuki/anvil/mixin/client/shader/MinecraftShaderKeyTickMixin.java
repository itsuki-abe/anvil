package dev.itsuki.anvil.mixin.client.shader;

import dev.itsuki.anvil.client.shader.AnvilShaderKeyHandler;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftShaderKeyTickMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void anvil$pollShaderKeyMappings(CallbackInfo ci) {
        AnvilShaderKeyHandler.onClientTick((Minecraft) (Object) this);
    }
}
