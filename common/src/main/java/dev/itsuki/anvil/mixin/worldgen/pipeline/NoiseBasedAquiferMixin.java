package dev.itsuki.anvil.mixin.worldgen.pipeline;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.worldgen.pipeline.AquiferLayouts;
import dev.itsuki.anvil.worldgen.pipeline.AquiferNative;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import org.apache.commons.lang3.mutable.MutableDouble;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Aquifer.NoiseBasedAquifer.class)
public abstract class NoiseBasedAquiferMixin {
    @Shadow
    @Final
    private static double FLOWING_UPDATE_SIMULARITY;

    @Shadow
    @Final
    private PositionalRandomFactory positionalRandomFactory;

    @Shadow
    @Final
    private Aquifer.FluidPicker globalFluidPicker;

    @Shadow
    private boolean shouldScheduleFluidUpdate;

    @Shadow
    @Final
    private int skipSamplingAboveY;

    @Shadow
    @Final
    private int minGridX;

    @Shadow
    @Final
    private int minGridY;

    @Shadow
    @Final
    private int minGridZ;

    @Shadow
    @Final
    private int gridSizeX;

    @Shadow
    @Final
    private int gridSizeZ;

    @Shadow
    @Final
    private long[] aquiferLocationCache;

    @Shadow
    private int getIndex(int gx, int gy, int gz) {
        throw new AssertionError();
    }

    @Shadow
    private static int gridX(int x) {
        throw new AssertionError();
    }

    @Shadow
    private static int gridY(int y) {
        throw new AssertionError();
    }

    @Shadow
    private static int gridZ(int z) {
        throw new AssertionError();
    }

    @Shadow
    private static int fromGridX(int gx, int offset) {
        throw new AssertionError();
    }

    @Shadow
    private static int fromGridY(int gy, int offset) {
        throw new AssertionError();
    }

    @Shadow
    private static int fromGridZ(int gz, int offset) {
        throw new AssertionError();
    }

    @Shadow
    private Aquifer.FluidStatus getAquiferStatus(int index) {
        throw new AssertionError();
    }

    @Shadow
    private double calculatePressure(
        int x,
        int y,
        int z,
        MutableDouble mutableDouble,
        Aquifer.FluidStatus first,
        Aquifer.FluidStatus second
    ) {
        throw new AssertionError();
    }

    @Unique
    public AquiferNative.Nearest4 anvil$tryFindNearest4Native(AquiferNative api, int x, int y, int z) {
        if (api == null || !AnvilConfigHolder.get().nativeAquifer()) {
            return null;
        }
        int denom = this.gridSizeX * this.gridSizeZ;
        if (denom <= 0) {
            return null;
        }
        int gridSizeY = this.aquiferLocationCache.length / denom;
        return api.findNearest4(
            this.minGridX,
            this.minGridY,
            this.minGridZ,
            this.gridSizeX,
            gridSizeY,
            this.gridSizeZ,
            this.aquiferLocationCache,
            x,
            y,
            z,
            AquiferLayouts.ANVIL_AQUIFER_FAULT_NONE
        );
    }

