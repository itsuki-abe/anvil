package dev.itsuki.anvil.mixin.client.shader;

import com.mojang.blaze3d.pipeline.GlslCompiler;
import com.mojang.renderpearl.api.device.DeviceInfo;
import dev.itsuki.anvil.client.chunkrender.AnvilChunkRenderBridge;
import dev.itsuki.anvil.client.shader.AnvilShaderpackLoader;
import dev.itsuki.anvil.client.shader.AnvilTerrainShaderOptimizer;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.nio.ByteBuffer;
import org.lwjgl.util.shaderc.Shaderc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GlslCompiler.class)
public abstract class GlslCompilerMixin {
    @ModifyVariable(method = "compileToSpv", at = @At("HEAD"), ordinal = 1, argsOnly = true)
    private String anvil$adaptBoundShaderpackSource(String source) {
        String adapted = AnvilShaderpackLoader.maybeAdaptBoundPackSource(source);
        return AnvilTerrainShaderOptimizer.optimizeIfApplicable(adapted);
    }

    @Inject(method = "createBaseShaderOptions", at = @At("RETURN"))
    private void anvil$enablePerformanceOptimization(DeviceInfo deviceInfo, CallbackInfoReturnable<Long> cir) {
        if (AnvilChunkRenderBridge.isStrictParity()) {
            return;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE)
            && !ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER)) {
            return;
        }
        long options = cir.getReturnValue();
        if (options != 0L) {
            Shaderc.shaderc_compile_options_set_optimization_level(
                options,
                Shaderc.shaderc_optimization_level_performance
            );
        }
    }

    @Inject(method = "compileToSpv", at = @At("RETURN"))
    private void anvil$recordSpvCompilation(CallbackInfoReturnable<ByteBuffer> cir) {
        if (ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE)) {
            ByteBuffer spv = cir.getReturnValue();
            if (spv != null) {
                AnvilShaderpackLoader.recordCompilerInvocation();
            }
        }
    }
}
