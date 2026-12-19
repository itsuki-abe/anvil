package dev.itsuki.anvil.mixin;

import dev.itsuki.anvil.lightredstone.AnvilBlockLightEngineAccess;
import dev.itsuki.anvil.spatial.AnvilLevelAccess;
import dev.itsuki.anvil.spatial.AnvilSectionGetterAccess;
import dev.itsuki.anvil.spatial.AnvilTrackedStorage;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Level.class)
public abstract class LevelMixin implements AnvilLevelAccess {
    @Shadow
    protected abstract LevelEntityGetter<Entity> getEntities();

    @Shadow
    public abstract LevelLightEngine getLightEngine();

    @Override
    public AnvilTrackedStorage anvilGetTrackedStorage() {
        LevelEntityGetter<Entity> getter = this.getEntities();
        return (getter instanceof AnvilSectionGetterAccess access) ? access.anvilGetTrackedStorage() : null;
    }

    @Inject(method = "close", at = @At("RETURN"))
    private void anvil$onClose(CallbackInfo ci) {
        LevelLightEngine lightEngine = this.getLightEngine();
        if (lightEngine != null) {
            LayerLightEventListener blockListener = lightEngine.getLayerListener(LightLayer.BLOCK);
            if (blockListener instanceof AnvilBlockLightEngineAccess blockLightAccess) {
                blockLightAccess.anvilCloseLightBridge();
            }
            LayerLightEventListener skyListener = lightEngine.getLayerListener(LightLayer.SKY);
            if (skyListener instanceof AnvilBlockLightEngineAccess skyLightAccess) {
                skyLightAccess.anvilCloseLightBridge();
            }
        }
        if (!((Object) this instanceof ServerLevel)) {
            AnvilTrackedStorage storage = anvilGetTrackedStorage();
            if (storage != null) {
                storage.anvilCloseBridge();
            }
        }
    }
}
