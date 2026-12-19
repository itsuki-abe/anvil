package dev.itsuki.anvil.mixin.worldgen.pipeline;

import dev.itsuki.anvil.worldgen.pipeline.NativeRegionOutputStream;
import java.io.OutputStream;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(RegionFileVersion.class)
public abstract class RegionFileVersionMixin {
    @Inject(
        method = "lambda$static$3(Ljava/io/OutputStream;)Ljava/io/OutputStream;",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void anvil$wrapDeflateOutput(OutputStream out, CallbackInfoReturnable<OutputStream> cir) {
        cir.setReturnValue(NativeRegionOutputStream.wrap(out));
    }
}
