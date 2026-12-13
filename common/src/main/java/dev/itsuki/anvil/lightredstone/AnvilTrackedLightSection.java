package dev.itsuki.anvil.lightredstone;

import net.minecraft.world.level.block.state.BlockState;

public interface AnvilTrackedLightSection {
    int CLASSIFY_PARTIAL_OCCLUDER = -1;
    int CLASSIFY_ALL_AIR = 0;
    int CLASSIFY_READY_PROPS = 1;

    int anvilClassifyAndPrepareProps();

    byte[] anvilLightPropsArray();

    int anvilLightMutationEpoch();

    static boolean isPartialLightOccluder(BlockState state) {
        return state.canOcclude() && state.useShapeForLightOcclusion();
    }

    static byte packLightProps(BlockState state) {
        int opacity = Math.min(15, Math.max(1, state.getLightDampening()));
        int emission = Math.min(15, Math.max(0, state.getLightEmission()));
        return (byte) ((emission << 4) | opacity);
    }
}
