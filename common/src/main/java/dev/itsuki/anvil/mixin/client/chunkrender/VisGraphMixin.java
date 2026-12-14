package dev.itsuki.anvil.mixin.client.chunkrender;

import dev.itsuki.anvil.client.chunkrender.AnvilChunkRenderBridge;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(VisGraph.class)
public abstract class VisGraphMixin {
    @Unique
    private final long[] anvil$words = new long[64];

    @Unique
    private boolean anvil$hasDuplicateOpaque;

    @Inject(method = "setOpaque", at = @At("TAIL"))
    private void anvil$recordOpaqueBit(BlockPos pos, CallbackInfo ci) {
        int idx = (pos.getX() & 15) | ((pos.getZ() & 15) << 4) | ((pos.getY() & 15) << 8);
        int w = idx >>> 6;
        long bit = 1L << (idx & 63);
        long prev = this.anvil$words[w];
        if ((prev & bit) != 0L) {
            this.anvil$hasDuplicateOpaque = true;
        } else {
            this.anvil$words[w] = prev | bit;
        }
    }

    @Inject(method = "resolve", at = @At("HEAD"), cancellable = true)
    private void anvil$resolveBitboard(CallbackInfoReturnable<VisibilitySet> cir) {
        if (this.anvil$hasDuplicateOpaque) {
            return;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER)) {
            return;
        }
        long mask = AnvilChunkRenderBridge.tryResolveVisGraphMaskRuntime(this.anvil$words);
        if (mask < 0L) {
            return;
        }
        VisibilitySet out = new VisibilitySet();
        AnvilChunkRenderBridge.materializeVisibilitySet(
            mask,
            ((VisibilitySetAccessor) out).anvil$data(),
            out
        );
        cir.setReturnValue(out);
    }
}
