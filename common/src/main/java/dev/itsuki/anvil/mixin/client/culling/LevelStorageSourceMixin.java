package dev.itsuki.anvil.mixin.client.culling;

import dev.itsuki.anvil.client.culling.AnvilFastQuitManager;
import java.nio.file.Path;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelStorageSource.class)
public abstract class LevelStorageSourceMixin {
    @Shadow
    public abstract Path getLevelPath(String levelId);

    @Inject(
        method = "validateAndCreateAccess(Ljava/lang/String;)Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;",
        at = @At("HEAD")
    )
    private void anvil$awaitSavingWorldBeforeValidateAccess(
        String levelId,
        CallbackInfoReturnable<LevelStorageSource.LevelStorageAccess> cir
    ) {
        if (!AnvilFastQuitManager.isFastQuitLoaded()) {
            AnvilFastQuitManager.global().awaitWorldDirectory(this.getLevelPath(levelId));
        }
    }

    @Inject(
        method = "createAccess(Ljava/lang/String;)Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;",
        at = @At("HEAD")
    )
    private void anvil$awaitSavingWorldBeforeCreateAccess(
        String levelId,
        CallbackInfoReturnable<LevelStorageSource.LevelStorageAccess> cir
    ) {
        if (!AnvilFastQuitManager.isFastQuitLoaded()) {
            AnvilFastQuitManager.global().awaitWorldDirectory(this.getLevelPath(levelId));
        }
    }
}