    @Inject(method = "computeSubstance", at = @At("HEAD"), cancellable = true)
    private void anvil$computeSubstanceNative(
        int x,
        int y,
        int z,
        double substance,
        CallbackInfoReturnable<BlockState> cir
    ) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.WORLDGEN_IO) || !AnvilConfigHolder.get().nativeAquifer()) {
            return;
        }
        AquiferNative api = AquiferNative.global();
        if (api == null) {
            return;
        }
        if (substance > 0.0D) {
            this.shouldScheduleFluidUpdate = false;
            cir.setReturnValue(NoiseColumn.SOLID);
            return;
        }
        Aquifer.FluidStatus globalFluid = this.globalFluidPicker.computeFluid(x, y, z);
        if (y > this.skipSamplingAboveY) {
            this.shouldScheduleFluidUpdate = false;
            cir.setReturnValue(globalFluid.at(y));
            return;
        }
        if (globalFluid.at(y).is(Blocks.LAVA)) {
            this.shouldScheduleFluidUpdate = false;
            cir.setReturnValue(SharedConstants.DEBUG_DISABLE_FLUID_GENERATION ? Blocks.AIR.defaultBlockState() : Blocks.LAVA.defaultBlockState());
            return;
        }

        int baseGx = gridX(x - 5);
        int baseGy = gridY(y + 1);
        int baseGz = gridZ(z - 5);
        for (int dx = 0; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = 0; dz <= 1; dz++) {
                    int gx = baseGx + dx;
                    int gy = baseGy + dy;
                    int gz = baseGz + dz;
                    int idx = this.getIndex(gx, gy, gz);
                    if (this.aquiferLocationCache[idx] == Long.MAX_VALUE) {
                        RandomSource rng = this.positionalRandomFactory.at(gx, gy, gz);
                        this.aquiferLocationCache[idx] = BlockPos.asLong(
                            fromGridX(gx, rng.nextInt(10)),
                            fromGridY(gy, rng.nextInt(9)),
                            fromGridZ(gz, rng.nextInt(10))
                        );
                    }
                }
            }
        }

        AquiferNative.Nearest4 nearest = this.anvil$tryFindNearest4Native(api, x, y, z);
        if (nearest == null) {
            return;
        }

        Aquifer.FluidStatus status1 = this.getAquiferStatus(nearest.idx1());
        double sim12 = nearest.sim12();
        BlockState state1 = status1.at(y);
        BlockState result = SharedConstants.DEBUG_DISABLE_FLUID_GENERATION ? Blocks.AIR.defaultBlockState() : state1;
        if (sim12 <= 0.0D) {
            if (sim12 >= FLOWING_UPDATE_SIMULARITY) {
                Aquifer.FluidStatus status2 = this.getAquiferStatus(nearest.idx2());
                this.shouldScheduleFluidUpdate = !status1.equals(status2);
            } else {
                this.shouldScheduleFluidUpdate = false;
            }
            cir.setReturnValue(result);
            return;
        }
        if (state1.is(Blocks.WATER) && this.globalFluidPicker.computeFluid(x, y - 1, z).at(y - 1).is(Blocks.LAVA)) {
            this.shouldScheduleFluidUpdate = true;
            cir.setReturnValue(result);
            return;
        }

        MutableDouble barrierCache = new MutableDouble(Double.NaN);
        Aquifer.FluidStatus status2 = this.getAquiferStatus(nearest.idx2());
        double p12 = sim12 * this.calculatePressure(x, y, z, barrierCache, status1, status2);
        if (substance + p12 > 0.0D) {
            this.shouldScheduleFluidUpdate = false;
            cir.setReturnValue(NoiseColumn.SOLID);
            return;
        }

        Aquifer.FluidStatus status3 = this.getAquiferStatus(nearest.idx3());
        double sim13 = nearest.sim13();
        if (sim13 > 0.0D) {
            double p13 = sim12 * sim13 * this.calculatePressure(x, y, z, barrierCache, status1, status3);
            if (substance + p13 > 0.0D) {
                this.shouldScheduleFluidUpdate = false;
                cir.setReturnValue(NoiseColumn.SOLID);
                return;
            }
        }

        double sim23 = nearest.sim23();
        if (sim23 > 0.0D) {
            double p23 = sim12 * sim23 * this.calculatePressure(x, y, z, barrierCache, status2, status3);
            if (substance + p23 > 0.0D) {
                this.shouldScheduleFluidUpdate = false;
                cir.setReturnValue(NoiseColumn.SOLID);
                return;
            }
        }

        boolean diff12 = !status1.equals(status2);
        boolean diff23 = sim23 >= FLOWING_UPDATE_SIMULARITY && !status2.equals(status3);
        boolean diff13 = sim13 >= FLOWING_UPDATE_SIMULARITY && !status1.equals(status3);
        if (diff12 || diff23 || diff13) {
            this.shouldScheduleFluidUpdate = true;
        } else {
            this.shouldScheduleFluidUpdate = sim13 >= FLOWING_UPDATE_SIMULARITY
                && nearest.sim14() >= FLOWING_UPDATE_SIMULARITY
                && !status1.equals(this.getAquiferStatus(nearest.idx4()));
        }
        cir.setReturnValue(result);
    }
}
