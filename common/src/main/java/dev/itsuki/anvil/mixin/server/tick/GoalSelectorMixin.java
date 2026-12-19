package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.server.tick.AnvilGoalSelectorHelper;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GoalSelector.class)
public abstract class GoalSelectorMixin {
    @Shadow
    @Final
    private static WrappedGoal NO_GOAL;

    @Shadow
    @Final
    private Map<Goal.Flag, WrappedGoal> lockedFlags;

    @Shadow
    @Final
    private Set<WrappedGoal> availableGoals;

    @Shadow
    @Final
    private EnumSet<Goal.Flag> disabledFlags;

    @Unique
    private WrappedGoal[] anvil$goalSnapshot = new WrappedGoal[0];

    @Unique
    private boolean anvil$snapshotDirty = true;

    @Unique
    private final WrappedGoal[] anvil$lockedFlagArray = new WrappedGoal[AnvilGoalSelectorHelper.FLAG_COUNT];

    @Unique
    private int anvil$disabledFlagsMask = 0;

    @Unique
    private WrappedGoal[] anvil$getGoalSnapshot() {
        if (this.anvil$snapshotDirty) {
            this.anvil$goalSnapshot = this.availableGoals.toArray(new WrappedGoal[0]);
            this.anvil$snapshotDirty = false;
        }
        return this.anvil$goalSnapshot;
    }

    @Inject(method = "addGoal", at = @At("TAIL"))
    private void anvil$onAddGoal(int priority, Goal goal, CallbackInfo ci) {
        this.anvil$snapshotDirty = true;
    }

    @Inject(method = "removeGoal", at = @At("RETURN"))
    private void anvil$onRemoveGoal(Goal goal, CallbackInfo ci) {
        this.anvil$snapshotDirty = true;
    }

    @Inject(method = "removeAllGoals", at = @At("TAIL"))
    private void anvil$onRemoveAllGoals(Predicate<Goal> predicate, CallbackInfo ci) {
        this.anvil$snapshotDirty = true;
    }

    @Inject(method = "disableControlFlag", at = @At("TAIL"))
    private void anvil$onDisableFlag(Goal.Flag flag, CallbackInfo ci) {
        this.anvil$disabledFlagsMask |= (1 << flag.ordinal());
    }

    @Inject(method = "enableControlFlag", at = @At("TAIL"))
    private void anvil$onEnableFlag(Goal.Flag flag, CallbackInfo ci) {
        this.anvil$disabledFlagsMask &= ~(1 << flag.ordinal());
    }

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void anvil$fastTick(CallbackInfo ci) {
        if (!AnvilConfigHolder.get().optimizeMobAiAndPoi()) {
            return;
        }
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.ENTITY_SPATIAL)) {
            return;
        }
        int disabledMask = AnvilGoalSelectorHelper.toMask(this.disabledFlags);
        this.anvil$disabledFlagsMask = disabledMask;
        WrappedGoal[] snapshot = this.anvil$getGoalSnapshot();

        for (int i = 0; i < snapshot.length; i++) {
            WrappedGoal wrapped = snapshot[i];
            if (wrapped.isRunning()
                && (AnvilGoalSelectorHelper.containsAnyFlag(wrapped.getFlags(), disabledMask) || !wrapped.canContinueToUse())) {
                wrapped.stop();
            }
        }

        Goal.Flag[] allFlags = Goal.Flag.values();
        for (int f = 0; f < this.anvil$lockedFlagArray.length; f++) {
            WrappedGoal locked = this.anvil$lockedFlagArray[f];
            if (locked != null && !locked.isRunning()) {
                this.anvil$lockedFlagArray[f] = null;
                this.lockedFlags.remove(allFlags[f]);
            }
        }

        for (int i = 0; i < snapshot.length; i++) {
            WrappedGoal wrapped = snapshot[i];
            if (wrapped.isRunning()) {
                continue;
            }
            if (AnvilGoalSelectorHelper.containsAnyFlag(wrapped.getFlags(), disabledMask)) {
                continue;
            }
            if (!AnvilGoalSelectorHelper.canBeReplacedForAllFlags(wrapped, this.anvil$lockedFlagArray, NO_GOAL)) {
                continue;
            }
            if (!wrapped.canUse()) {
                continue;
            }
            for (Goal.Flag flag : wrapped.getFlags()) {
                int ord = flag.ordinal();
                WrappedGoal prev = this.anvil$lockedFlagArray[ord];
                if (prev != null) {
                    prev.stop();
                } else {
                    NO_GOAL.stop();
                }
                this.anvil$lockedFlagArray[ord] = wrapped;
                this.lockedFlags.put(flag, wrapped);
            }
            wrapped.start();
        }

        for (int i = 0; i < snapshot.length; i++) {
            WrappedGoal wrapped = snapshot[i];
            if (wrapped.isRunning()) {
                wrapped.tick();
            }
        }
        ci.cancel();
    }

    @Inject(method = "tickRunningGoals", at = @At("HEAD"), cancellable = true)
    private void anvil$fastTickRunningGoals(boolean forceTickAllRunningGoals, CallbackInfo ci) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.ENTITY_SPATIAL) || !AnvilConfigHolder.get().optimizeMobAiAndPoi()) {
            return;
        }
        WrappedGoal[] snapshot = this.anvil$getGoalSnapshot();
        for (int i = 0; i < snapshot.length; i++) {
            WrappedGoal wrapped = snapshot[i];
            if (wrapped.isRunning() && (forceTickAllRunningGoals || wrapped.requiresUpdateEveryTick())) {
                wrapped.tick();
            }
        }
        ci.cancel();
    }
}
