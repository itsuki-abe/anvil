package dev.itsuki.anvil.mixin;

import dev.itsuki.anvil.spatial.AnvilTrackedStorage;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PersistentEntitySectionManager.class)
public abstract class PersistentEntitySectionManagerMixin<T extends EntityAccess> {
    @Shadow
    @Final
    private EntitySectionStorage<T> sectionStorage;

    @Inject(method = "close", at = @At("RETURN"))
    private void anvil$onClose(CallbackInfo ci) {
        if (this.sectionStorage instanceof AnvilTrackedStorage tracked) {
            tracked.anvilCloseBridge();
        }
    }
}
