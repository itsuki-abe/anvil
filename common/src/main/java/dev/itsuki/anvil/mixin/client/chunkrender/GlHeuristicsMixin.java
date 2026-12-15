package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.HintsAndWorkarounds;
import com.mojang.renderpearl.backend.opengl.GlHeuristics;
import java.util.Set;
import org.lwjgl.opengl.GLCapabilities;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GlHeuristics.class)
public abstract class GlHeuristicsMixin {
    @Shadow
    @Final
    private boolean isGlOnDx12;

    @Shadow
    @Final
    private boolean couldBeIntelGen7;

    @Inject(method = "createDeviceInfo", at = @At("RETURN"), cancellable = true)
    private void anvil$enableMesaMultiDrawIndirect(
        GLCapabilities caps,
        int maxTextureSize,
        Set<String> extensions,
        CallbackInfoReturnable<DeviceInfo> cir
    ) {
        DeviceInfo info = cir.getReturnValue();
        if (info == null) {
            return;
        }
        HintsAndWorkarounds hints = info.hintsAndWorkarounds();
        if (!hints.multiDrawIndirectHasKnownIssues()) {
            return;
        }
        if (this.isGlOnDx12 || this.couldBeIntelGen7) {
            return;
        }
        String driver = info.driverInfo();
        if (driver == null || !driver.contains("Mesa")) {
            return;
        }
        if (info.limits().maxDrawIndirectDrawCount() <= 1 || !info.features().nonZeroFirstInstance()) {
            return;
        }
        HintsAndWorkarounds fixedHints = new HintsAndWorkarounds(
            hints.writeToBufferIsSlow(),
            hints.anisotropyHasKnownIssues(),
            hints.isExplicitDepthRequired(),
            false
        );
        cir.setReturnValue(new DeviceInfo(
            info.name(),
            info.vendorName(),
            info.driverInfo(),
            info.isZZeroToOne(),
            info.backendName(),
            info.timestampPeriod(),
            info.limits(),
            info.features(),
            info.underlyingExtensions(),
            fixedHints,
            info.type()
        ));
    }
}
