package dev.itsuki.anvil.client.culling;

import java.util.List;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.CameraRenderState;

public interface AnvilSectionOcclusionGraphAccess {
    void anvil$benchmarkStepFullGraphAndFrustum(
        CameraRenderState camera,
        Frustum frustum,
        List<SectionRenderDispatcher.RenderSection> visibleSections,
        List<SectionRenderDispatcher.RenderSection> nearbySections
    );

    void anvil$onFrustumCaptureActivated();

    void anvil$onFrustumCaptureCleared();

    default void anvil$markFrustumUpdateNeeded() {}
}
