package dev.itsuki.anvil.mixin.lightredstone;

import dev.itsuki.anvil.lightredstone.AnvilPalettedContainerLightAccess;
import dev.itsuki.anvil.lightredstone.AnvilTrackedLightSection;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunkSection.class)
public abstract class LevelChunkSectionMixin implements AnvilTrackedLightSection {
    @Shadow
    @Final
    private PalettedContainer<BlockState> states;

    @Shadow
    public abstract boolean hasOnlyAir();

    @Shadow
    public abstract boolean maybeHas(java.util.function.Predicate<BlockState> predicate);

    @Unique
    private byte[] anvil$lightProps;

    @Unique
    private byte anvil$partialState;

    @Unique
    private int anvil$lightMutationEpoch;

    @Inject(
        method = "setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;",
        at = @At("RETURN")
    )
    private void anvil$onSetBlockState(
        int x,
        int y,
        int z,
        BlockState state,
        boolean checked,
        CallbackInfoReturnable<BlockState> cir
    ) {
        if (!ModuleRegistry.global().isModuleNativeActive(AnvilModuleId.LIGHTING_REDSTONE)) {
            if (this.anvil$lightProps != null || this.anvil$partialState != 0) {
                this.anvil$lightProps = null;
                this.anvil$partialState = 0;
                this.anvil$lightMutationEpoch++;
            }
            return;
        }
        this.anvil$lightMutationEpoch++;
        if (AnvilTrackedLightSection.isPartialLightOccluder(state)) {
            this.anvil$partialState = 2;
            this.anvil$lightProps = null;
            return;
        }
        byte[] props = this.anvil$lightProps;
        if (props != null) {
            props[(y << 8) | (z << 4) | x] = AnvilTrackedLightSection.packLightProps(state);
        }
        if (this.anvil$partialState == 2) {
            BlockState previous = cir.getReturnValue();
            if (previous != null && AnvilTrackedLightSection.isPartialLightOccluder(previous)) {
                this.anvil$partialState = 0;
            }
        }
    }

    @Inject(method = "read(Lnet/minecraft/network/FriendlyByteBuf;)V", at = @At("RETURN"))
    private void anvil$onRead(FriendlyByteBuf buf, CallbackInfo ci) {
        this.anvil$lightProps = null;
        this.anvil$partialState = 0;
        this.anvil$lightMutationEpoch++;
    }

    @Inject(method = "recalcBlockCounts()V", at = @At("RETURN"))
    private void anvil$onRecalcBlockCounts(CallbackInfo ci) {
        this.anvil$lightProps = null;
        this.anvil$partialState = 0;
        this.anvil$lightMutationEpoch++;
    }

    @Override
    public int anvilClassifyAndPrepareProps() {
        if (this.hasOnlyAir()) {
            this.anvil$partialState = 1;
            return CLASSIFY_ALL_AIR;
        }
        if (this.anvil$partialState == 2) {
            return CLASSIFY_PARTIAL_OCCLUDER;
        }
        if (this.anvil$partialState == 1 && this.anvil$lightProps != null) {
            return CLASSIFY_READY_PROPS;
        }

        boolean checkVoxelsForPartial =
            this.anvil$partialState == 0 && this.maybeHas(AnvilTrackedLightSection::isPartialLightOccluder);
        byte[] props = new byte[4096];
        PalettedContainer<BlockState> container = this.states;
        int fastResult = AnvilPalettedContainerLightAccess.fillLightProps(container, props, checkVoxelsForPartial);
        if (fastResult == CLASSIFY_PARTIAL_OCCLUDER) {
            this.anvil$partialState = 2;
            this.anvil$lightProps = null;
            return CLASSIFY_PARTIAL_OCCLUDER;
        }
        if (fastResult == CLASSIFY_READY_PROPS) {
            this.anvil$partialState = 1;
            this.anvil$lightProps = props;
            return CLASSIFY_READY_PROPS;
        }
        int idx = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState st = container.get(x, y, z);
                    if (checkVoxelsForPartial && AnvilTrackedLightSection.isPartialLightOccluder(st)) {
                        this.anvil$partialState = 2;
                        this.anvil$lightProps = null;
                        return CLASSIFY_PARTIAL_OCCLUDER;
                    }
                    props[idx++] = AnvilTrackedLightSection.packLightProps(st);
                }
            }
        }
        this.anvil$partialState = 1;
        this.anvil$lightProps = props;
        return CLASSIFY_READY_PROPS;
    }

    @Override
    public byte[] anvilLightPropsArray() {
        return this.anvil$lightProps;
    }

    @Override
    public int anvilLightMutationEpoch() {
        return this.anvil$lightMutationEpoch;
    }
}
