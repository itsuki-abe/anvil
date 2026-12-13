package dev.itsuki.anvil.mixin;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.spatial.AnvilTrackedEntity;
import dev.itsuki.anvil.spatial.AnvilWorldBridge;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Entity.class)
public abstract class EntityMixin implements AnvilTrackedEntity {
    @Unique
    private AnvilWorldBridge anvil$bridge;

    @Unique
    private int anvil$slotId = -1;

    @Override
    public AnvilWorldBridge anvilGetBridge() {
        return this.anvil$bridge;
    }

    @Override
    public int anvilGetSlotId() {
        return this.anvil$slotId;
    }

    @Override
    public void anvilAttach(AnvilWorldBridge bridge, int slotId) {
        this.anvil$bridge = bridge;
        this.anvil$slotId = slotId;
    }

    @Override
    public void anvilDetach(AnvilWorldBridge expectedBridge) {
        if (this.anvil$bridge == expectedBridge) {
            this.anvil$bridge = null;
            this.anvil$slotId = -1;
        }
    }

    @Inject(method = "setBoundingBox", at = @At("RETURN"))
    private void anvil$onSetBoundingBox(AABB bb, CallbackInfo ci) {
        if (!ModuleRegistry.global().isEntitySpatialNativeActive()) {
            return;
        }
        AnvilWorldBridge bridge = this.anvil$bridge;
        int slot = this.anvil$slotId;
        if (bridge != null && slot >= 0) {
            bridge.onEntityBoundingBoxChanged(slot, bb);
        }
    }
}
