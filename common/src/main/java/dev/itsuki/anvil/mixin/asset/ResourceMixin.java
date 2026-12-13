package dev.itsuki.anvil.mixin.asset;

import dev.itsuki.anvil.asset.AnvilUtf8ResourceReader;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import net.minecraft.server.packs.resources.Resource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Resource.class)
public abstract class ResourceMixin {
    @Shadow
    public abstract InputStream open() throws IOException;

    @Inject(
        method = "openAsReader()Ljava/io/BufferedReader;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvilOpenAsUtf8Reader(CallbackInfoReturnable<BufferedReader> cir) throws IOException {
        if (ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.ASSET_STARTUP)) {
            cir.setReturnValue(new AnvilUtf8ResourceReader(this.open()));
        }
    }
}
