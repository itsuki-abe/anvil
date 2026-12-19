package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.client.gui.AnvilOptionCatalog;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Slice;

@Mixin(Options.class)
public abstract class OptionsRenderDistanceMixin {
    @ModifyArg(
        method = "<init>",
        slice = @Slice(
            from = @At(value = "CONSTANT", args = "stringValue=options.renderDistance")
        ),
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/OptionInstance$IntRange;<init>(IIZ)V",
            ordinal = 0
        ),
        index = 1
    )
    private int anvil$expandRenderDistanceMax(int originalMax) {
        if (originalMax >= 32) {
            return Math.max(originalMax, AnvilOptionCatalog.maxRenderDistance());
        }
        return originalMax;
    }
}
