package dev.itsuki.anvil.client.culling;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

public final class AnvilSectionGraphBridge implements AutoCloseable {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final double COORD_WORLD_LIMIT = 6.0e7D;
    private static final int MAX_SECTIONS_EXCLUSIVE = 1 << 29;

    private final AnvilSectionGraphBuffer buffer = new AnvilSectionGraphBuffer();
    private final AtomicBoolean propagationDirty = new AtomicBoolean(false);
    private final LongOpenHashSet expectedChunks = new LongOpenHashSet();

    private ViewArea boundViewArea;
    private SectionRenderDispatcher.RenderSection[] sectionsByIndex;

    private boolean hasCameraSnapshot;
    private double snapCamX;
    private double snapCamY;
    private double snapCamZ;
    private int snapCamBlockX;
    private int snapCamBlockY;
    private int snapCamBlockZ;
    private boolean snapSmartCull = true;
    private Frustum snapCullFrustum;

    private boolean hasLiveCamDuringCapture;
    private double liveCamX;
    private double liveCamY;
    private double liveCamZ;
    private int liveCamBlockX;
    private int liveCamBlockY;
    private int liveCamBlockZ;
    private boolean liveSmartCull = true;
    private Frustum liveCullFrustum;

    private volatile boolean managingNativeGraph;
    private volatile boolean vanillaGraphNeedsSync;
    private boolean hasLastVanillaSync;
    private boolean frustumCaptured;
    private boolean deferredDirtyWhileCaptured;
    private int lastVanillaSyncedCamBlockX;
    private int lastVanillaSyncedCamBlockY;
    private int lastVanillaSyncedCamBlockZ;
    private boolean lastVanillaSyncedSmartCull;
    private boolean lastDispatchNativeActive;
    private int lastObservedOcclusionFaultMode = CullingLayouts.ANVIL_OCCLUSION_FAULT_NONE;

    private static boolean isValidNativeCameraCoord(double x, double y, double z) {
        return Double.isFinite(x)
            && Double.isFinite(y)
            && Double.isFinite(z)
            && Math.abs(x) < COORD_WORLD_LIMIT
            && Math.abs(y) < COORD_WORLD_LIMIT
            && Math.abs(z) < COORD_WORLD_LIMIT;
    }

    static boolean canManageViewAndCamera(
        int totalSections,
        int viewDistance,
        int sectionCountY,
        int minSecY,
        int maxSecY,
        SectionPos centerPos,
        CameraRenderState camera
    ) {
        if (centerPos == null || camera == null || camera.pos == null || camera.blockPos == null) {
            return false;
        }
        if (totalSections <= 0
            || totalSections >= MAX_SECTIONS_EXCLUSIVE
            || viewDistance < 1
            || viewDistance > 128
            || sectionCountY <= 0
            || sectionCountY > 2048
            || maxSecY < minSecY) {
            return false;
        }
        long sizeXz = (long) viewDistance * 2L + 1L;
        if (sizeXz * sizeXz * (long) sectionCountY != (long) totalSections) {
            return false;
        }
        double cx = camera.pos.x;
        double cy = camera.pos.y;
        double cz = camera.pos.z;
        if (!isValidNativeCameraCoord(cx, cy, cz)) {
            return false;
        }
        if (camera.cullFrustum != null
            && !isValidNativeCameraCoord(
                camera.cullFrustum.getCamX(),
                camera.cullFrustum.getCamY(),
                camera.cullFrustum.getCamZ()
            )) {
            return false;
        }
        return SectionPos.blockToSectionCoord(cx) == centerPos.x()
            && SectionPos.blockToSectionCoord(cy) == centerPos.y()
            && SectionPos.blockToSectionCoord(cz) == centerPos.z();
    }

