package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.config.AnvilConfig;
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
    private static final AtomicInteger ANVIL$ACTIVE_TASKS = new AtomicInteger();

    @Unique
    private static final ThreadLocal<Boolean> ANVIL$SLOT_ACQUIRED = ThreadLocal.withInitial(() -> Boolean.FALSE);

    @Inject(method = "runTask()V", at = @At("HEAD"), cancellable = true)
    private void anvil$acquireThreadSlot(CallbackInfo ci) {
        int cap = AnvilConfig.resolveChunkUpdateThreads(
            AnvilConfigHolder.get().chunkUpdateThreads(),
            Runtime.getRuntime().availableProcessors()
        );
        if (cap <= 0) {
            ANVIL$SLOT_ACQUIRED.set(Boolean.FALSE);
            return;
        }
        while (true) {
            int cur = ANVIL$ACTIVE_TASKS.get();
            if (cur >= cap) {
                ANVIL$SLOT_ACQUIRED.set(Boolean.FALSE);
                ci.cancel();
                return;
            }
            if (ANVIL$ACTIVE_TASKS.compareAndSet(cur, cur + 1)) {
                ANVIL$SLOT_ACQUIRED.set(Boolean.TRUE);
                return;
            }
        }
    }

    @Inject(method = "runTask()V", at = @At("RETURN"))
    private void anvil$releaseThreadSlot(CallbackInfo ci) {
        if (!Boolean.TRUE.equals(ANVIL$SLOT_ACQUIRED.get())) {
            return;
        }
        ANVIL$SLOT_ACQUIRED.set(Boolean.FALSE);
        ANVIL$ACTIVE_TASKS.decrementAndGet();
        if (!this.closed && !this.isQueueEmpty()) {
            this.executor.execute(this::runTask);
        }
    }
}
