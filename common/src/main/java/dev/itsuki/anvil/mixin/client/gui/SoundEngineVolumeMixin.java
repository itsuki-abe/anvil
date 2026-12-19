package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.client.gui.AnvilUnfocusedAudioController;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SoundEngine.class)
public abstract class SoundEngineVolumeMixin {
    @Inject(method = "calculateVolume(FLnet/minecraft/sounds/SoundSource;)F", at = @At("RETURN"), cancellable = true)
    private void anvil$applyUnfocusedVolumeMultiplier(
        float baseVolume,
        SoundSource source,
        CallbackInfoReturnable<Float> cir
    ) {
        float multiplier = AnvilUnfocusedAudioController.currentMultiplier();
        if (multiplier < 0.999F) {
            cir.setReturnValue(cir.getReturnValueF() * multiplier);
        }
    }
}