    void resetForViewAreaState(boolean hasViewArea, boolean nativeDispatchActive) {
        this.propagationDirty.set(false);
        this.expectedChunks.clear();
        this.hasCameraSnapshot = false;
        this.snapCullFrustum = null;
        this.hasLiveCamDuringCapture = false;
        this.liveCullFrustum = null;
        this.managingNativeGraph = false;
        this.hasLastVanillaSync = false;
        this.frustumCaptured = false;
        this.deferredDirtyWhileCaptured = false;
        this.vanillaGraphNeedsSync = hasViewArea && nativeDispatchActive;
        this.lastDispatchNativeActive = nativeDispatchActive;
        this.lastObservedOcclusionFaultMode = CullingNative.occlusionFaultMode();
    }

    public void bindViewArea(ViewArea viewArea, boolean nativeDispatchActive) {
        resetForViewAreaState(viewArea != null, nativeDispatchActive);
        this.boundViewArea = viewArea;
        if (viewArea == null) {
            this.sectionsByIndex = null;
            this.buffer.close();
            return;
        }
        int total = viewArea.size();
        SectionRenderDispatcher.RenderSection[] indexed = new SectionRenderDispatcher.RenderSection[total];
        viewArea.getSections().forEach(sec -> indexed[sec.index] = sec);
        this.sectionsByIndex = indexed;
        this.buffer.ensureCapacity(total);
    }

    public void recordCameraSnapshot(CameraRenderState camera) {
        if (camera == null || camera.pos == null || camera.blockPos == null) {
            return;
        }
        this.snapCamX = camera.pos.x;
        this.snapCamY = camera.pos.y;
        this.snapCamZ = camera.pos.z;
        this.snapCamBlockX = camera.blockPos.getX();
        this.snapCamBlockY = camera.blockPos.getY();
        this.snapCamBlockZ = camera.blockPos.getZ();
        this.snapSmartCull = camera.smartCull;
        this.snapCullFrustum = camera.cullFrustum;
        this.hasCameraSnapshot = true;
        this.hasLiveCamDuringCapture = false;
        this.liveCullFrustum = null;
    }

    public boolean hasCaptureBaseline() {
        return this.hasCameraSnapshot || this.managingNativeGraph;
    }

    public void enterFrustumCapture(boolean dirtyInput) {
        if (!this.frustumCaptured) {
            this.frustumCaptured = true;
            this.hasLiveCamDuringCapture = false;
            this.liveCullFrustum = null;
        }
        if (dirtyInput) {
            this.deferredDirtyWhileCaptured = true;
        }
    }

    public boolean exitFrustumCapture() {
        if (!this.frustumCaptured) {
            return false;
        }
        this.frustumCaptured = false;
        if (this.hasLiveCamDuringCapture) {
            this.snapCamX = this.liveCamX;
            this.snapCamY = this.liveCamY;
            this.snapCamZ = this.liveCamZ;
            this.snapCamBlockX = this.liveCamBlockX;
            this.snapCamBlockY = this.liveCamBlockY;
            this.snapCamBlockZ = this.liveCamBlockZ;
            this.snapSmartCull = this.liveSmartCull;
            this.snapCullFrustum = this.liveCullFrustum;
            this.hasCameraSnapshot = true;
            this.hasLiveCamDuringCapture = false;
            this.liveCullFrustum = null;
        }
        if (this.deferredDirtyWhileCaptured) {
            this.deferredDirtyWhileCaptured = false;
            this.propagationDirty.set(true);
            this.hasLastVanillaSync = false;
            this.vanillaGraphNeedsSync = true;
            return true;
        }
        if (this.hasCameraSnapshot) {
            noteNativeGraphCamera(
                this.snapCamBlockX,
                this.snapCamBlockY,
                this.snapCamBlockZ,
                this.snapSmartCull
            );
        }
        return false;
    }

