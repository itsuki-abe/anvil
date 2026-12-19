package dev.itsuki.anvil.mixin.client.culling;

import dev.itsuki.anvil.client.culling.AnvilSectionGraphBridge;
import dev.itsuki.anvil.client.chunkrender.AnvilRenderSectionEpochs;
import dev.itsuki.anvil.client.culling.AnvilSectionOcclusionGraphAccess;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Octree;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.ChunkLoadingRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionOcclusionGraph.class)
public abstract class SectionOcclusionGraphMixin implements AnvilSectionOcclusionGraphAccess {
    @Shadow
    private boolean needsFullUpdate;

    @Shadow
    private Future<?> fullUpdateTask;

    @Shadow
    private ViewArea viewArea;

    @Shadow
    @Final
    private AtomicBoolean needsFrustumUpdate;

    @Shadow
    @Final
    private LongOpenHashSet emptySections;

    @Shadow
    @Final
    private LongOpenHashSet loadedChunks;

    @Shadow
    public abstract void invalidateIfNeeded(CameraRenderState camera, int fov);

    @Shadow
    public abstract void updateEmptySections(LongOpenHashSet added, LongOpenHashSet removed);

    @Shadow
    public abstract void updateLoadedChunks(LongOpenHashSet added, LongOpenHashSet removed);

    @Shadow
    public abstract void addSectionsInFrustum(
        Frustum frustum,
        List<SectionRenderDispatcher.RenderSection> visibleSections,
        List<SectionRenderDispatcher.RenderSection> nearbyVisibleSection
    );

    @Shadow
    private void scheduleFullUpdate(CameraRenderState camera) {
        throw new AssertionError();
    }

    @Unique
    private final AnvilSectionGraphBridge anvil$graphBridge = new AnvilSectionGraphBridge(this, this::anvil$markFrustumUpdateNeeded);

    @Unique
    private void anvil$syncRebuildVanillaGraph(CameraRenderState cameraState) {
        if (this.viewArea == null || cameraState == null) {
            return;
        }
        boolean wasNeedsFullUpdate = this.needsFullUpdate;
        Future<?> pending = this.fullUpdateTask;
        if (pending != null) {
            try {
                pending.get();
            } catch (Exception ignored) {
            }
            this.fullUpdateTask = null;
        }
        this.scheduleFullUpdate(cameraState);
        Future<?> scheduled = this.fullUpdateTask;
        if (scheduled != null) {
            try {
                scheduled.get();
            } catch (Exception ignored) {
            }
            this.fullUpdateTask = null;
        }
        if (wasNeedsFullUpdate && this.loadedChunks.isEmpty()) {
            this.needsFullUpdate = true;
        }
    }

