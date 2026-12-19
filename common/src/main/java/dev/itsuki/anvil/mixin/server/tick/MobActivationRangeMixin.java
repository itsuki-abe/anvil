package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.server.tick.AnvilActivationRangeHelper;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Mob.class)
public abstract class MobActivationRangeMixin {
    @Inject(method = "serverAiStep", at = @At("HEAD"), cancellable = true)
    private void anvil$throttleDistantMobAi(CallbackInfo ci) {
        AnvilConfig cfg = AnvilConfigHolder.get();
        if (!cfg.entityActivationRangeEnabled()) {
            return;
        }
        Mob self = (Mob) (Object) this;
        boolean important = self.isPersistenceRequired() || self.hasCustomName() || !self.canUsePortal(true);
        boolean leashed = self.isLeashed();
        boolean raider = self instanceof Raider;
        AnvilActivationRangeHelper.MobCategoryKind kind = self instanceof Enemy
            ? AnvilActivationRangeHelper.MobCategoryKind.MONSTER
            : AnvilActivationRangeHelper.MobCategoryKind.ANIMAL;
        int range = AnvilActivationRangeHelper.rangeFor(cfg, kind);
        Player nearest = self.level().getNearestPlayer(self, range + 1.0D);
        if (nearest != null) {
            return;
        }
        if (AnvilActivationRangeHelper.shouldThrottleAi(important, leashed, raider, Double.MAX_VALUE, range, self.tickCount, self.getId())) {
            ci.cancel();
        }
    }
}