    public boolean beginCapturedUpdate(
        ViewArea viewArea,
        CameraRenderState camera,
        boolean nativeDispatchActive,
        boolean dirtyInput
    ) {
        if (viewArea == null) {
            this.frustumCaptured = false;
            this.deferredDirtyWhileCaptured = false;
            this.hasLiveCamDuringCapture = false;
            this.liveCullFrustum = null;
            recordCameraSnapshot(camera);
            enterVanillaFallback();
            return false;
        }
        if (!this.managingNativeGraph && !nativeDispatchActive) {
            this.frustumCaptured = false;
            this.deferredDirtyWhileCaptured = false;
            this.hasLiveCamDuringCapture = false;
            this.liveCullFrustum = null;
            recordCameraSnapshot(camera);
            return false;
        }
        if (!this.hasCameraSnapshot) {
            recordCameraSnapshot(camera);
            if (!nativeDispatchActive
                || !canManageViewAndCamera(
                    viewArea.size(),
                    viewArea.getViewDistance(),
                    viewArea.sectionCount(),
                    viewArea.minSectionY(),
                    viewArea.maxSectionY(),
                    viewArea.getCameraSectionPos(),
                    camera
                )) {
                this.frustumCaptured = false;
                this.deferredDirtyWhileCaptured = false;
                enterVanillaFallback();
                return false;
            }
        } else if (camera != null && camera.blockPos != null) {
            if (camera.pos != null) {
                this.liveCamX = camera.pos.x;
                this.liveCamY = camera.pos.y;
                this.liveCamZ = camera.pos.z;
                this.liveCamBlockX = camera.blockPos.getX();
                this.liveCamBlockY = camera.blockPos.getY();
                this.liveCamBlockZ = camera.blockPos.getZ();
                this.liveSmartCull = camera.smartCull;
                this.liveCullFrustum = camera.cullFrustum;
                this.hasLiveCamDuringCapture = true;
            }
            if (camera.blockPos.getX() != this.snapCamBlockX
                || camera.blockPos.getY() != this.snapCamBlockY
                || camera.blockPos.getZ() != this.snapCamBlockZ
                || camera.smartCull != this.snapSmartCull) {
                this.deferredDirtyWhileCaptured = true;
            }
        }
        this.frustumCaptured = true;
        if (dirtyInput) {
            this.deferredDirtyWhileCaptured = true;
        }
        return true;
    }

    public boolean beginUpdate(ViewArea viewArea, CameraRenderState camera, boolean nativeDispatchActive) {
        if (viewArea == null) {
            exitFrustumCapture();
            recordCameraSnapshot(camera);
            enterVanillaFallback();
            return false;
        }
        return beginUpdateForGrid(
            viewArea.size(),
            viewArea.getViewDistance(),
            viewArea.sectionCount(),
            viewArea.minSectionY(),
            viewArea.maxSectionY(),
            viewArea.getCameraSectionPos(),
            camera,
            nativeDispatchActive
        );
    }

    boolean beginUpdateForGrid(
        int totalSections,
        int viewDistance,
        int sectionCountY,
        int minSecY,
        int maxSecY,
        SectionPos centerPos,
        CameraRenderState camera,
        boolean nativeDispatchActive
    ) {
        exitFrustumCapture();
        recordCameraSnapshot(camera);
        if (!nativeDispatchActive
            || !canManageViewAndCamera(
                totalSections,
                viewDistance,
                sectionCountY,
                minSecY,
                maxSecY,
                centerPos,
                camera
            )) {
            enterVanillaFallback();
            return false;
        }
        noteNativeGraphCamera(
            this.snapCamBlockX,
            this.snapCamBlockY,
            this.snapCamBlockZ,
            this.snapSmartCull
        );
        return true;
    }

