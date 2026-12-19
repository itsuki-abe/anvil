package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.server.tick.AnvilExplosionHelper;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerExplosion.class)
public abstract class ServerExplosionMixin {
    @Shadow
    @Final
    private ServerLevel level;

    @Shadow
    @Final
    private Vec3 center;

    @Shadow
    @Final
    private float radius;

    @Shadow
    @Final
    private ExplosionDamageCalculator damageCalculator;

    @Inject(method = "calculateExplodedPositions", at = @At("HEAD"), cancellable = true)
    private void anvil$nativeRaycast(CallbackInfoReturnable<List<BlockPos>> cir) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.ENTITY_SPATIAL) || !AnvilConfigHolder.get().nativeExplosionRaycast()) {
            return;
        }
        if (!AnvilExplosionHelper.canUseNative(this.damageCalculator, this.radius)) {
            return;
        }
        List<BlockPos> result = AnvilExplosionHelper.calculateExplodedPositionsNative(
            this.level,
            this.center,
            this.radius
        );
        if (result != null) {
            cir.setReturnValue(result);
        }
    }
}
