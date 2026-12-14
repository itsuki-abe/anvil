package dev.itsuki.anvil.client.culling;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.LevelRenderState;

public interface AnvilLevelExtractorCullAccess {
    void anvil$extractEntitiesAndBlockEntities(
        Camera camera,
        Frustum frustum,
        DeltaTracker deltaTracker,
        float partialTick,
        LevelRenderState targetState
    );
}
