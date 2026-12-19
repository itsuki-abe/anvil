package dev.itsuki.anvil.mixin.client.culling;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.itsuki.anvil.client.chunkrender.AnvilRenderSectionFastAccess;
import dev.itsuki.anvil.client.culling.AnvilBatchCullBuffer;
import dev.itsuki.anvil.client.culling.AnvilClientOcclusionCache;
import dev.itsuki.anvil.client.culling.AnvilEntityCullClassifier;
import dev.itsuki.anvil.client.culling.AnvilLevelExtractorCullAccess;
import dev.itsuki.anvil.client.culling.CullingLayouts;
import dev.itsuki.anvil.client.culling.CullingNative;
import dev.itsuki.anvil.client.platform.ClientPlatformHooks;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.SortedSet;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.util.Util;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelExtractor.class)
public abstract class LevelExtractorMixin implements AnvilLevelExtractorCullAccess {
    @Unique
    private static final double ANVIL_ENTITY_INFLATE_MARGIN = 0.5D;

    @Unique
    private static final double ANVIL_BLOCK_ENTITY_INFLATE_MARGIN = 1.0D;

    @Unique
    private static final double ANVIL_MIN_OCCLUSION_DIST_SQ = 16.0D;

    @Unique
    private static final int ANVIL_MAX_DDA_STEPS = 128;

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    @Final
    private LevelRenderer levelRenderer;

    @Shadow
    private ClientLevel level;

    @Shadow
    private EntityRenderState extractEntity(Entity entity, float partialTick) {
        throw new AssertionError();
    }

    @Shadow
    private void extractVisibleEntities(
        Camera camera,
        Frustum frustum,
        DeltaTracker deltaTracker,
        LevelRenderState levelRenderState
    ) {
        throw new AssertionError();
    }

    @Shadow
    private void extractVisibleBlockEntities(
        Camera camera,
        float partialTick,
        LevelRenderState levelRenderState
    ) {
        throw new AssertionError();
    }

    @Unique
    private final AnvilClientOcclusionCache anvil$occlusionCache = new AnvilClientOcclusionCache();

    @Unique
    private final AnvilBatchCullBuffer anvil$cullBuffer = new AnvilBatchCullBuffer();

    @Unique
    private Entity[] anvil$entityCandidates = new Entity[256];

    @Unique
    private float[] anvil$entityPartialTicks = new float[256];

    @Unique
    private int[] anvil$entityBatchSlots = new int[256];

    @Unique
    private BlockEntity[] anvil$blockEntityCandidates = new BlockEntity[256];

    @Override
    public void anvil$extractEntitiesAndBlockEntities(
        Camera camera,
        Frustum frustum,
        DeltaTracker deltaTracker,
        float partialTick,
        LevelRenderState targetState
    ) {
        targetState.entityRenderStates.clear();
        targetState.blockEntityRenderStates.clear();
        targetState.lastEntityRenderStateCount = 0;
        Vec3 camPos = camera.position();
        this.levelRenderer.blockEntityRenderDispatcher().prepare(camPos);
        this.levelRenderer.entityRenderDispatcher().prepare(camera, this.minecraft.crosshairPickEntity);
        this.extractVisibleEntities(camera, frustum, deltaTracker, targetState);
        this.extractVisibleBlockEntities(camera, partialTick, targetState);
    }

    @Inject(method = "setLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V", at = @At("HEAD"))
    private void anvil$onSetLevel(ClientLevel newLevel, CallbackInfo ci) {
        this.anvil$occlusionCache.setLevel(newLevel);
        if (newLevel == null) {
            this.anvil$cullBuffer.close();
        }
    }

    @Inject(method = "allChanged()V", at = @At("HEAD"))
    private void anvil$onAllChanged(CallbackInfo ci) {
        this.anvil$occlusionCache.invalidateAll();
    }

    @Inject(method = "setSectionDirty(IIIZ)V", at = @At("HEAD"))
    private void anvil$onSetSectionDirty(int sectionX, int sectionY, int sectionZ, boolean reRenderOnMainThread, CallbackInfo ci) {
        this.anvil$occlusionCache.markSectionDirty(sectionX, sectionY, sectionZ);
    }

