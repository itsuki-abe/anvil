package dev.itsuki.anvil.mixin.client.model_memory;

import dev.itsuki.anvil.client.modelmem.AnvilModelDedupPool;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.util.function.Predicate;
import net.minecraft.client.renderer.block.dispatch.multipart.MultiPartModel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MultiPartModel.Selector.class)
public abstract class MultiPartSelectorDedupMixin<T> {
    @Shadow
    @Final
    @Mutable
    private Predicate<BlockState> condition;

    @Inject(
        method = "<init>(Ljava/util/function/Predicate;Ljava/lang/Object;)V",
        at = @At("RETURN")
    )
    private void anvil$dedupCondition(Predicate<BlockState> condition, T model, CallbackInfo ci) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.OFFHEAP_CORE)) {
            return;
        }
        this.condition = AnvilModelDedupPool.internPredicate(this.condition);
    }
}
