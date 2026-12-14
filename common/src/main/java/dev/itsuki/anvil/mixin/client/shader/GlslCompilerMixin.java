package dev.itsuki.anvil.mixin.client.shader;

import com.mojang.blaze3d.pipeline.GlslCompiler;
import dev.itsuki.anvil.client.shader.AnvilShaderpackLoader;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GlslCompiler.class)
public abstract class GlslCompilerMixin {
    @ModifyVariable(method = "compileToSpv", at = @At("HEAD"), ordinal = 1, argsOnly = true)
    private String anvil$adaptBoundShaderpackSource(String source) {
        return AnvilShaderpackLoader.maybeAdaptBoundPackSource(source);
    }

    @Inject(method = "compileToSpv", at = @At("RETURN"))
    private void anvil$recordSpvCompilation(CallbackInfoReturnable<ByteBuffer> cir) {
        if (ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE)) {
            ByteBuffer spv = cir.getReturnValue();
            if (spv != null) {
                AnvilShaderpackLoader.recordCompilerInvocation(spv.remaining());
            }
        }
    }
}