    @Inject(
        method = "extractVisibleEntities(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$extractVisibleEntitiesNative(
        Camera camera,
        Frustum frustum,
        DeltaTracker deltaTracker,
        LevelRenderState levelRenderState,
        CallbackInfo ci
    ) {
        ClientLevel activeLevel = this.level;
        if (activeLevel == null || frustum == null || this.minecraft.level == null) {
            return;
        }
        if (!dev.itsuki.anvil.config.AnvilConfigHolder.get().useEntityCulling()
            || !ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)) {
            return;
        }

        Matrix4f frustumMatrix = ((FrustumAccessor) frustum).anvil$getMatrix();
        if (frustumMatrix == null) {
            return;
        }

        Vec3 camPos = camera.position();
        double camX = camPos.x();
        double camY = camPos.y();
        double camZ = camPos.z();

        TickRateManager tickRateManager = this.minecraft.level.tickRateManager();
        boolean tickRunsNormally = tickRateManager.runsNormally();
        float normalPartialTick = deltaTracker.getGameTimeDeltaPartialTick(true);
        int effectiveRenderDist = this.minecraft.options.getEffectiveRenderDistance();
        double viewScale = Math.clamp((double) effectiveRenderDist / 8.0D, 1.0D, 2.5D)
            * this.minecraft.options.entityDistanceScaling().get();
        Entity.setViewScale(viewScale);
        long fadeDurationMs = Util.toMillis(this.minecraft.options.chunkSectionFadeInTime().get());

        Entity cameraEntity = camera.entity();
        boolean cameraDetached = camera.isDetached();
        LocalPlayer localPlayer = this.minecraft.player;
        EntityRenderDispatcher dispatcher = this.levelRenderer.entityRenderDispatcher();
        ClientPlatformHooks platformHooks = ClientPlatformHooks.current();

        int candidateCount = 0;
        int batchCount = 0;
        EntityRenderer<?, ?> prevRenderer = null;
        boolean prevCustomShouldRender = false;