    private void noteNativeGraphCamera(int camBlockX, int camBlockY, int camBlockZ, boolean smartCull) {
        if (this.frustumCaptured) {
            if (this.hasLastVanillaSync
                && (this.lastVanillaSyncedCamBlockX != camBlockX
                    || this.lastVanillaSyncedCamBlockY != camBlockY
                    || this.lastVanillaSyncedCamBlockZ != camBlockZ
                    || this.lastVanillaSyncedSmartCull != smartCull)) {
                this.deferredDirtyWhileCaptured = true;
            }
            return;
        }
        if (!this.hasLastVanillaSync
            || this.lastVanillaSyncedCamBlockX != camBlockX
            || this.lastVanillaSyncedCamBlockY != camBlockY
            || this.lastVanillaSyncedCamBlockZ != camBlockZ
            || this.lastVanillaSyncedSmartCull != smartCull) {
            this.vanillaGraphNeedsSync = true;
        }
    }

    private void enterVanillaFallback() {
        if (this.managingNativeGraph) {
            this.managingNativeGraph = false;
            this.hasLastVanillaSync = false;
            this.vanillaGraphNeedsSync = true;
        }
        if (this.propagationDirty.getAndSet(false)) {
            this.hasLastVanillaSync = false;
            this.vanillaGraphNeedsSync = true;
        }
        if (this.hasLastVanillaSync) {
            if (!this.hasCameraSnapshot
                || this.snapCamBlockX != this.lastVanillaSyncedCamBlockX
                || this.snapCamBlockY != this.lastVanillaSyncedCamBlockY
                || this.snapCamBlockZ != this.lastVanillaSyncedCamBlockZ
                || this.snapSmartCull != this.lastVanillaSyncedSmartCull) {
                this.vanillaGraphNeedsSync = true;
            }
            this.hasLastVanillaSync = false;
        }
        this.expectedChunks.clear();
    }

    public void markVanillaGraphDirty() {
        if (this.frustumCaptured) {
            this.deferredDirtyWhileCaptured = true;
            return;
        }
        this.hasLastVanillaSync = false;
        this.vanillaGraphNeedsSync = true;
    }

    public void markPropagationDirty() {
        this.propagationDirty.set(true);
        if (this.frustumCaptured) {
            this.deferredDirtyWhileCaptured = true;
            return;
        }
        this.hasLastVanillaSync = false;
        this.vanillaGraphNeedsSync = true;
    }

    public boolean consumePropagationDirty() {
        return this.propagationDirty.compareAndSet(true, false);
    }

    public boolean isManagingNativeGraph() {
        return managingNativeGraph;
    }

    public boolean isFrustumCaptured() {
        return frustumCaptured;
    }

    public boolean isVanillaGraphSyncNeeded() {
        return vanillaGraphNeedsSync;
    }

    public boolean consumeVanillaGraphSync() {
        boolean needed = this.vanillaGraphNeedsSync || this.managingNativeGraph;
        this.managingNativeGraph = false;
        this.vanillaGraphNeedsSync = false;
        this.hasLastVanillaSync = false;
        this.propagationDirty.set(false);
        this.expectedChunks.clear();
        return needed;
    }

    public CameraRenderState consumeVanillaGraphSyncForDebug() {
        if (!this.vanillaGraphNeedsSync) {
            return null;
        }
        CameraRenderState state = buildFallbackCameraState();
        BlockPos blockPos = state.blockPos != null ? state.blockPos : BlockPos.ZERO;
        this.lastVanillaSyncedCamBlockX = blockPos.getX();
        this.lastVanillaSyncedCamBlockY = blockPos.getY();
        this.lastVanillaSyncedCamBlockZ = blockPos.getZ();
        this.lastVanillaSyncedSmartCull = state.smartCull;
        this.hasLastVanillaSync = true;
        this.vanillaGraphNeedsSync = false;
        return state;
    }

    public boolean checkModeOrFaultChanged(boolean currentDispatchActive) {
        int curFault = CullingNative.occlusionFaultMode();
        boolean changed = (currentDispatchActive != this.lastDispatchNativeActive)
            || (curFault != this.lastObservedOcclusionFaultMode);
        this.lastDispatchNativeActive = currentDispatchActive;
        this.lastObservedOcclusionFaultMode = curFault;
        return changed;
    }

