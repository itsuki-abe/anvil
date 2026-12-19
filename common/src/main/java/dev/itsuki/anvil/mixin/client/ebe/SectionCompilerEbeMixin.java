package dev.itsuki.anvil.mixin.client.ebe;

import dev.itsuki.anvil.client.ebe.AnvilEbeBakedMeshEmitter;
import dev.itsuki.anvil.client.ebe.AnvilEbeController;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionCompiler.class)
public abstract class SectionCompilerEbeMixin {
    @Inject(
        method = "handleBlockEntity(Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;Lnet/minecraft/world/level/block/entity/BlockEntity;)V",
        at = @At("HEAD")
    )
    private <E extends BlockEntity> void anvil$ebeTrackSectionBlockEntity(
        SectionCompiler.Results results,
        E blockEntity,
        CallbackInfo ci
    ) {
        if (AnvilEbeController.isActive() && AnvilEbeController.isStaticCandidate(blockEntity)) {
            AnvilEbeBakedMeshEmitter.recordSectionBlockEntity(blockEntity);
        }
    }
}
