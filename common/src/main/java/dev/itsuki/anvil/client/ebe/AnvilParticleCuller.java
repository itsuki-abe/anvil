package dev.itsuki.anvil.client.ebe;

import dev.itsuki.anvil.client.culling.AnvilBatchCullBuffer;
import dev.itsuki.anvil.client.culling.AnvilClientOcclusionCache;
import dev.itsuki.anvil.client.culling.CullingLayouts;
import dev.itsuki.anvil.client.culling.CullingNative;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.mixin.client.culling.FrustumAccessor;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.platform.PlatformBridge;
import java.lang.foreign.MemorySegment;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

public final class AnvilParticleCuller {
    public static final double DEFAULT_INFLATE_MARGIN = 0.25D;
    public static final double DEFAULT_MIN_OCCLUSION_DIST_SQ = 4.0D;
    public static final int DEFAULT_MAX_DDA_STEPS = 48;
    public static final int MIN_BATCH_SIZE = 8;

    private static final String PARTICLE_CORE_MOD_ID = "particle_core";
    private static final AtomicLong SPAWN_COUNTER = new AtomicLong();
    private static final ThreadLocal<AnvilBatchCullBuffer> BATCH_BUFFER =
        ThreadLocal.withInitial(AnvilBatchCullBuffer::new);
    private static final AnvilClientOcclusionCache OCCLUSION_CACHE = new AnvilClientOcclusionCache();

    private static volatile Frustum currentFrustum;
    private static volatile double currentCamX;
    private static volatile double currentCamY;
    private static volatile double currentCamZ;
    private static volatile int currentSectionCount;
    private static volatile long culledParticleCount;
    private static volatile long testedParticleCount;

    private AnvilParticleCuller() {}

    public static boolean shouldSpawnParticle(int particlePercent, long sampleIndex) {
        if (particlePercent >= 100) {
            return true;
        }
        if (particlePercent <= 0) {
            return false;
        }
        long slot = Math.floorMod(sampleIndex * 73L, 100L);
        return slot < particlePercent;
    }

    public static boolean shouldAllowParticleSpawn() {
        int percent = AnvilConfigHolder.get().particlePercent();
        if (percent >= 100) {
            return true;
        }
        if (percent <= 0) {
            return false;
        }
        return shouldSpawnParticle(percent, SPAWN_COUNTER.getAndIncrement());
    }

    public static boolean isOcclusionCullingActive() {
        if (!AnvilConfigHolder.get().cullParticles()) {
            return false;
        }
        if (PlatformBridge.current().isModLoaded(PARTICLE_CORE_MOD_ID)) {
            return false;
        }
        return ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
    }

    public static void beginExtract(ClientLevel level, Camera camera, Frustum frustum) {
        currentFrustum = frustum;
        if (camera == null) {
            currentSectionCount = 0;
            return;
        }
        Vec3 pos = camera.position();
        currentCamX = pos.x;
        currentCamY = pos.y;
        currentCamZ = pos.z;
        if (level != null && isOcclusionCullingActive()) {
            int secX = SectionPos.posToSectionCoord(pos.x);
            int secY = SectionPos.posToSectionCoord(pos.y);
            int secZ = SectionPos.posToSectionCoord(pos.z);
            currentSectionCount = OCCLUSION_CACHE.prepareForCameraFast(level, secX, secY, secZ, 8);
        } else {
            currentSectionCount = 0;
        }
    }

    public static Frustum currentFrustum() {
        return currentFrustum;
    }

    public static int currentSectionCount() {
        return currentSectionCount;
    }

    public static AnvilBatchCullBuffer batchBuffer() {
        return BATCH_BUFFER.get();
    }

    public static AnvilClientOcclusionCache occlusionCache() {
        return OCCLUSION_CACHE;
    }

    public static int executeBatchCull(
        AnvilBatchCullBuffer buffer,
        int count,
        Frustum frustum,
        double camX,
        double camY,
        double camZ,
        MemorySegment sortedSections,
        int sectionCount
    ) {
        if (count <= 0 || frustum == null || buffer == null) {
            return AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED;
        }
        Matrix4f matrix = ((FrustumAccessor) frustum).anvil$getMatrix();
        if (matrix == null) {
            return AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED;
        }
        int flags = sectionCount > 0 && sortedSections != null && !MemorySegment.NULL.equals(sortedSections)
            ? CullingLayouts.ANVIL_CULL_FLAG_ENABLE_OCCLUSION
            : 0;
        buffer.writeParams(
            camX,
            camY,
            camZ,
            DEFAULT_INFLATE_MARGIN,
            DEFAULT_MIN_OCCLUSION_DIST_SQ,
            matrix,
            DEFAULT_MAX_DDA_STEPS,
            flags,
            CullingNative.faultMode()
        );
        int rc = CullingNative.invokeRuntimeCullAabbs(
            buffer.paramsSegment(),
            buffer.minX(),
            buffer.minY(),
            buffer.minZ(),
            buffer.maxX(),
            buffer.maxY(),
            buffer.maxZ(),
            count,
            sortedSections != null ? sortedSections : MemorySegment.NULL,
            sectionCount,
            buffer.visibleFlags(),
            buffer.statsSegment()
        );
        if (rc == AnvilLayouts.ANVIL_OK) {
            buffer.pullVisibleFlags(count);
        }
        return rc;
    }

    public static void recordBatchStats(int tested, int culled) {
        testedParticleCount += tested;
        culledParticleCount += culled;
    }

    public static long testedParticleCount() {
        return testedParticleCount;
    }

    public static long culledParticleCount() {
        return culledParticleCount;
    }

    public static void resetStats() {
        SPAWN_COUNTER.set(0L);
        testedParticleCount = 0L;
        culledParticleCount = 0L;
    }

    public static double currentCamX() {
        return currentCamX;
    }

    public static double currentCamY() {
        return currentCamY;
    }

    public static double currentCamZ() {
        return currentCamZ;
    }
}
