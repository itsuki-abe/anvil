package dev.itsuki.anvil.client.ebe;

import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;

public final class AnvilMoreCulling {
    public static final double BEACON_BEAM_HALF_WIDTH = 0.5D;

    private AnvilMoreCulling() {}

    public static boolean shouldCullSignText(double distSq, int maxDistance) {
        if (maxDistance <= 0) {
            return true;
        }
        double limitSq = (double) maxDistance * (double) maxDistance;
        return distSq > limitSq;
    }

    public static boolean shouldCullItemFrame(double distSq, int maxDistance) {
        if (maxDistance <= 0) {
            return true;
        }
        double limitSq = (double) maxDistance * (double) maxDistance;
        return distSq > limitSq;
    }

    public static boolean shouldCullBeaconBeam(Frustum frustum, double bx, double by, double bz, double maxRenderY) {
        if (frustum == null) {
            return false;
        }
        double topY = Math.max(by + 1.0D, maxRenderY);
        AABB beamBox = new AABB(
            bx - BEACON_BEAM_HALF_WIDTH,
            by,
            bz - BEACON_BEAM_HALF_WIDTH,
            bx + 1.0D + BEACON_BEAM_HALF_WIDTH,
            topY,
            bz + 1.0D + BEACON_BEAM_HALF_WIDTH
        );
        return !frustum.isVisible(beamBox);
    }
}
