package dev.itsuki.anvil.mixin.client.shader;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.client.shader.AnvilShaderPipelineController;
import dev.itsuki.anvil.client.shader.AnvilShaderpackLoader;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ShaderManager.class)
public abstract class ShaderManagerMixin {
    @Inject(method = "apply", at = @At("TAIL"))
    private void anvil$refreshShaderpackCacheOnApply(CallbackInfo ci) {
        if (!AnvilBootstrap.isClientEnvironment()) {
            return;
        }
        if (!ModuleRegistry.global().descriptor(AnvilModuleId.SHADER_PIPELINE).state().allowsMixinInjection()) {
            return;
        }
        AnvilShaderPipelineController.onRendererClose();
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gameDirectory != null) {
            Path gameDir = mc.gameDirectory.toPath();
            AnvilShaderpackLoader.discoverAndRefreshCache(gameDir.resolve("shaderpacks"));
            AnvilShaderPipelineController.maybeActivateConfiguredProperty(gameDir);
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void anvil$clearShaderpackCacheOnClose(CallbackInfo ci) {
        AnvilShaderPipelineController.onRendererClose();
        AnvilShaderpackLoader.clearCache();
    }
}
