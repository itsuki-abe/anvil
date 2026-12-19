package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.server.tick.AnvilTickScheduleHelper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.function.BiConsumer;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunkTicks.class)
public abstract class LevelChunkTicksMixin<T> {
    @Shadow
    @Final
    private static Comparator<ScheduledTick<?>> SUB_TICK_ORDERING;

    @Shadow
    @Final
    private Queue<ScheduledTick<T>> tickQueue;

    @Shadow
    private List<SavedTick<T>> pendingTicks;

    @Shadow
    @Final
    private Set<ScheduledTick<?>> ticksPerPosition;

    @Shadow
    private BiConsumer<LevelChunkTicks<T>, ScheduledTick<T>> onTickAdded;

    @Inject(method = "schedule", at = @At("HEAD"), cancellable = true)
    @SuppressWarnings("unchecked")
    private void anvil$fastSchedule(ScheduledTick<T> tick, CallbackInfo ci) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.ENTITY_SPATIAL) || !AnvilConfigHolder.get().optimizeScheduledTicks()) {
            return;
        }
        if (this.ticksPerPosition.add(tick)) {
            this.tickQueue.add(tick);
            BiConsumer<LevelChunkTicks<T>, ScheduledTick<T>> callback = this.onTickAdded;
            if (callback != null) {
                callback.accept((LevelChunkTicks<T>) (Object) this, tick);
            }
        }
        ci.cancel();
    }

    @Inject(method = "pack", at = @At("HEAD"), cancellable = true)
    private void anvil$fastPack(long gameTime, CallbackInfoReturnable<List<SavedTick<T>>> cir) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.ENTITY_SPATIAL) || !AnvilConfigHolder.get().optimizeScheduledTicks()) {
            return;
        }
        int queueSize = this.tickQueue.size();
        int pendingSize = this.pendingTicks != null ? this.pendingTicks.size() : 0;
        List<SavedTick<T>> result = new ArrayList<>(queueSize + pendingSize);
        if (this.pendingTicks != null) {
            result.addAll(this.pendingTicks);
        }
        if (queueSize > 0) {
            List<ScheduledTick<T>> sorted = new ArrayList<>(this.tickQueue);
            AnvilTickScheduleHelper.sortBySubTickOrder(sorted, SUB_TICK_ORDERING);
            for (int i = 0; i < sorted.size(); i++) {
                result.add(sorted.get(i).toSavedTick(gameTime));
            }
        }
        cir.setReturnValue(result);
    }
}