    public LongCollection expectedChunks() {
        return expectedChunks;
    }

    public CameraRenderState buildFallbackCameraState() {
        CameraRenderState state = new CameraRenderState();
        Minecraft mc = Minecraft.getInstance();
        if (this.hasCameraSnapshot) {
            state.pos = new Vec3(this.snapCamX, this.snapCamY, this.snapCamZ);
            state.blockPos = new BlockPos(this.snapCamBlockX, this.snapCamBlockY, this.snapCamBlockZ);
            state.smartCull = this.snapSmartCull;
            state.cullFrustum = this.snapCullFrustum;
        } else if (mc != null && mc.gameRenderer != null) {
            Camera cam = mc.gameRenderer.mainCamera();
            state.pos = cam.position();
            state.blockPos = cam.blockPosition();
            state.smartCull = mc.smartCull;
        } else {
            state.pos = Vec3.ZERO;
            state.blockPos = BlockPos.ZERO;
            state.smartCull = true;
        }
        if (state.cullFrustum == null && mc != null && mc.gameRenderer != null) {
            state.cullFrustum = mc.gameRenderer.mainCamera().getCullFrustum();
        }
        return state;
    }

    public boolean tryTraverseAndPopulate(
        ViewArea viewArea,
        LongOpenHashSet loadedChunks,
        LongOpenHashSet emptySections,
        Frustum frustum,
        Matrix4f frustumMatrix,
        Vector4f viewVector,
        List<SectionRenderDispatcher.RenderSection> visibleOut,
        List<SectionRenderDispatcher.RenderSection> nearbyOut
    ) {
        if (viewArea == null || frustum == null || frustumMatrix == null || viewVector == null) {
            return false;
        }
        if (this.boundViewArea != viewArea || this.sectionsByIndex == null || this.sectionsByIndex.length != viewArea.size()) {
            boolean keepSync = this.vanillaGraphNeedsSync || this.managingNativeGraph;
            CameraRenderState savedSnap = this.hasCameraSnapshot ? buildFallbackCameraState() : null;
            bindViewArea(viewArea, true);
            if (savedSnap != null) {
                recordCameraSnapshot(savedSnap);
            }
            if (keepSync) {
                this.vanillaGraphNeedsSync = true;
            }
        }
        SectionRenderDispatcher.RenderSection[] sections = this.sectionsByIndex;
        int total = sections.length;
        if (total <= 0) {
            return false;
        }

        SectionPos centerPos = viewArea.getCameraSectionPos();
        if (centerPos == null) {
            return false;
        }
        double camX;
        double camY;
        double camZ;
        int camBlockX;
        int camBlockY;
        int camBlockZ;
        boolean smartCull;

        if (this.hasCameraSnapshot
            && SectionPos.blockToSectionCoord(this.snapCamX) == centerPos.x()
            && SectionPos.blockToSectionCoord(this.snapCamY) == centerPos.y()
            && SectionPos.blockToSectionCoord(this.snapCamZ) == centerPos.z()) {
            camX = this.snapCamX;
            camY = this.snapCamY;
            camZ = this.snapCamZ;
            camBlockX = this.snapCamBlockX;
            camBlockY = this.snapCamBlockY;
            camBlockZ = this.snapCamBlockZ;
            smartCull = this.snapSmartCull;
        } else {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.gameRenderer == null) {
                return false;
            }
            Camera cam = mc.gameRenderer.mainCamera();
            Vec3 p = cam.position();
            BlockPos bp = cam.blockPosition();
            camX = p.x;
            camY = p.y;
            camZ = p.z;
            camBlockX = bp.getX();
            camBlockY = bp.getY();
            camBlockZ = bp.getZ();
            smartCull = mc.smartCull;
        }