    @Inject(method = "waitAndReset", at = @At("RETURN"))
    private void anvil$onWaitAndReset(ViewArea area, CallbackInfo ci) {
        this.anvil$graphBridge.bindViewArea(
            area,
            ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)
        );
    }

    @Inject(method = "invalidate", at = @At("RETURN"))
    private void anvil$onInvalidate(CallbackInfo ci) {
        if (this.anvil$graphBridge.isFrustumCaptured() || this.anvil$graphBridge.isGraphCacheValid()) {
            this.anvil$graphBridge.markGraphDirty();
        } else {
            this.anvil$graphBridge.markForceSyncRebuild();
        }
        if (this.anvil$graphBridge.isManagingNativeGraph() || this.anvil$graphBridge.isFrustumCaptured()) {
            this.anvil$graphBridge.markVanillaGraphDirty();
        }
    }

    @Inject(method = "expectedChunks", at = @At("HEAD"), cancellable = true)
    private void anvil$expectedChunks(CallbackInfoReturnable<LongCollection> cir) {
        if (ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)
            && this.anvil$graphBridge.isManagingNativeGraph()) {
            cir.setReturnValue(this.anvil$graphBridge.expectedChunks());
        }
    }

    @Inject(method = "consumeFrustumUpdate", at = @At("HEAD"), cancellable = true)
    private void anvil$consumeFrustumUpdate(CallbackInfoReturnable<Boolean> cir) {
        boolean nativeActive = ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
        if (this.anvil$graphBridge.checkModeOrFaultChanged(nativeActive)) {
            this.needsFullUpdate = true;
            this.needsFrustumUpdate.set(false);
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "schedulePropagationFrom", at = @At("HEAD"), cancellable = true)
    private void anvil$schedulePropagationFrom(SectionRenderDispatcher.RenderSection section, CallbackInfo ci) {
        if (ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)
            && (this.anvil$graphBridge.isManagingNativeGraph() || this.anvil$graphBridge.isFrustumCaptured())) {
            this.anvil$graphBridge.markPropagationDirty();
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.levelRenderer != null) {
                mc.levelRenderer.removeTransientBlocksInSection(
                    section.getSectionNode(),
                    section.getSectionMesh().getCompileTaskStartTime()
                );
            }
            ci.cancel();
        }
    }

    @Inject(method = "update", at = @At("HEAD"), cancellable = true)
    private void anvil$update(
        CameraRenderState camera,
        int fov,
        ChunkLoadingRenderState chunkLoadingRenderState,
        CallbackInfo ci
    ) {
        boolean nativeActive = ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
        boolean loadingChanged = !chunkLoadingRenderState.addedLoadedChunks.isEmpty()
            || !chunkLoadingRenderState.removedLoadedChunks.isEmpty()
            || !chunkLoadingRenderState.addedEmptySections.isEmpty()
            || !chunkLoadingRenderState.removedEmptySections.isEmpty()
            || !chunkLoadingRenderState.loadedExpectedChunks.isEmpty();
        if (camera != null && camera.isFrustumCaptured) {
            if (!this.anvil$graphBridge.isFrustumCaptured()) {
                this.anvil$onFrustumCaptureActivated();
            }
            if (this.anvil$graphBridge.beginCapturedUpdate(
                this.viewArea,
                camera,
                nativeActive,
                loadingChanged || this.needsFullUpdate
            )) {
                this.updateLoadedChunks(
                    chunkLoadingRenderState.addedLoadedChunks,
                    chunkLoadingRenderState.removedLoadedChunks
                );
                this.updateEmptySections(
                    chunkLoadingRenderState.addedEmptySections,
                    chunkLoadingRenderState.removedEmptySections
                );
                if (loadingChanged) {
                    this.anvil$graphBridge.recordLoadingDeltas(
                        chunkLoadingRenderState.addedLoadedChunks,
                        chunkLoadingRenderState.removedLoadedChunks,
                        chunkLoadingRenderState.addedEmptySections,
                        chunkLoadingRenderState.removedEmptySections
                    );
                    this.anvil$graphBridge.markLoadingChanged();
                }
                ci.cancel();
            }
            return;
        }
        if (this.anvil$graphBridge.isFrustumCaptured()) {
            this.anvil$onFrustumCaptureCleared();
        }
        if (!this.anvil$graphBridge.beginUpdate(this.viewArea, camera, nativeActive)) {
            if (this.anvil$graphBridge.isVanillaGraphSyncNeeded()) {
                this.needsFullUpdate = true;
                this.needsFrustumUpdate.set(true);
            }
            return;
        }
        this.updateLoadedChunks(chunkLoadingRenderState.addedLoadedChunks, chunkLoadingRenderState.removedLoadedChunks);
        this.updateEmptySections(chunkLoadingRenderState.addedEmptySections, chunkLoadingRenderState.removedEmptySections);
        this.invalidateIfNeeded(camera, fov);
        boolean changed = this.needsFullUpdate
            || this.anvil$graphBridge.consumePropagationDirty()
            || loadingChanged;
        if (loadingChanged) {
            this.anvil$graphBridge.recordLoadingDeltas(
                chunkLoadingRenderState.addedLoadedChunks,
                chunkLoadingRenderState.removedLoadedChunks,
                chunkLoadingRenderState.addedEmptySections,
                chunkLoadingRenderState.removedEmptySections
            );
            this.anvil$graphBridge.markLoadingChanged();
        }
        if (changed) {
            this.anvil$graphBridge.markGraphDirty();
            this.anvil$graphBridge.markVanillaGraphDirty();
            this.needsFullUpdate = false;
            this.needsFrustumUpdate.set(true);
        }
        ci.cancel();
    }

    @Inject(method = "addSectionsInFrustum", at = @At("RETURN"))
    private void anvil$onAddSectionsInFrustumReturn(
        Frustum frustum,
        List<SectionRenderDispatcher.RenderSection> visibleSections,
        List<SectionRenderDispatcher.RenderSection> nearbyVisibleSection,
        CallbackInfo ci
    ) {
        AnvilRenderSectionEpochs.markVisibleGraphHookActive();
        AnvilRenderSectionEpochs.bumpVisibleGraphEpoch();
    }

    @Inject(method = "addSectionsInFrustum", at = @At("HEAD"), cancellable = true)
    private void anvil$addSectionsInFrustum(
        Frustum frustum,
        List<SectionRenderDispatcher.RenderSection> visibleSections,
        List<SectionRenderDispatcher.RenderSection> nearbyVisibleSection,
        CallbackInfo ci
    ) {
        if (this.anvil$graphBridge.isFrustumCaptured()) {
            if (this.anvil$isLiveMainCameraCaptured()) {
                this.anvil$syncVanillaGraphForDebug();
                return;
            }
            this.anvil$onFrustumCaptureCleared();
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)) {
            if (this.anvil$graphBridge.consumeVanillaGraphSync()) {
                this.anvil$syncRebuildVanillaGraph(this.anvil$graphBridge.buildFallbackCameraState());
            }
            return;
        }
        FrustumAccessor acc = (FrustumAccessor) frustum;
        if (this.anvil$graphBridge.tryTraverseAndPopulate(
            this.viewArea,
            this.loadedChunks,
            this.emptySections,
            frustum,
            acc.anvil$getMatrix(),
            acc.anvil$getViewVector(),
            visibleSections,
            nearbyVisibleSection
        )) {
            AnvilRenderSectionEpochs.markVisibleGraphHookActive();
            ci.cancel();
            return;
        }
        if (this.anvil$graphBridge.consumeVanillaGraphSync()) {
            this.anvil$syncRebuildVanillaGraph(this.anvil$graphBridge.buildFallbackCameraState());
        }
    }

    @Unique
    private void anvil$syncVanillaGraphForDebug() {
        if (this.viewArea == null) {
            return;
        }
        CameraRenderState cameraState = this.anvil$graphBridge.consumeVanillaGraphSyncForDebug();
        if (cameraState == null) {
            return;
        }
        boolean managingNative = this.anvil$graphBridge.isManagingNativeGraph();
        boolean prevNeedsFullUpdate = this.needsFullUpdate;
        boolean prevNeedsFrustum = this.needsFrustumUpdate.get();
        this.anvil$syncRebuildVanillaGraph(cameraState);
        if (managingNative) {
            if (prevNeedsFullUpdate) {
                this.needsFullUpdate = true;
            }
            if (!prevNeedsFrustum) {
                this.needsFrustumUpdate.set(false);
            }
        }
    }

    @Inject(method = "getNode", at = @At("HEAD"))
    private void anvil$ensureDebugNodeState(
        SectionRenderDispatcher.RenderSection section,
        CallbackInfoReturnable<SectionOcclusionGraph.Node> cir
    ) {
        this.anvil$syncVanillaGraphForDebug();
    }

    @Inject(method = "getOctree", at = @At("HEAD"))
    private void anvil$ensureDebugOctreeState(CallbackInfoReturnable<Octree> cir) {
        this.anvil$syncVanillaGraphForDebug();
    }

    @Unique
    private boolean anvil$isLiveMainCameraCaptured() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null
            && mc.levelRenderer != null
            && mc.levelRenderer.sectionOcclusionGraph() == (Object) this
            && mc.gameRenderer != null
            && mc.gameRenderer.mainCamera().getCapturedFrustum() != null;
    }

    @Override
    public void anvil$onFrustumCaptureActivated() {
        if (this.anvil$graphBridge.isFrustumCaptured()) {
            return;
        }
        boolean nativeActive = ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
        if (this.viewArea == null
            || (!this.anvil$graphBridge.isManagingNativeGraph()
                && !nativeActive
                && !this.anvil$graphBridge.isVanillaGraphSyncNeeded())) {
            return;
        }
        if (this.anvil$graphBridge.hasCaptureBaseline()) {
            this.anvil$syncVanillaGraphForDebug();
        }
        this.anvil$graphBridge.enterFrustumCapture(this.needsFullUpdate);
    }

    @Override
    public void anvil$onFrustumCaptureCleared() {
        if (!this.anvil$graphBridge.isFrustumCaptured()) {
            return;
        }
        if (this.anvil$graphBridge.exitFrustumCapture()) {
            this.needsFullUpdate = true;
        }
        this.needsFrustumUpdate.set(true);
    }

    @Override
    public void anvil$benchmarkStepFullGraphAndFrustum(
        CameraRenderState camera,
        Frustum frustum,
        List<SectionRenderDispatcher.RenderSection> visibleSections,
        List<SectionRenderDispatcher.RenderSection> nearbySections
    ) {
        this.anvil$graphBridge.recordCameraSnapshot(camera);
        this.anvil$graphBridge.markForceSyncRebuild();
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)) {
            this.anvil$syncRebuildVanillaGraph(camera);
            this.anvil$graphBridge.consumeVanillaGraphSync();
        }
        this.addSectionsInFrustum(frustum, visibleSections, nearbySections);
    }

    @Unique
    private void anvil$markFrustumUpdateNeeded() {
        AtomicBoolean flag = this.needsFrustumUpdate;
        if (flag != null) {
            flag.set(true);
        }
    }
}
