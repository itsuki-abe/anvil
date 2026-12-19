package dev.itsuki.anvil.client.culling;

import dev.itsuki.anvil.client.chunkrender.AnvilRenderSectionEpochs;

import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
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
    private static final double FRUSTUM_CAM_EPSILON = 1.0e-5D;
    private static final float FRUSTUM_PLANE_EPSILON = 1.0e-5F;
    private static final ExecutorService GRAPH_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Anvil-SectionGraph-Worker");
        t.setDaemon(true);
        return t;
    });

    private final Object ownerGraph;
    private final Runnable frustumUpdateNotifier;
    private final Object bgBufferLock = new Object();
    private final AtomicLong asyncRebuildsCompleted = new AtomicLong();
    private volatile boolean simulateLiveGameplayForTest;

    private final AnvilSectionGraphBuffer buffer = new AnvilSectionGraphBuffer();
    private final AnvilSectionGraphBuffer bgBuffer = new AnvilSectionGraphBuffer();
    private final AtomicBoolean bgRebuildInFlight = new AtomicBoolean(false);
    private volatile CompletedGraphSnapshot pendingSnapshot;

    public AnvilSectionGraphBridge() {
        this(null, null);
    }

    public AnvilSectionGraphBridge(Object ownerGraph, Runnable frustumUpdateNotifier) {
        this.ownerGraph = ownerGraph;
        this.frustumUpdateNotifier = frustumUpdateNotifier;
    }

    void setSimulateLiveGameplayForTest(boolean simulate) {
        this.simulateLiveGameplayForTest = simulate;
    }

    long asyncRebuildsCompletedForTest() {
        return this.asyncRebuildsCompleted.get();
    }

    boolean areAllBuffersClosedForTest() {
        synchronized (this.bgBufferLock) {
            return this.buffer.isClosed() && this.bgBuffer.isClosed();
        }
    }
    private volatile int viewAreaGen;
    private boolean forceSyncNextRebuild;
    private long loadingStamp;
    private final Object mirrorLock = new Object();
    private LongOpenHashSet workerLoadedChunks = new LongOpenHashSet();
    private LongOpenHashSet workerEmptySections = new LongOpenHashSet();
    private boolean workerMirrorSeeded;
    private volatile boolean workerMirrorNeedsReseed;
    private long[] loadedDeltaKeys = new long[256];
    private byte[] loadedDeltaOps = new byte[256];
    private int loadedDeltaCount;
    private long[] emptyDeltaKeys = new long[256];
    private byte[] emptyDeltaOps = new byte[256];
    private int emptyDeltaCount;
    private long lastClonedLoadingStamp = -1L;
    private int lastSnapLoadedSize = -1;
    private int lastSnapEmptySize = -1;
    private final AtomicBoolean propagationDirty = new AtomicBoolean(false);
    private LongOpenHashSet expectedChunks = new LongOpenHashSet();

    private volatile ViewArea boundViewArea;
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
    private volatile boolean frustumCaptured;
    private volatile boolean deferredDirtyWhileCaptured;
    private int lastVanillaSyncedCamBlockX;
    private int lastVanillaSyncedCamBlockY;
    private int lastVanillaSyncedCamBlockZ;
    private boolean lastVanillaSyncedSmartCull;
    private boolean lastDispatchNativeActive;
    private int lastObservedOcclusionFaultMode = CullingLayouts.ANVIL_OCCLUSION_FAULT_NONE;

    private boolean graphDirty = true;
    private boolean graphCacheValid;
    private int cachedCamCellX;
    private int cachedCamCellY;
    private int cachedCamCellZ;
    private int cachedCenterSecX;
    private int cachedCenterSecZ;
    private int cachedMinSecY;
    private int cachedMaxSecY;
    private int cachedViewDistance;
    private boolean cachedSmartCull;
    private int cachedFaultMode;
    private int cachedLoadedChunksSize;
    private int cachedEmptySectionsSize;

    private SectionRenderDispatcher.RenderSection[] reachableSections = new SectionRenderDispatcher.RenderSection[0];
    private int[] reachableMinX = new int[0];
    private int[] reachableMinY = new int[0];
    private int[] reachableMinZ = new int[0];
    private byte[] reachableNearby = new byte[0];
    private byte[] nearbyMarkScratch = new byte[0];
    private int reachableCount;

    private boolean visibleCacheValid;
    private double cachedFrustumCamX;
    private double cachedFrustumCamY;
    private double cachedFrustumCamZ;
    private final float[] cachedFrustumPlanes = new float[24];
    private final float[] scratchFrustumPlanes = new float[24];
    private final int[] scratchFrustumPlaneBits = new int[24];
    private SectionRenderDispatcher.RenderSection[] cachedVisibleSections = new SectionRenderDispatcher.RenderSection[0];
    private int cachedVisibleCount;
    private SectionRenderDispatcher.RenderSection[] cachedNearbySections = new SectionRenderDispatcher.RenderSection[0];
    private int cachedNearbyCount;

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
        invalidateGraphCache(true);
    }

    private void invalidateGraphCache(boolean clearRefs) {
        this.viewAreaGen++;
        this.pendingSnapshot = null;
        synchronized (this.mirrorLock) {
            this.workerMirrorSeeded = false;
            this.workerMirrorNeedsReseed = true;
            this.loadedDeltaCount = 0;
            this.emptyDeltaCount = 0;
        }
        this.lastClonedLoadingStamp = -1L;
        this.lastSnapLoadedSize = -1;
        this.lastSnapEmptySize = -1;
        this.graphDirty = true;
        this.graphCacheValid = false;
        this.visibleCacheValid = false;
        if (clearRefs) {
            if (this.reachableCount > 0) {
                Arrays.fill(this.reachableSections, 0, this.reachableCount, null);
            }
            if (this.cachedVisibleCount > 0) {
                Arrays.fill(this.cachedVisibleSections, 0, this.cachedVisibleCount, null);
            }
            if (this.cachedNearbyCount > 0) {
                Arrays.fill(this.cachedNearbySections, 0, this.cachedNearbyCount, null);
            }
        }
        this.reachableCount = 0;
        this.cachedVisibleCount = 0;
        this.cachedNearbyCount = 0;
    }

    public void markGraphDirty() {
        this.graphDirty = true;
        this.visibleCacheValid = false;
    }

    public void markForceSyncRebuild() {
        this.graphDirty = true;
        this.forceSyncNextRebuild = true;
        this.visibleCacheValid = false;
    }

    public void markLoadingChanged() {
        this.loadingStamp++;
    }

    public boolean isGraphCacheValid() {
        return this.graphCacheValid;
    }

    public void recordLoadingDeltas(
        LongOpenHashSet addedLoaded,
        LongOpenHashSet removedLoaded,
        LongOpenHashSet addedEmpty,
        LongOpenHashSet removedEmpty
    ) {
        synchronized (this.mirrorLock) {
            if (!this.workerMirrorSeeded || this.workerMirrorNeedsReseed) {
                return;
            }
            if (removedLoaded != null && !removedLoaded.isEmpty()) {
                var it = removedLoaded.iterator();
                while (it.hasNext()) {
                    appendLoadedDelta(it.nextLong(), (byte) 0);
                }
            }
            if (addedLoaded != null && !addedLoaded.isEmpty()) {
                var it = addedLoaded.iterator();
                while (it.hasNext()) {
                    appendLoadedDelta(it.nextLong(), (byte) 1);
                }
            }
            if (removedEmpty != null && !removedEmpty.isEmpty()) {
                var it = removedEmpty.iterator();
                while (it.hasNext()) {
                    appendEmptyDelta(it.nextLong(), (byte) 0);
                }
            }
            if (addedEmpty != null && !addedEmpty.isEmpty()) {
                var it = addedEmpty.iterator();
                while (it.hasNext()) {
                    appendEmptyDelta(it.nextLong(), (byte) 1);
                }
            }
        }
    }

    private void appendLoadedDelta(long key, byte op) {
        if (this.loadedDeltaCount == this.loadedDeltaKeys.length) {
            int newCap = this.loadedDeltaKeys.length << 1;
            this.loadedDeltaKeys = Arrays.copyOf(this.loadedDeltaKeys, newCap);
            this.loadedDeltaOps = Arrays.copyOf(this.loadedDeltaOps, newCap);
        }
        this.loadedDeltaKeys[this.loadedDeltaCount] = key;
        this.loadedDeltaOps[this.loadedDeltaCount] = op;
        this.loadedDeltaCount++;
    }

    private void appendEmptyDelta(long key, byte op) {
        if (this.emptyDeltaCount == this.emptyDeltaKeys.length) {
            int newCap = this.emptyDeltaKeys.length << 1;
            this.emptyDeltaKeys = Arrays.copyOf(this.emptyDeltaKeys, newCap);
            this.emptyDeltaOps = Arrays.copyOf(this.emptyDeltaOps, newCap);
        }
        this.emptyDeltaKeys[this.emptyDeltaCount] = key;
        this.emptyDeltaOps[this.emptyDeltaCount] = op;
        this.emptyDeltaCount++;
    }

    private void drainMirrorDeltasLocked() {
        for (int i = 0; i < this.loadedDeltaCount; i++) {
            long key = this.loadedDeltaKeys[i];
            if (this.loadedDeltaOps[i] != 0) {
                this.workerLoadedChunks.add(key);
            } else {
                this.workerLoadedChunks.remove(key);
            }
        }
        this.loadedDeltaCount = 0;
        for (int i = 0; i < this.emptyDeltaCount; i++) {
            long key = this.emptyDeltaKeys[i];
            if (this.emptyDeltaOps[i] != 0) {
                this.workerEmptySections.add(key);
            } else {
                this.workerEmptySections.remove(key);
            }
        }
        this.emptyDeltaCount = 0;
    }

    private void seedMirrorFromRenderThread(LongOpenHashSet loadedChunks, LongOpenHashSet emptySections) {
        synchronized (this.mirrorLock) {
            this.loadedDeltaCount = 0;
            this.emptyDeltaCount = 0;
            this.workerLoadedChunks.clear();
            if (loadedChunks != null && !loadedChunks.isEmpty()) {
                this.workerLoadedChunks.addAll(loadedChunks);
            }
            this.workerEmptySections.clear();
            if (emptySections != null && !emptySections.isEmpty()) {
                this.workerEmptySections.addAll(emptySections);
            }
            this.workerMirrorSeeded = true;
            this.workerMirrorNeedsReseed = false;
        }
    }

    private boolean isLiveGameplayClient() {
        if (this.simulateLiveGameplayForTest) {
            return true;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return false;
        }
        if (this.ownerGraph != null && mc.levelRenderer != null && mc.levelRenderer.sectionOcclusionGraph() != this.ownerGraph) {
            return false;
        }
        return true;
    }

    public void bindViewArea(ViewArea viewArea, boolean nativeDispatchActive) {
        resetForViewAreaState(viewArea != null, nativeDispatchActive);
        this.boundViewArea = viewArea;
        if (viewArea == null) {
            this.sectionsByIndex = null;
            this.buffer.close();
            synchronized (this.bgBufferLock) {
                this.bgBuffer.close();
            }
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
        synchronized (this.mirrorLock) {
            this.workerMirrorSeeded = false;
            this.workerMirrorNeedsReseed = false;
            this.loadedDeltaCount = 0;
            this.emptyDeltaCount = 0;
        }
        this.lastClonedLoadingStamp = -1L;
        this.lastSnapLoadedSize = -1;
        this.lastSnapEmptySize = -1;
        this.loadingStamp++;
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
            this.graphDirty = true;
            this.forceSyncNextRebuild = true;
            this.visibleCacheValid = false;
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
        invalidateGraphCache(false);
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
        this.graphDirty = true;
        this.visibleCacheValid = false;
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
        invalidateGraphCache(false);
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

        if (!extractAndValidateFrustumPlanes(frustumMatrix)) {
            return false;
        }

        int faultMode = CullingNative.occlusionFaultMode();
        this.lastObservedOcclusionFaultMode = faultMode;
        this.lastDispatchNativeActive = true;

        CompletedGraphSnapshot ready = this.pendingSnapshot;
        if (ready != null) {
            this.pendingSnapshot = null;
            if (ready.viewAreaGen == this.viewAreaGen) {
                applyCompletedSnapshot(ready, sections);
            }
        }

        int camCellX = (int) Math.floor(camX / 8.0D);
        int camCellY = (int) Math.floor(camY / 8.0D);
        int camCellZ = (int) Math.floor(camZ / 8.0D);
        int loadedSize = loadedChunks != null ? loadedChunks.size() : 0;
        int emptySize = emptySections != null ? emptySections.size() : 0;
        int minSecY = viewArea.minSectionY();
        int maxSecY = viewArea.maxSectionY();
        int minBlockY = viewArea.minY();
        int maxBlockY = viewArea.maxY();
        int centerSecX = centerPos.x();
        int centerSecZ = centerPos.z();

        boolean needGraphRebuild = !this.graphCacheValid
            || this.graphDirty
            || this.forceSyncNextRebuild
            || camCellX != this.cachedCamCellX
            || camCellY != this.cachedCamCellY
            || camCellZ != this.cachedCamCellZ
            || centerSecX != this.cachedCenterSecX
            || centerSecZ != this.cachedCenterSecZ
            || minSecY != this.cachedMinSecY
            || maxSecY != this.cachedMaxSecY
            || viewDistance != this.cachedViewDistance
            || smartCull != this.cachedSmartCull
            || faultMode != this.cachedFaultMode
            || loadedSize != this.cachedLoadedChunksSize
            || emptySize != this.cachedEmptySectionsSize;

        if (needGraphRebuild) {
            boolean runSync = !this.graphCacheValid
                || this.forceSyncNextRebuild
                || faultMode != this.cachedFaultMode
                || smartCull != this.cachedSmartCull
                || viewDistance != this.cachedViewDistance
                || minSecY != this.cachedMinSecY
                || maxSecY != this.cachedMaxSecY
                || !isLiveGameplayClient();

            if (runSync) {
                CompletedGraphSnapshot snap = buildGraphSnapshot(
                    this.buffer,
                    this.nearbyMarkScratch,
                    sections,
                    total,
                    sizeXz,
                    sizeY,
                    loadedChunks,
                    emptySections,
                    camX,
                    camY,
                    camZ,
                    camBlockX,
                    camBlockY,
                    camBlockZ,
                    camCellX,
                    camCellY,
                    camCellZ,
                    centerSecX,
                    centerSecZ,
                    minSecY,
                    maxSecY,
                    viewDistance,
                    minBlockY,
                    maxBlockY,
                    smartCull,
                    faultMode,
                    loadedSize,
                    emptySize,
                    this.viewAreaGen
                );
                if (snap == null) {
                    return false;
                }
                if (this.nearbyMarkScratch.length < total) {
                    this.nearbyMarkScratch = new byte[total];
                }
                applyCompletedSnapshot(snap, sections);
                this.graphDirty = false;
                this.forceSyncNextRebuild = false;
            } else if (this.bgRebuildInFlight.compareAndSet(false, true)) {
                boolean mustSeed;
                synchronized (this.mirrorLock) {
                    mustSeed = !this.workerMirrorSeeded || this.workerMirrorNeedsReseed;
                }
                if (mustSeed) {
                    seedMirrorFromRenderThread(loadedChunks, emptySections);
                    this.lastClonedLoadingStamp = this.loadingStamp;
                    this.lastSnapLoadedSize = loadedSize;
                    this.lastSnapEmptySize = emptySize;
                } else if (this.loadingStamp != this.lastClonedLoadingStamp
                    || loadedSize != this.lastSnapLoadedSize
                    || emptySize != this.lastSnapEmptySize) {
                    synchronized (this.mirrorLock) {
                        drainMirrorDeltasLocked();
                        if (this.workerLoadedChunks.size() != loadedSize
                            || this.workerEmptySections.size() != emptySize) {
                            this.workerLoadedChunks.clear();
                            if (loadedChunks != null && !loadedChunks.isEmpty()) {
                                this.workerLoadedChunks.addAll(loadedChunks);
                            }
                            this.workerEmptySections.clear();
                            if (emptySections != null && !emptySections.isEmpty()) {
                                this.workerEmptySections.addAll(emptySections);
                            }
                        }
                    }
                    this.lastClonedLoadingStamp = this.loadingStamp;
                    this.lastSnapLoadedSize = loadedSize;
                    this.lastSnapEmptySize = emptySize;
                }
                final int gen = this.viewAreaGen;
                this.graphDirty = false;
                GRAPH_EXECUTOR.execute(() -> {
                    try {
                        CompletedGraphSnapshot snap;
                        synchronized (this.bgBufferLock) {
                            if (gen != this.viewAreaGen || this.boundViewArea == null) {
                                return;
                            }
                            final LongOpenHashSet bgLoaded;
                            final LongOpenHashSet bgEmpty;
                            synchronized (this.mirrorLock) {
                                drainMirrorDeltasLocked();
                                bgLoaded = this.workerLoadedChunks;
                                bgEmpty = this.workerEmptySections.isEmpty() ? null : this.workerEmptySections;
                            }
                            snap = buildGraphSnapshot(
                                this.bgBuffer,
                                null,
                                sections,
                                total,
                                sizeXz,
                                sizeY,
                                bgLoaded,
                                bgEmpty,
                                camX,
                                camY,
                                camZ,
                                camBlockX,
                                camBlockY,
                                camBlockZ,
                                camCellX,
                                camCellY,
                                camCellZ,
                                centerSecX,
                                centerSecZ,
                                minSecY,
                                maxSecY,
                                viewDistance,
                                minBlockY,
                                maxBlockY,
                                smartCull,
                                faultMode,
                                loadedSize,
                                emptySize,
                                gen
                            );
                            if (this.boundViewArea == null) {
                                this.bgBuffer.close();
                                return;
                            }
                        }
                        if (snap != null && gen == this.viewAreaGen) {
                            this.pendingSnapshot = snap;
                            this.asyncRebuildsCompleted.incrementAndGet();
                            if (!this.frustumCaptured) {
                                Runnable notifier = this.frustumUpdateNotifier;
                                if (notifier != null) {
                                    notifier.run();
                                }
                            } else {
                                this.deferredDirtyWhileCaptured = true;
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        this.bgRebuildInFlight.set(false);
                    }
                });
            }
        }

        double fCamX = frustum.getCamX();
        double fCamY = frustum.getCamY();
        double fCamZ = frustum.getCamZ();

        if (this.visibleCacheValid && isSameFrustum(fCamX, fCamY, fCamZ)) {
            if (!this.managingNativeGraph) {
                AnvilRenderSectionEpochs.bumpVisibleGraphEpoch();
            }
            SectionRenderDispatcher.RenderSection[] visCached = this.cachedVisibleSections;
            int visLen = this.cachedVisibleCount;
            for (int i = 0; i < visLen; i++) {
                visibleOut.add(visCached[i]);
            }
            SectionRenderDispatcher.RenderSection[] nearCached = this.cachedNearbySections;
            int nearLen = this.cachedNearbyCount;
            for (int i = 0; i < nearLen; i++) {
                nearbyOut.add(nearCached[i]);
            }
            this.managingNativeGraph = true;
            noteNativeGraphCamera(camBlockX, camBlockY, camBlockZ, smartCull);
            return true;
        }

        int rCount = this.reachableCount;
        ensureVisibleCacheCapacity(rCount);
        int prevVisCount = this.cachedVisibleCount;
        int prevNearCount = this.cachedNearbyCount;
        SectionRenderDispatcher.RenderSection[] visCached = this.cachedVisibleSections;
        SectionRenderDispatcher.RenderSection[] nearCached = this.cachedNearbySections;
        int visOutCount = 0;
        int nearOutCount = 0;

        if (rCount > 0) {
            float[] pl = this.scratchFrustumPlanes;
            double offCamX = fCamX;
            double offCamY = fCamY;
            double offCamZ = fCamZ;
            double cubeX1 = Math.floor(offCamX / 8.0D) * 8.0D;
            double cubeY1 = Math.floor(offCamY / 8.0D) * 8.0D;
            double cubeZ1 = Math.floor(offCamZ / 8.0D) * 8.0D;
            double cubeX2 = Math.ceil(offCamX / 8.0D) * 8.0D;
            double cubeY2 = Math.ceil(offCamY / 8.0D) * 8.0D;
            double cubeZ2 = Math.ceil(offCamZ / 8.0D) * 8.0D;
            float vx = viewVector.x();
            float vy = viewVector.y();
            float vz = viewVector.z();
            int offSteps = 0;
            while (!isBoxFullyInsideFrustum(
                pl,
                (float) (cubeX1 - offCamX),
                (float) (cubeY1 - offCamY),
                (float) (cubeZ1 - offCamZ),
                (float) (cubeX2 - offCamX),
                (float) (cubeY2 - offCamY),
                (float) (cubeZ2 - offCamZ)
            )) {
                if (offSteps >= 4096) {
                    return false;
                }
                offSteps++;
                offCamX -= (double) (vx * 4.0F);
                offCamY -= (double) (vy * 4.0F);
                offCamZ -= (double) (vz * 4.0F);
                if (!Double.isFinite(offCamX) || !Double.isFinite(offCamY) || !Double.isFinite(offCamZ)) {
                    return false;
                }
            }
            int camSecMinX = SectionPos.sectionToBlockCoord(centerPos.x());
            int camSecMinY = SectionPos.sectionToBlockCoord(centerPos.y());
            int camSecMinZ = SectionPos.sectionToBlockCoord(centerPos.z());

            SectionRenderDispatcher.RenderSection[] rSecs = this.reachableSections;
            int[] rMinX = this.reachableMinX;
            int[] rMinY = this.reachableMinY;
            int[] rMinZ = this.reachableMinZ;
            byte[] rNear = this.reachableNearby;

            if (rCount >= 64
                && this.buffer.evaluateReachableFrustumNative(
                    offCamX,
                    offCamY,
                    offCamZ,
                    this.scratchFrustumPlaneBits,
                    rCount
                )) {
                byte[] visFlags = this.buffer.heapReachVisibleFlags();
                for (int i = 0; i < rCount; i++) {
                    if (visFlags[i] == 0
                        && (rMinX[i] != camSecMinX || rMinY[i] != camSecMinY || rMinZ[i] != camSecMinZ)) {
                        continue;
                    }
                    boolean isCamSec = (rMinX[i] == camSecMinX && rMinY[i] == camSecMinY && rMinZ[i] == camSecMinZ);
                    if (!isCamSec && dev.itsuki.anvil.client.gui.AnvilFogOcclusionState.isOutsideFog(
                        camX, camY, camZ,
                        rMinX[i], rMinY[i], rMinZ[i],
                        rMinX[i] + 16.0D, rMinY[i] + 16.0D, rMinZ[i] + 16.0D
                    )) {
                        continue;
                    }
                    SectionRenderDispatcher.RenderSection s = rSecs[i];
                    visibleOut.add(s);
                    visCached[visOutCount++] = s;
                    if (rNear[i] != 0) {
                        nearbyOut.add(s);
                        nearCached[nearOutCount++] = s;
                    }
                }
            } else {
                float p0x = pl[0], p0y = pl[1], p0z = pl[2], p0w = -pl[3];
                float p1x = pl[4], p1y = pl[5], p1z = pl[6], p1w = -pl[7];
                float p2x = pl[8], p2y = pl[9], p2z = pl[10], p2w = -pl[11];
                float p3x = pl[12], p3y = pl[13], p3z = pl[14], p3w = -pl[15];
                float p4x = pl[16], p4y = pl[17], p4z = pl[18], p4w = -pl[19];
                float p5x = pl[20], p5y = pl[21], p5z = pl[22], p5w = -pl[23];

                for (int i = 0; i < rCount; i++) {
                    int minX = rMinX[i];
                    int minY = rMinY[i];
                    int minZ = rMinZ[i];
                    if (minX != camSecMinX || minY != camSecMinY || minZ != camSecMinZ) {
                        float rx0 = (float) ((double) minX - offCamX);
                        float ry0 = (float) ((double) minY - offCamY);
                        float rz0 = (float) ((double) minZ - offCamZ);
                        float rx1 = (float) ((double) (minX + 16) - offCamX);
                        float ry1 = (float) ((double) (minY + 16) - offCamY);
                        float rz1 = (float) ((double) (minZ + 16) - offCamZ);
                        if (!(((p0x * (p0x < 0.0F ? rx0 : rx1)) + (p0y * (p0y < 0.0F ? ry0 : ry1))) + (p0z * (p0z < 0.0F ? rz0 : rz1)) >= p0w)) {
                            continue;
                        }
                        if (!(((p1x * (p1x < 0.0F ? rx0 : rx1)) + (p1y * (p1y < 0.0F ? ry0 : ry1))) + (p1z * (p1z < 0.0F ? rz0 : rz1)) >= p1w)) {
                            continue;
                        }
                        if (!(((p2x * (p2x < 0.0F ? rx0 : rx1)) + (p2y * (p2y < 0.0F ? ry0 : ry1))) + (p2z * (p2z < 0.0F ? rz0 : rz1)) >= p2w)) {
                            continue;
                        }
                        if (!(((p3x * (p3x < 0.0F ? rx0 : rx1)) + (p3y * (p3y < 0.0F ? ry0 : ry1))) + (p3z * (p3z < 0.0F ? rz0 : rz1)) >= p3w)) {
                            continue;
                        }
                        if (!(((p4x * (p4x < 0.0F ? rx0 : rx1)) + (p4y * (p4y < 0.0F ? ry0 : ry1))) + (p4z * (p4z < 0.0F ? rz0 : rz1)) >= p4w)) {
                            continue;
                        }
                        if (!(((p5x * (p5x < 0.0F ? rx0 : rx1)) + (p5y * (p5y < 0.0F ? ry0 : ry1))) + (p5z * (p5z < 0.0F ? rz0 : rz1)) >= p5w)) {
                            continue;
                        }
                    }
                    boolean isCamSec = (rMinX[i] == camSecMinX && rMinY[i] == camSecMinY && rMinZ[i] == camSecMinZ);
                    if (!isCamSec && dev.itsuki.anvil.client.gui.AnvilFogOcclusionState.isOutsideFog(
                        camX, camY, camZ,
                        rMinX[i], rMinY[i], rMinZ[i],
                        rMinX[i] + 16.0D, rMinY[i] + 16.0D, rMinZ[i] + 16.0D
                    )) {
                        continue;
                    }
                    SectionRenderDispatcher.RenderSection s = rSecs[i];
                    visibleOut.add(s);
                    visCached[visOutCount++] = s;
                    if (rNear[i] != 0) {
                        nearbyOut.add(s);
                        nearCached[nearOutCount++] = s;
                    }
                }
            }
        }

        if (prevVisCount > visOutCount) {
            Arrays.fill(visCached, visOutCount, prevVisCount, null);
        }
        if (prevNearCount > nearOutCount) {
            Arrays.fill(nearCached, nearOutCount, prevNearCount, null);
        }

        this.cachedVisibleCount = visOutCount;
        this.cachedNearbyCount = nearOutCount;
        this.cachedFrustumCamX = fCamX;
        this.cachedFrustumCamY = fCamY;
        this.cachedFrustumCamZ = fCamZ;
        System.arraycopy(this.scratchFrustumPlanes, 0, this.cachedFrustumPlanes, 0, 24);
        this.visibleCacheValid = true;
        AnvilRenderSectionEpochs.bumpVisibleGraphEpoch();

        this.managingNativeGraph = true;
        noteNativeGraphCamera(camBlockX, camBlockY, camBlockZ, smartCull);
        return true;
    }

    private static boolean isBoxFullyInsideFrustum(
        float[] planes,
        float minX,
        float minY,
        float minZ,
        float maxX,
        float maxY,
        float maxZ
    ) {
        for (int p = 0; p < 6; p++) {
            int base = p << 2;
            float nx = planes[base];
            float ny = planes[base + 1];
            float nz = planes[base + 2];
            float nw = planes[base + 3];
            float qx = nx < 0.0F ? maxX : minX;
            float qy = ny < 0.0F ? maxY : minY;
            float qz = nz < 0.0F ? maxZ : minZ;
            if (!(((nx * qx) + (ny * qy)) + (nz * qz) >= -nw)) {
                return false;
            }
        }
        return true;
    }

    private boolean extractAndValidateFrustumPlanes(Matrix4f frustumMatrix) {
        int[] bits = this.scratchFrustumPlaneBits;
        float[] planes = this.scratchFrustumPlanes;
        FrustumPlaneExtractor.writeNormalizedPlanesToInts(frustumMatrix, bits, 0);
        boolean anyNonZero = false;
        for (int p = 0; p < 6; p++) {
            int base = p << 2;
            float nx = Float.intBitsToFloat(bits[base]);
            float ny = Float.intBitsToFloat(bits[base + 1]);
            float nz = Float.intBitsToFloat(bits[base + 2]);
            float nw = Float.intBitsToFloat(bits[base + 3]);
            if (!Float.isFinite(nx) || !Float.isFinite(ny) || !Float.isFinite(nz) || !Float.isFinite(nw)) {
                return false;
            }
            if (nx != 0.0F || ny != 0.0F || nz != 0.0F) {
                anyNonZero = true;
            }
            planes[base] = nx;
            planes[base + 1] = ny;
            planes[base + 2] = nz;
            planes[base + 3] = nw;
        }
        return anyNonZero;
    }

    private boolean isSameFrustum(double fCamX, double fCamY, double fCamZ) {
        if (Math.abs(fCamX - this.cachedFrustumCamX) > FRUSTUM_CAM_EPSILON
            || Math.abs(fCamY - this.cachedFrustumCamY) > FRUSTUM_CAM_EPSILON
            || Math.abs(fCamZ - this.cachedFrustumCamZ) > FRUSTUM_CAM_EPSILON) {
            return false;
        }
        float[] cur = this.scratchFrustumPlanes;
        float[] prev = this.cachedFrustumPlanes;
        for (int i = 0; i < 24; i++) {
            if (Math.abs(cur[i] - prev[i]) > FRUSTUM_PLANE_EPSILON) {
                return false;
            }
        }
        return true;
    }

    private void ensureVisibleCacheCapacity(int required) {
        if (required <= this.cachedVisibleSections.length) {
            return;
        }
        int next = Math.max(512, this.cachedVisibleSections.length);
        while (next < required) {
            next <<= 1;
        }
        this.cachedVisibleSections = new SectionRenderDispatcher.RenderSection[next];
        this.cachedNearbySections = new SectionRenderDispatcher.RenderSection[next];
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
        invalidateGraphCache(true);
        this.buffer.close();
        synchronized (this.bgBufferLock) {
            this.bgBuffer.close();
        }
    }

    private void applyCompletedSnapshot(
        CompletedGraphSnapshot snap,
        SectionRenderDispatcher.RenderSection[] sections
    ) {
        int empCount = snap.emptyUncompiledCount;
        int[] empArr = snap.emptyUncompiledIndices;
        for (int i = 0; i < empCount; i++) {
            int idx = empArr[i];
            if (idx >= 0 && idx < sections.length) {
                SectionRenderDispatcher.RenderSection s = sections[idx];
                if (s != null && s.sectionMesh.compareAndSet(CompiledSectionMesh.UNCOMPILED, CompiledSectionMesh.EMPTY)) {
                    s.updateUploadTime();
                    markVanillaGraphDirty();
                }
            }
        }

        this.expectedChunks = snap.waitingChunks;

        this.reachableSections = snap.reachableSections;
        this.reachableMinX = snap.reachableMinX;
        this.reachableMinY = snap.reachableMinY;
        this.reachableMinZ = snap.reachableMinZ;
        this.reachableNearby = snap.reachableNearby;
        this.reachableCount = snap.reachableCount;
        this.buffer.uploadReachableAabbs(snap.reachableMinX, snap.reachableMinY, snap.reachableMinZ, snap.reachableCount);

        this.cachedCamCellX = snap.camCellX;
        this.cachedCamCellY = snap.camCellY;
        this.cachedCamCellZ = snap.camCellZ;
        this.cachedCenterSecX = snap.centerSecX;
        this.cachedCenterSecZ = snap.centerSecZ;
        this.cachedMinSecY = snap.minSecY;
        this.cachedMaxSecY = snap.maxSecY;
        this.cachedViewDistance = snap.viewDistance;
        this.cachedSmartCull = snap.smartCull;
        this.cachedFaultMode = snap.faultMode;
        this.cachedLoadedChunksSize = snap.loadedChunksSize;
        this.cachedEmptySectionsSize = snap.emptySectionsSize;
        this.graphCacheValid = true;
        this.visibleCacheValid = false;
    }

    private static CompletedGraphSnapshot buildGraphSnapshot(
        AnvilSectionGraphBuffer buf,
        byte[] reuseNearMark,
        SectionRenderDispatcher.RenderSection[] sections,
        int total,
        int sizeXz,
        int sizeY,
        LongOpenHashSet loadedChunks,
        LongOpenHashSet emptySections,
        double camX,
        double camY,
        double camZ,
        int camBlockX,
        int camBlockY,
        int camBlockZ,
        int camCellX,
        int camCellY,
        int camCellZ,
        int centerSecX,
        int centerSecZ,
        int minSecY,
        int maxSecY,
        int viewDistance,
        int minBlockY,
        int maxBlockY,
        boolean smartCull,
        int faultMode,
        int loadedSize,
        int emptySize,
        int viewAreaGen
    ) {
        buf.ensureCapacity(total);
        long[] states = buf.heapSectionStates();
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

        buf.flushSectionStates(total);
        buf.writeConfigAllInside(
            camX,
            camY,
            camZ,
            camBlockX,
            camBlockY,
            camBlockZ,
            centerSecX,
            centerSecZ,
            minSecY,
            maxSecY,
            viewDistance,
            minBlockY,
            maxBlockY,
            smartCull,
            faultMode
        );

        int rc = CullingNative.invokeRuntimeTraverseSectionGraph(
            buf.configSegment(),
            buf.sectionStatesSegment(),
            total,
            buf.scratchSegment(),
            buf.scratchByteCapacity(),
            buf.outVisibleSegment(),
            buf.outNearbySegment(),
            buf.outWaitingSegment(),
            buf.outEmptyUncompiledSegment(),
            buf.sectionCapacity(),
            buf.countsSegment(),
            buf.statsSegment()
        );
        if (rc != AnvilLayouts.ANVIL_OK) {
            return null;
        }

        buf.pullOutputs();

        int empCount = buf.emptyUncompiledCount();
        int[] empIndices = empCount > 0 ? Arrays.copyOf(buf.heapEmptyUncompiled(), empCount) : new int[0];

        int waitCount = buf.waitingChunkCount();
        int[] waitIndices = waitCount > 0 ? Arrays.copyOf(buf.heapWaiting(), waitCount) : new int[0];

        byte[] nearMark = (reuseNearMark != null && reuseNearMark.length >= total) ? reuseNearMark : new byte[total];
        int nearCount = buf.nearbyCount();
        int[] nearArr = buf.heapNearby();
        for (int i = 0; i < nearCount; i++) {
            nearMark[nearArr[i]] = 1;
        }

        int rawVisCount = buf.visibleCount();
        int[] visArr = buf.heapVisible();
        SectionRenderDispatcher.RenderSection[] rSecs = new SectionRenderDispatcher.RenderSection[rawVisCount];
        int[] rMinX = new int[rawVisCount];
        int[] rMinY = new int[rawVisCount];
        int[] rMinZ = new int[rawVisCount];
        byte[] rNear = new byte[rawVisCount];

        int kept = 0;
        for (int i = 0; i < rawVisCount; i++) {
            int idx = visArr[i];
            SectionRenderDispatcher.RenderSection s = sections[idx];
            if (s == null) {
                continue;
            }
            long sn = s.getSectionNode();
            rSecs[kept] = s;
            rMinX[kept] = SectionPos.sectionToBlockCoord(SectionPos.x(sn));
            rMinY[kept] = SectionPos.sectionToBlockCoord(SectionPos.y(sn));
            rMinZ[kept] = SectionPos.sectionToBlockCoord(SectionPos.z(sn));
            rNear[kept] = nearMark[idx];
            kept++;
        }

        if (reuseNearMark != null && reuseNearMark == nearMark) {
            for (int i = 0; i < nearCount; i++) {
                nearMark[nearArr[i]] = 0;
            }
        }

        LongOpenHashSet waitingChunks = new LongOpenHashSet(Math.max(16, waitCount));
        for (int i = 0; i < waitCount; i++) {
            int idx = waitIndices[i];
            if (idx >= 0 && idx < sections.length) {
                SectionRenderDispatcher.RenderSection s = sections[idx];
                if (s != null) {
                    waitingChunks.add(ChunkPos.fromSectionNode(s.getSectionNode()));
                }
            }
        }

        return new CompletedGraphSnapshot(
            viewAreaGen,
            rSecs,
            rMinX,
            rMinY,
            rMinZ,
            rNear,
            kept,
            empIndices,
            empCount,
            waitingChunks,
            camCellX,
            camCellY,
            camCellZ,
            centerSecX,
            centerSecZ,
            minSecY,
            maxSecY,
            viewDistance,
            smartCull,
            faultMode,
            loadedSize,
            emptySize
        );
    }

    private record CompletedGraphSnapshot(
        int viewAreaGen,
        SectionRenderDispatcher.RenderSection[] reachableSections,
        int[] reachableMinX,
        int[] reachableMinY,
        int[] reachableMinZ,
        byte[] reachableNearby,
        int reachableCount,
        int[] emptyUncompiledIndices,
        int emptyUncompiledCount,
        LongOpenHashSet waitingChunks,
        int camCellX,
        int camCellY,
        int camCellZ,
        int centerSecX,
        int centerSecZ,
        int minSecY,
        int maxSecY,
        int viewDistance,
        boolean smartCull,
        int faultMode,
        int loadedChunksSize,
        int emptySectionsSize
    ) {
    }
}