        if (SectionPos.blockToSectionCoord(camX) != centerPos.x()
            || SectionPos.blockToSectionCoord(camY) != centerPos.y()
            || SectionPos.blockToSectionCoord(camZ) != centerPos.z()) {
            return false;
        }
        if (!isValidNativeCameraCoord(camX, camY, camZ)
            || !isValidNativeCameraCoord(frustum.getCamX(), frustum.getCamY(), frustum.getCamZ())) {
            return false;
        }

        int viewDistance = viewArea.getViewDistance();
        int sizeXz = viewDistance * 2 + 1;
        int sizeY = viewArea.sectionCount();
        if (viewDistance < 1 || viewDistance > 128 || sizeY <= 0 || sizeY > 2048
            || (long) sizeXz * (long) sizeXz * (long) sizeY != (long) total) {
            return false;
        }

        this.buffer.ensureCapacity(total);
        long[] states = this.buffer.heapSectionStates();
        boolean hasEmptySet = emptySections != null && !emptySections.isEmpty();

        for (int gz = 0; gz < sizeXz; gz++) {
            int gzBase = gz * sizeY;
            for (int gx = 0; gx < sizeXz; gx++) {
                SectionRenderDispatcher.RenderSection colSec0 = sections[gzBase * sizeXz + gx];
                if (colSec0 == null) {
                    for (int gy = 0; gy < sizeY; gy++) {
                        states[(gzBase + gy) * sizeXz + gx] = 0L;
                    }
                    continue;
                }
                boolean chunkLoaded = loadedChunks != null
                    && loadedChunks.contains(ChunkPos.fromSectionNode(colSec0.getSectionNode()));
                if (!chunkLoaded) {
                    for (int gy = 0; gy < sizeY; gy++) {
                        int idx = (gzBase + gy) * sizeXz + gx;
                        states[idx] = sections[idx] != null ? CullingLayouts.ANVIL_SEC_FLAG_VALID : 0L;
                    }
                    continue;
                }
                for (int gy = 0; gy < sizeY; gy++) {
                    int idx = (gzBase + gy) * sizeXz + gx;
                    SectionRenderDispatcher.RenderSection sec = sections[idx];
                    if (sec == null) {
                        states[idx] = 0L;
                        continue;
                    }
                    long flags = CullingLayouts.ANVIL_SEC_FLAG_VALID | CullingLayouts.ANVIL_SEC_FLAG_CHUNK_LOADED;
                    SectionMesh mesh = sec.getSectionMesh();
                    boolean isEmpty = hasEmptySet && emptySections.contains(sec.getSectionNode());
                    long vis;
                    if (isEmpty) {
                        flags |= CullingLayouts.ANVIL_SEC_FLAG_EMPTY;
                        if (mesh == CompiledSectionMesh.UNCOMPILED) {
                            flags |= CullingLayouts.ANVIL_SEC_FLAG_UNCOMPILED;
                            vis = CullingLayouts.ANVIL_SEC_VIS_MASK_ALL;
                        } else if (mesh == CompiledSectionMesh.EMPTY) {
                            vis = CullingLayouts.ANVIL_SEC_VIS_MASK_ALL;
                        } else {
                            vis = extractMeshVisibilityMask(mesh);
                        }
                    } else if (mesh == CompiledSectionMesh.UNCOMPILED) {
                        flags |= CullingLayouts.ANVIL_SEC_FLAG_UNCOMPILED;
                        vis = 0L;
                    } else if (mesh == CompiledSectionMesh.EMPTY) {
                        vis = CullingLayouts.ANVIL_SEC_VIS_MASK_ALL;
                    } else {
                        vis = extractMeshVisibilityMask(mesh);
                    }
                    states[idx] = vis | flags;
                }
            }
        }

        this.buffer.flushSectionStates(total);
        int faultMode = CullingNative.occlusionFaultMode();
        this.lastObservedOcclusionFaultMode = faultMode;
        this.lastDispatchNativeActive = true;

