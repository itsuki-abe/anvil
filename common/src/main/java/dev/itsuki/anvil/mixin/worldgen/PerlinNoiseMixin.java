package dev.itsuki.anvil.mixin.worldgen;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.worldgen.AnvilPerlinVolumeBridge;
import dev.itsuki.anvil.worldgen.WorldgenLayouts;
import dev.itsuki.anvil.worldgen.WorldgenScratchPool;
import java.lang.foreign.MemorySegment;
import net.minecraft.SharedConstants;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PerlinNoise.class)
public abstract class PerlinNoiseMixin {
    @Unique
    private volatile MemorySegment anvil$permsSegment;

    @Unique
    private MemorySegment anvil$resolvePermsSegment(GradientNoiseAccessor accessor) {
        MemorySegment seg = this.anvil$permsSegment;
        if (seg != null) {
            return seg;
        }
        synchronized (this) {
            seg = this.anvil$permsSegment;
            if (seg == null) {
                byte[] perms = accessor.anvilGetPerms();
                if (perms == null || perms.length < WorldgenLayouts.PERMS_BYTE_LENGTH) {
                    return null;
                }
                seg = WorldgenScratchPool.allocateImmutablePermsSegment(perms);
                this.anvil$permsSegment = seg;
            }
            return seg;
        }
    }

    @Inject(
        method = "addToVolume(Lnet/minecraft/world/level/levelgen/densityfunction/DensityBuffer;Lnet/minecraft/world/level/levelgen/densityfunction/DensityVolume;DDF)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$addToVolumeNative(
        DensityBuffer buffer,
        DensityVolume volume,
        double xzScale,
        double yScale,
        float amplitude,
        CallbackInfo ci
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.WORLDGEN_IO)) {
            return;
        }
        if (SharedConstants.DEBUG_ENABLE_FARLANDS) {
            return;
        }
        if (((Object) this).getClass() != PerlinNoise.class) {
            return;
        }
        if (buffer == null || volume == null || volume.size() < AnvilPerlinVolumeBridge.MIN_MIXIN_VOLUME_CELLS) {
            return;
        }
        GradientNoiseAccessor accessor = (GradientNoiseAccessor) this;
        MemorySegment permsSeg = anvil$resolvePermsSegment(accessor);
        if (permsSeg == null) {
            return;
        }
        if (AnvilPerlinVolumeBridge.tryAddToVolumeRuntime(
            permsSeg,
            accessor.anvilGetOffsetX(),
            accessor.anvilGetOffsetY(),
            accessor.anvilGetOffsetZ(),
            buffer,
            volume,
            xzScale,
            yScale,
            amplitude,
            AnvilPerlinVolumeBridge.currentFaultMode()
        )) {
            ci.cancel();
        }
    }
}
