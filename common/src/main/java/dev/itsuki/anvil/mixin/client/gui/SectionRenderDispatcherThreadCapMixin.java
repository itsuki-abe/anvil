package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.config.AnvilConfigHolder;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.TracingExecutor;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionRenderDispatcher.class)
public abstract class SectionRenderDispatcherThreadCapMixin {
    @Shadow
    private volatile boolean closed;

    @Shadow
    @Final
    private TracingExecutor executor;

    @Shadow
    public abstract boolean isQueueEmpty();

    @Shadow
    private void runTask() {
        throw new AssertionError();
    }

    @Unique
    private final AtomicInteger anvil$activeTasks = new AtomicInteger();

    @Unique
    private final ThreadLocal<Boolean> anvil$slotAcquired = ThreadLocal.withInitial(() -> Boolean.FALSE);

    @Inject(method = "runTask()V", at = @At("HEAD"), cancellable = true)
    private void anvil$acquireThreadSlot(CallbackInfo ci) {
        int cap = AnvilConfigHolder.get().chunkUpdateThreads();
        if (cap <= 0) {
            this.anvil$slotAcquired.set(Boolean.FALSE);
            return;
        }
        while (true) {
            int cur = this.anvil$activeTasks.get();
            if (cur >= cap) {
                this.anvil$slotAcquired.set(Boolean.FALSE);
                ci.cancel();
                return;
            }
            if (this.anvil$activeTasks.compareAndSet(cur, cur + 1)) {
                this.anvil$slotAcquired.set(Boolean.TRUE);
                return;
            }
        }
    }

    @Inject(method = "runTask()V", at = @At("RETURN"))
    private void anvil$releaseThreadSlot(CallbackInfo ci) {
        if (!Boolean.TRUE.equals(this.anvil$slotAcquired.get())) {
            return;
        }
        this.anvil$slotAcquired.set(Boolean.FALSE);
        this.anvil$activeTasks.decrementAndGet();
        if (!this.closed && !this.isQueueEmpty()) {
            this.executor.execute(this::runTask);
        }
    }
}
