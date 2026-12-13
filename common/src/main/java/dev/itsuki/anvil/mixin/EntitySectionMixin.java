package dev.itsuki.anvil.mixin;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.spatial.AnvilTrackedSection;
import dev.itsuki.anvil.spatial.AnvilWorldBridge;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.Visibility;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntitySection.class)
public abstract class EntitySectionMixin<T extends EntityAccess> implements AnvilTrackedSection {
    @Shadow
    private Visibility chunkStatus;

    @Unique
    private AnvilWorldBridge anvil$bridge;

    @Unique
    private long anvil$sectionKey;

    @Override
    public void anvilBindStorage(AnvilWorldBridge bridge, long sectionKey) {
        this.anvil$bridge = bridge;
        this.anvil$sectionKey = sectionKey;
    }

    @Override
    public AnvilWorldBridge anvilGetBridge() {
        return this.anvil$bridge;
    }

    @Override
    public long anvilGetSectionKey() {
        return this.anvil$sectionKey;
    }

    @Inject(method = "add", at = @At("RETURN"))
    private void anvil$onAdd(T entityAccess, CallbackInfo ci) {
        if (!ModuleRegistry.global().isEntitySpatialNativeActive()) {
            return;
        }
        AnvilWorldBridge bridge = this.anvil$bridge;
        if (bridge != null && entityAccess instanceof Entity entity) {
            bridge.onEntityAddedToSection(entity, this.anvil$sectionKey, this.chunkStatus.isAccessible());
        }
    }

    @Inject(method = "remove", at = @At("RETURN"))
    private void anvil$onRemove(T entityAccess, CallbackInfoReturnable<Boolean> cir) {
        if (!ModuleRegistry.global().isEntitySpatialNativeActive()) {
            return;
        }
        if (cir.getReturnValueZ()) {
            AnvilWorldBridge bridge = this.anvil$bridge;
            if (bridge != null && entityAccess instanceof Entity entity) {
                bridge.onEntityRemovedFromSection(entity, this.anvil$sectionKey);
            }
        }
    }

    @Inject(method = "updateChunkStatus", at = @At("RETURN"))
    private void anvil$onUpdateChunkStatus(Visibility newStatus, CallbackInfoReturnable<Visibility> cir) {
        if (!ModuleRegistry.global().isEntitySpatialNativeActive()) {
            return;
        }
        AnvilWorldBridge bridge = this.anvil$bridge;
        if (bridge != null) {
            bridge.onSectionCreatedOrStatusChanged(this.anvil$sectionKey, newStatus.isAccessible());
        }
    }
}
