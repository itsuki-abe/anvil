package dev.itsuki.anvil.mixin.client.model_memory;

import dev.itsuki.anvil.client.modelmem.AnvilModelDedupPool;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import net.minecraft.client.resources.model.ModelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelManager.class)
public abstract class ModelManagerTrimMixin {
    @Inject(
        method = "apply(Lnet/minecraft/client/resources/model/ModelManager$ReloadState;)V",
        at = @At("RETURN")
    )
    private void anvil$trimModelDedupPools(@Coerce Object reloadState, CallbackInfo ci) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.OFFHEAP_CORE)) {
            return;
        }
        AnvilModelDedupPool.finishReloadAndTrim();
    }
}