        this.buffer.writeConfig(
            camX,
            camY,
            camZ,
            frustum.getCamX(),
            frustum.getCamY(),
            frustum.getCamZ(),
            camBlockX,
            camBlockY,
            camBlockZ,
            centerPos.x(),
            centerPos.z(),
            viewArea.minSectionY(),
            viewArea.maxSectionY(),
            viewDistance,
            viewArea.minY(),
            viewArea.maxY(),
            smartCull,
            faultMode,
            viewVector,
            frustumMatrix
        );

        int rc = CullingNative.invokeRuntimeTraverseSectionGraph(
            this.buffer.configSegment(),
            this.buffer.sectionStatesSegment(),
            total,
            this.buffer.scratchSegment(),
            this.buffer.scratchByteCapacity(),
            this.buffer.outVisibleSegment(),
            this.buffer.outNearbySegment(),
            this.buffer.outWaitingSegment(),
            this.buffer.outEmptyUncompiledSegment(),
            this.buffer.sectionCapacity(),
            this.buffer.countsSegment(),
            this.buffer.statsSegment()
        );
        if (rc != AnvilLayouts.ANVIL_OK) {
            return false;
        }

        this.buffer.pullOutputs();

        int empCount = this.buffer.emptyUncompiledCount();
        int[] empArr = this.buffer.heapEmptyUncompiled();
        for (int i = 0; i < empCount; i++) {
            SectionRenderDispatcher.RenderSection s = sections[empArr[i]];
            if (s != null && s.sectionMesh.compareAndSet(CompiledSectionMesh.UNCOMPILED, CompiledSectionMesh.EMPTY)) {
                s.updateUploadTime();
                markVanillaGraphDirty();
            }
        }

        this.expectedChunks.clear();
        int waitCount = this.buffer.waitingChunkCount();
        int[] waitArr = this.buffer.heapWaiting();
        for (int i = 0; i < waitCount; i++) {
            SectionRenderDispatcher.RenderSection s = sections[waitArr[i]];
            if (s != null) {
                this.expectedChunks.add(ChunkPos.fromSectionNode(s.getSectionNode()));
            }
        }

        int visCount = this.buffer.visibleCount();
        int[] visArr = this.buffer.heapVisible();
        for (int i = 0; i < visCount; i++) {
            SectionRenderDispatcher.RenderSection s = sections[visArr[i]];
            if (s != null) {
                visibleOut.add(s);
            }
        }

        int nearCount = this.buffer.nearbyCount();
        int[] nearArr = this.buffer.heapNearby();
        for (int i = 0; i < nearCount; i++) {
            SectionRenderDispatcher.RenderSection s = sections[nearArr[i]];
            if (s != null) {
                nearbyOut.add(s);
            }
        }

        this.managingNativeGraph = true;
        noteNativeGraphCamera(camBlockX, camBlockY, camBlockZ, smartCull);
        return true;
    }

    private static long extractMeshVisibilityMask(SectionMesh mesh) {
        if (mesh instanceof AnvilCompiledSectionMeshAccess acc) {
            return acc.anvil$visibilityMask() & CullingLayouts.ANVIL_SEC_VIS_MASK_ALL;
        }
        long mask = 0L;
        for (int d1 = 0; d1 < 6; d1++) {
            for (int d2 = 0; d2 < 6; d2++) {
                if (mesh.facesCanSeeEachother(DIRECTIONS[d1], DIRECTIONS[d2])) {
                    mask |= (1L << (d1 + d2 * 6));
                }
            }
        }
        return mask;
    }

    @Override
    public void close() {
        this.managingNativeGraph = false;
        this.vanillaGraphNeedsSync = false;
        this.hasLastVanillaSync = false;
        this.hasCameraSnapshot = false;
        this.frustumCaptured = false;
        this.deferredDirtyWhileCaptured = false;
        this.snapCullFrustum = null;
        this.hasLiveCamDuringCapture = false;
        this.liveCullFrustum = null;
        this.boundViewArea = null;
        this.sectionsByIndex = null;
        this.expectedChunks.clear();
        this.buffer.close();
    }
}
