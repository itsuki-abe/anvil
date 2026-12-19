package dev.itsuki.anvil.client.gui;

import dev.itsuki.anvil.client.shader.AnvilShaderPipelineController;
import dev.itsuki.anvil.config.AnvilConfigHolder;

public final class AnvilFogOcclusionState {
    private static final float SAFETY_MARGIN_BLOCKS = 16.0F;
    private static volatile boolean active;
    private static volatile float fogEndDistance = Float.POSITIVE_INFINITY;

    private AnvilFogOcclusionState() {}

    public static void updateFogCutoff(float endDistance, boolean enabled) {
        if (!enabled || !Float.isFinite(endDistance) || endDistance <= 0.0F) {
            active = false;
            fogEndDistance = Float.POSITIVE_INFINITY;
            return;
        }
        fogEndDistance = endDistance;
        active = true;
    }

    public static void clear() {
        active = false;
        fogEndDistance = Float.POSITIVE_INFINITY;
    }

    public static boolean isActive() {
        return active
            && AnvilConfigHolder.get().useFogOcclusion()
            && AnvilShaderPipelineController.status() != AnvilShaderPipelineController.PipelineStatus.ACTIVE_PACK;
    }

    public static float fogEndDistance() {
        return fogEndDistance;
    }

    public static boolean isOutsideFog(
        double camX,
        double camY,
        double camZ,
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ
    ) {
        if (!isActive()) {
            return false;
        }
        float end = fogEndDistance;
        if (!Float.isFinite(end) || end <= 0.0F) {
            return false;
        }
        return isOutsideFogDistance(camX, camY, camZ, minX, minY, minZ, maxX, maxY, maxZ, end, SAFETY_MARGIN_BLOCKS);
    }

    public static boolean isOutsideFogDistance(
        double camX,
        double camY,
        double camZ,
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ,
        float endDistance,
        float margin
    ) {
        double nx = camX < minX ? minX : (Math.min(camX, maxX));
        double ny = camY < minY ? minY : (Math.min(camY, maxY));
        double nz = camZ < minZ ? minZ : (Math.min(camZ, maxZ));
        double dx = nx - camX;
        double dy = ny - camY;
        double dz = nz - camZ;
        double cutoff = (double) endDistance + (double) Math.max(0.0F, margin);
        return (dx * dx + dy * dy + dz * dz) > (cutoff * cutoff);
    }
}
