package dev.itsuki.anvil.mixin.client.batch;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Transparency;
import dev.itsuki.anvil.client.batch.AnvilBatchPacker;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(NativeImage.class)
public abstract class NativeImageMixin {
    @Shadow
    @Final
    private NativeImage.Format format;

    @Shadow
    @Final
    private int width;

    @Shadow
    @Final
    private int height;

    @Shadow
    private long pixels;

    @Shadow
    private void checkAllocated() {}

    @Inject(method = "computeTransparency(IIII)Lcom/mojang/blaze3d/platform/Transparency;", at = @At("HEAD"), cancellable = true)
    private void anvil$computeTransparency(
        int x0,
        int y0,
        int x1,
        int y1,
        CallbackInfoReturnable<Transparency> cir
    ) {
        if (!AnvilBatchPacker.isBatchImmediateActive()) {
            return;
        }
        this.checkAllocated();
        if (this.format != NativeImage.Format.RGBA) {
            cir.setReturnValue(Transparency.NONE);
            return;
        }
        if (x0 < 0 || y0 < 0 || x1 > this.width || y1 > this.height) {
            return;
        }
        if ((long) this.width * (long) this.height * 4L > 2147483647L) {
            return;
        }
        Transparency result = AnvilBatchPacker.computeTransparencyRuntime(
            this.pixels,
            this.width,
            this.height,
            x0,
            y0,
            x1,
            y1
        );
        if (result != null) {
            cir.setReturnValue(result);
        }
    }

    @Inject(method = "getPixels()[I", at = @At("HEAD"), cancellable = true)
    private void anvil$getPixels(CallbackInfoReturnable<int[]> cir) {
        if (!AnvilBatchPacker.isBatchImmediateActive()) {
            return;
        }
        if (this.format != NativeImage.Format.RGBA || this.pixels == 0L) {
            return;
        }
        long count = (long) this.width * (long) this.height;
        if (count < 0L || count > 536870911L) {
            return;
        }
        int[] copied = AnvilBatchPacker.abgrToArgbCopyRuntime(this.pixels, (int) count);
        if (copied != null) {
            cir.setReturnValue(copied);
        }
    }

    @Inject(method = "fillRect(IIIII)V", at = @At("HEAD"), cancellable = true)
    private void anvil$fillRect(int x, int y, int rectW, int rectH, int colorArgb, CallbackInfo ci) {
        if (!AnvilBatchPacker.isBatchImmediateActive()) {
            return;
        }
        if (this.format != NativeImage.Format.RGBA || this.pixels == 0L) {
            return;
        }
        if (rectW <= 0 || rectH <= 0 || x < 0 || y < 0) {
            return;
        }
        long x1 = (long) x + (long) rectW;
        long y1 = (long) y + (long) rectH;
        if (x1 > (long) this.width || y1 > (long) this.height) {
            return;
        }
        if (AnvilBatchPacker.fillRectRuntime(
            this.pixels,
            this.width,
            this.height,
            x,
            y,
            (int) x1,
            (int) y1,
            colorArgb
        )) {
            ci.cancel();
        }
    }
}
