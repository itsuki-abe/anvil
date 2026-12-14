package dev.itsuki.anvil.mixin.client.culling;

import dev.itsuki.anvil.client.culling.AnvilFastQuitManager;
import java.nio.file.Path;
import net.minecraft.util.DirectoryLock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(DirectoryLock.class)
public abstract class DirectoryLockMixin {
    @Inject(method = "isLocked(Ljava/nio/file/Path;)Z", at = @At("HEAD"), cancellable = true)
    private static void anvil$reportUnlockedWhileBackgroundSaving(
        Path dir,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (!AnvilFastQuitManager.isFastQuitLoaded() && AnvilFastQuitManager.global().isSaving(dir)) {
            cir.setReturnValue(false);
        }
    }
}