        try {
            for (Entity entity : activeLevel.entitiesForRendering()) {
                if (entity == cameraEntity && !cameraDetached) {
                    if (!(cameraEntity instanceof LivingEntity living) || !living.isSleeping()) {
                        continue;
                    }
                }
                if (entity instanceof LocalPlayer
                    && cameraEntity != entity
                    && !platformHooks.shouldRenderDetachedLocalPlayer(entity, localPlayer)) {
                    continue;
                }

                float partialTick = tickRunsNormally ? normalPartialTick : deltaTracker.getGameTimeDeltaPartialTick(!tickRateManager.isEntityFrozen(entity));

                if (localPlayer != null && entity.hasIndirectPassenger(localPlayer)) {
                    anvil$ensureEntityStagingCapacity(candidateCount + 1);
                    this.anvil$entityCandidates[candidateCount] = entity;
                    this.anvil$entityPartialTicks[candidateCount] = partialTick;
                    this.anvil$entityBatchSlots[candidateCount] = -1;
                    candidateCount++;
                    continue;
                }

                EntityRenderer<? super Entity, ?> renderer = dispatcher.getRenderer(entity);
                if (renderer == null) {
                    continue;
                }

                boolean customShouldRender;
                if (renderer == prevRenderer) {
                    customShouldRender = prevCustomShouldRender;
                } else {
                    customShouldRender = AnvilEntityCullClassifier.hasCustomShouldRender(renderer.getClass());
                    prevRenderer = renderer;
                    prevCustomShouldRender = customShouldRender;
                }

                if (customShouldRender) {
                    if (dispatcher.shouldRender(entity, frustum, camX, camY, camZ, partialTick)) {
                        anvil$ensureEntityStagingCapacity(candidateCount + 1);
                        this.anvil$entityCandidates[candidateCount] = entity;
                        this.anvil$entityPartialTicks[candidateCount] = partialTick;
                        this.anvil$entityBatchSlots[candidateCount] = -1;
                        candidateCount++;
                    }
                    continue;
                }

                if (!entity.shouldRender(camX, camY, camZ)) {
                    continue;
                }

                EntityRendererAccessor rendererAcc = (EntityRendererAccessor) renderer;
                if (!rendererAcc.anvil$invokeAffectedByCulling(entity)) {
                    anvil$ensureEntityStagingCapacity(candidateCount + 1);
                    this.anvil$entityCandidates[candidateCount] = entity;
                    this.anvil$entityPartialTicks[candidateCount] = partialTick;
                    this.anvil$entityBatchSlots[candidateCount] = -1;
                    candidateCount++;
                    continue;
                }

                if ((entity instanceof Leashable leashable && leashable.getLeashHolder() != null)
                    || this.minecraft.shouldEntityAppearGlowing(entity)) {
                    if (dispatcher.shouldRender(entity, frustum, camX, camY, camZ, partialTick)) {
                        anvil$ensureEntityStagingCapacity(candidateCount + 1);
                        this.anvil$entityCandidates[candidateCount] = entity;
                        this.anvil$entityPartialTicks[candidateCount] = partialTick;
                        this.anvil$entityBatchSlots[candidateCount] = -1;
                        candidateCount++;
                    }
                    continue;
                }

                int maxCullDist = dev.itsuki.anvil.config.AnvilConfigHolder.get().entityCullingMaxDistance();
                if (maxCullDist > 0) {
                    double dx = entity.getX() - camX;
                    double dy = entity.getY() - camY;
                    double dz = entity.getZ() - camZ;
                    double maxDistSq = (double) maxCullDist * (double) maxCullDist;
                    if ((dx * dx + dy * dy + dz * dz) > maxDistSq) {
                        continue;
                    }
                }

                AABB box = rendererAcc.anvil$invokeGetBoundingBoxForCulling(entity, partialTick);
                double minX = box.minX;
                double minY = box.minY;
                double minZ = box.minZ;
                double maxX = box.maxX;
                double maxY = box.maxY;
                double maxZ = box.maxZ;
                boolean hasNaN = Double.isNaN(minX) || Double.isNaN(minY) || Double.isNaN(minZ)
                    || Double.isNaN(maxX) || Double.isNaN(maxY) || Double.isNaN(maxZ);
                boolean hasInf = !hasNaN && (Double.isInfinite(minX) || Double.isInfinite(minY) || Double.isInfinite(minZ)
                    || Double.isInfinite(maxX) || Double.isInfinite(maxY) || Double.isInfinite(maxZ));
                if (!hasInf) {
                    double ix0 = minX - ANVIL_ENTITY_INFLATE_MARGIN;
                    double iy0 = minY - ANVIL_ENTITY_INFLATE_MARGIN;
                    double iz0 = minZ - ANVIL_ENTITY_INFLATE_MARGIN;
                    double ix1 = maxX + ANVIL_ENTITY_INFLATE_MARGIN;
                    double iy1 = maxY + ANVIL_ENTITY_INFLATE_MARGIN;
                    double iz1 = maxZ + ANVIL_ENTITY_INFLATE_MARGIN;
                    if (hasNaN
                        || Double.isNaN(ix0) || Double.isNaN(iy0) || Double.isNaN(iz0)
                        || Double.isNaN(ix1) || Double.isNaN(iy1) || Double.isNaN(iz1)
                        || ((ix1 - ix0) + (iy1 - iy0) + (iz1 - iz0)) / 3.0D == 0.0D) {
                        double ex = entity.getX();
                        double ey = entity.getY();
                        double ez = entity.getZ();
                        minX = ex - 1.5D;
                        minY = ey - 1.5D;
                        minZ = ez - 1.5D;
                        maxX = ex + 1.5D;
                        maxY = ey + 1.5D;
                        maxZ = ez + 1.5D;
                    }
                }

                this.anvil$cullBuffer.ensureCapacity(batchCount + 1);
                this.anvil$cullBuffer.stageBox(batchCount, minX, minY, minZ, maxX, maxY, maxZ);

                anvil$ensureEntityStagingCapacity(candidateCount + 1);
                this.anvil$entityCandidates[candidateCount] = entity;
                this.anvil$entityPartialTicks[candidateCount] = partialTick;
                this.anvil$entityBatchSlots[candidateCount] = batchCount;
                candidateCount++;
                batchCount++;
            }

            int faultMode = CullingNative.faultMode();
            if (batchCount > 0) {
                boolean sameOrigin = camera.getCapturedFrustum() == null
                    && frustum.getCamX() == camX
                    && frustum.getCamY() == camY
                    && frustum.getCamZ() == camZ;

                int sectionCount = 0;
                MemorySegment sortedSections = MemorySegment.NULL;
                if (sameOrigin) {
                    sectionCount = this.anvil$occlusionCache.prepareForCameraFast(
                        activeLevel,
                        SectionPos.blockToSectionCoord(camX),
                        SectionPos.blockToSectionCoord(camY),
                        SectionPos.blockToSectionCoord(camZ),
                        effectiveRenderDist
                    );
                    if (sectionCount > 0) {
                        sortedSections = this.anvil$occlusionCache.sortedSectionsSegmentFast();
                    }
                }

                int flags = (sameOrigin && sectionCount > 0) ? CullingLayouts.ANVIL_CULL_FLAG_ENABLE_OCCLUSION : 0;
                this.anvil$cullBuffer.writeParams(
                    frustum.getCamX(),
                    frustum.getCamY(),
                    frustum.getCamZ(),
                    ANVIL_ENTITY_INFLATE_MARGIN,
                    ANVIL_MIN_OCCLUSION_DIST_SQ,
                    frustumMatrix,
                    ANVIL_MAX_DDA_STEPS,
                    flags,
                    faultMode
                );

                int rc = CullingNative.invokeRuntimeCullAabbs(
                    this.anvil$cullBuffer.paramsSegment(),
                    this.anvil$cullBuffer.minX(),
                    this.anvil$cullBuffer.minY(),
                    this.anvil$cullBuffer.minZ(),
                    this.anvil$cullBuffer.maxX(),
                    this.anvil$cullBuffer.maxY(),
                    this.anvil$cullBuffer.maxZ(),
                    batchCount,
                    sortedSections,
                    sectionCount,
                    this.anvil$cullBuffer.visibleFlags(),
                    this.anvil$cullBuffer.statsSegment()
                );
                if (rc != AnvilLayouts.ANVIL_OK) {
                    return;
                }
                this.anvil$cullBuffer.pullVisibleFlags(batchCount);
            }

            for (int i = 0; i < candidateCount; i++) {
                int slot = this.anvil$entityBatchSlots[i];
                boolean visible = slot < 0
                    ? (faultMode != CullingLayouts.ANVIL_CULL_FAULT_FORCE_OCCLUDED)
                    : this.anvil$cullBuffer.isVisibleCached(slot);
                if (!visible) {
                    continue;
                }
                Entity entity = this.anvil$entityCandidates[i];
                BlockPos blockPos = entity.blockPosition();
                if (!activeLevel.isOutsideBuildHeight(blockPos.getY())
                    && !this.levelRenderer.isSectionCompiledAndVisible(blockPos, fadeDurationMs)) {
                    continue;
                }
                if (entity.tickCount == 0) {
                    entity.xOld = entity.getX();
                    entity.yOld = entity.getY();
                    entity.zOld = entity.getZ();
                }
                levelRenderState.entityRenderStates.add(this.extractEntity(entity, this.anvil$entityPartialTicks[i]));
            }

            levelRenderState.lastEntityRenderStateCount = levelRenderState.entityRenderStates.size();
            ci.cancel();
        } finally {
            if (candidateCount > 0) {
                Arrays.fill(this.anvil$entityCandidates, 0, candidateCount, null);
            }
        }
    }

    @Inject(
        method = "extractVisibleBlockEntities(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/state/level/LevelRenderState;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$extractVisibleBlockEntitiesNative(
        Camera camera,
        float partialTick,
        LevelRenderState levelRenderState,
        CallbackInfo ci
    ) {
        ClientLevel activeLevel = this.level;
        if (activeLevel == null) {
            return;
        }
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)) {
            return;
        }

        Frustum frustum = camera.getCullFrustum();
        if (frustum == null) {
            return;
        }
        Matrix4f frustumMatrix = ((FrustumAccessor) frustum).anvil$getMatrix();
        if (frustumMatrix == null) {
            return;
        }

        Vec3 camPos = camera.position();
        double camX = camPos.x();
        double camY = camPos.y();
        double camZ = camPos.z();
        long fadeDurationMs = Util.toMillis(this.minecraft.options.chunkSectionFadeInTime().get());
        BlockEntityRenderDispatcher dispatcher = this.levelRenderer.blockEntityRenderDispatcher();
        ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections = this.levelRenderer.visibleSections();
        ClientPlatformHooks platformHooks = ClientPlatformHooks.current();

        long nowMs = Util.getMillis();
        int batchCount = 0;
        try {
            Object[] visibleArr = visibleSections.elements();
            for (int s = 0, sLen = visibleSections.size(); s < sLen; s++) {
                Object rawSection = visibleArr[s];
                SectionRenderDispatcher.RenderSection section = (SectionRenderDispatcher.RenderSection) rawSection;
                List<BlockEntity> renderable = (rawSection instanceof AnvilRenderSectionFastAccess fastSec)
                    ? fastSec.anvil$renderableBlockEntities()
                    : section.getSectionMesh().getRenderableBlockEntities();
                if (renderable == null || renderable.isEmpty()) {
                    continue;
                }
                if (section.getVisibility(nowMs, fadeDurationMs) < 0.3F) {
                    continue;
                }
                for (int b = 0, bLen = renderable.size(); b < bLen; b++) {
                    BlockEntity be = renderable.get(b);
                    BlockEntityRenderer<BlockEntity, BlockEntityRenderState> renderer = dispatcher.getRenderer(be);
                    if (renderer == null) {
                        continue;
                    }
                    if (!be.hasLevel() || !be.getType().isValid(be.getBlockState())) {
                        continue;
                    }
                    if (renderer.shouldRenderOffScreen()) {
                        continue;
                    }
                    if (!renderer.shouldRender(be, camPos)) {
                        continue;
                    }

                    AABB renderBounds = platformHooks.getBlockEntityRenderBounds(renderer, be);

                    this.anvil$cullBuffer.ensureCapacity(batchCount + 1);
                    this.anvil$cullBuffer.stageBox(
                        batchCount,
                        renderBounds.minX,
                        renderBounds.minY,
                        renderBounds.minZ,
                        renderBounds.maxX,
                        renderBounds.maxY,
                        renderBounds.maxZ
                    );

                    anvil$ensureBlockEntityStagingCapacity(batchCount + 1);
                    this.anvil$blockEntityCandidates[batchCount] = be;
                    batchCount++;
                }
            }

            if (batchCount > 0) {
                boolean sameOrigin = camera.getCapturedFrustum() == null
                    && frustum.getCamX() == camX
                    && frustum.getCamY() == camY
                    && frustum.getCamZ() == camZ;

                int sectionCount = 0;
                MemorySegment sortedSections = MemorySegment.NULL;
                if (sameOrigin) {
                    sectionCount = this.anvil$occlusionCache.prepareForCameraFast(
                        activeLevel,
                        SectionPos.blockToSectionCoord(camX),
                        SectionPos.blockToSectionCoord(camY),
                        SectionPos.blockToSectionCoord(camZ),
                        this.minecraft.options.getEffectiveRenderDistance()
                    );
                    if (sectionCount > 0) {
                        sortedSections = this.anvil$occlusionCache.sortedSectionsSegmentFast();
                    }
                }

                int flags = CullingLayouts.ANVIL_CULL_FLAG_EXCLUDE_TARGET_VOXEL;
                if (sameOrigin && sectionCount > 0) {
                    flags |= CullingLayouts.ANVIL_CULL_FLAG_ENABLE_OCCLUSION;
                }

                this.anvil$cullBuffer.writeParams(
                    frustum.getCamX(),
                    frustum.getCamY(),
                    frustum.getCamZ(),
                    ANVIL_BLOCK_ENTITY_INFLATE_MARGIN,
                    ANVIL_MIN_OCCLUSION_DIST_SQ,
                    frustumMatrix,
                    ANVIL_MAX_DDA_STEPS,
                    flags,
                    CullingNative.faultMode()
                );

                int rc = CullingNative.invokeRuntimeCullAabbs(
                    this.anvil$cullBuffer.paramsSegment(),
                    this.anvil$cullBuffer.minX(),
                    this.anvil$cullBuffer.minY(),
                    this.anvil$cullBuffer.minZ(),
                    this.anvil$cullBuffer.maxX(),
                    this.anvil$cullBuffer.maxY(),
                    this.anvil$cullBuffer.maxZ(),
                    batchCount,
                    sortedSections,
                    sectionCount,
                    this.anvil$cullBuffer.visibleFlags(),
                    this.anvil$cullBuffer.statsSegment()
                );
                if (rc != AnvilLayouts.ANVIL_OK) {
                    return;
                }
                this.anvil$cullBuffer.pullVisibleFlags(batchCount);

                PoseStack poseStack = null;
                boolean anyDestruction = !activeLevel.destructionProgress().isEmpty();
                for (int i = 0; i < batchCount; i++) {
                    if (!this.anvil$cullBuffer.isVisibleCached(i)) {
                        continue;
                    }
                    BlockEntity be = this.anvil$blockEntityCandidates[i];
                    ModelFeatureRenderer.CrumblingOverlay crumbling = null;
                    if (anyDestruction) {
                        BlockPos pos = be.getBlockPos();
                        SortedSet<BlockDestructionProgress> breaking = activeLevel.destructionProgress().get(pos.asLong());
                        if (breaking != null && !breaking.isEmpty()) {
                            if (poseStack == null) {
                                poseStack = new PoseStack();
                            }
                            poseStack.pushPose();
                            poseStack.translate((double) pos.getX() - camX, (double) pos.getY() - camY, (double) pos.getZ() - camZ);
                            crumbling = new ModelFeatureRenderer.CrumblingOverlay(breaking.last().getProgress(), poseStack.last());
                            poseStack.popPose();
                        }
                    }
                    BlockEntityRenderState state = dispatcher.tryExtractRenderState(be, partialTick, crumbling, false);
                    if (state != null) {
                        levelRenderState.blockEntityRenderStates.add(state);
                    }
                }
            }

            Iterator<BlockEntity> globalIt = activeLevel.getGloballyRenderedBlockEntities().iterator();
            while (globalIt.hasNext()) {
                BlockEntity globalBe = globalIt.next();
                if (globalBe.isRemoved()) {
                    globalIt.remove();
                    continue;
                }
                BlockEntityRenderState state = platformHooks.tryExtractGlobalBlockEntity(dispatcher, globalBe, partialTick, true, frustum);
                if (state != null) {
                    levelRenderState.blockEntityRenderStates.add(state);
                }
            }

            ci.cancel();
        } finally {
            if (batchCount > 0) {
                Arrays.fill(this.anvil$blockEntityCandidates, 0, batchCount, null);
            }
        }
    }

    @Unique
    private void anvil$ensureEntityStagingCapacity(int required) {
        if (required <= this.anvil$entityCandidates.length) {
            return;
        }
        int next = this.anvil$entityCandidates.length;
        while (next < required) {
            next <<= 1;
        }
        this.anvil$entityCandidates = Arrays.copyOf(this.anvil$entityCandidates, next);
        this.anvil$entityPartialTicks = Arrays.copyOf(this.anvil$entityPartialTicks, next);
        this.anvil$entityBatchSlots = Arrays.copyOf(this.anvil$entityBatchSlots, next);
    }

    @Unique
    private void anvil$ensureBlockEntityStagingCapacity(int required) {
        if (required <= this.anvil$blockEntityCandidates.length) {
            return;
        }
        int next = this.anvil$blockEntityCandidates.length;
        while (next < required) {
            next <<= 1;
        }
        this.anvil$blockEntityCandidates = Arrays.copyOf(this.anvil$blockEntityCandidates, next);
    }
}
