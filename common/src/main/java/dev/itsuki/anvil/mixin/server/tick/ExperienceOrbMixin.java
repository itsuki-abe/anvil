package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.server.tick.AnvilXpClumpHelper;
import net.minecraft.world.entity.ExperienceOrb;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ExperienceOrb.class)
public abstract class ExperienceOrbMixin {
    @Shadow
    private int age;

    @Shadow
    private int count;

    @Shadow
    public abstract int getValue();

    @Shadow
    protected abstract void setValue(int value);

    @Inject(
        method = "canMerge(Lnet/minecraft/world/entity/ExperienceOrb;II)Z",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void anvil$allowClumpMerge(ExperienceOrb orb, int id, int value, CallbackInfoReturnable<Boolean> cir) {
        if (!AnvilConfigHolder.get().clumpXpOrbs()) {
            return;
        }
        cir.setReturnValue(AnvilXpClumpHelper.canClump(orb.isRemoved(), id, orb.getId()));
    }

    @Inject(method = "merge", at = @At("HEAD"), cancellable = true)
    private void anvil$clumpMerge(ExperienceOrb other, CallbackInfo ci) {
        if (!AnvilConfigHolder.get().clumpXpOrbs()) {
            return;
        }
        int selfValue = this.getValue();
        int otherValue = other.getValue();
        if (selfValue == otherValue) {
            return;
        }
        ExperienceOrbMixin otherAccess = (ExperienceOrbMixin) (Object) other;
        long total = AnvilXpClumpHelper.combinedTotalXp(selfValue, this.count, otherValue, otherAccess.count);
        this.setValue((int) total);
        this.count = 1;
        this.age = Math.min(this.age, otherAccess.age);
        other.discard();
        ci.cancel();
    }
}
