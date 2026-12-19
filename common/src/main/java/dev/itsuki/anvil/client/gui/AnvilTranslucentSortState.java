package dev.itsuki.anvil.client.gui;

import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;

public final class AnvilTranslucentSortState {
    private static volatile double lastCamX = Double.NaN;
    private static volatile double lastCamY = Double.NaN;
    private static volatile double lastCamZ = Double.NaN;

    private AnvilTranslucentSortState() {}

    public static void reset() {
        lastCamX = Double.NaN;
        lastCamY = Double.NaN;
        lastCamZ = Double.NaN;
    }

    public static boolean shouldSkipSort(double camX, double camY, double camZ) {
        AnvilConfig cfg = AnvilConfigHolder.get();
        if (!cfg.translucentFaceSorting()) {
            return true;
        }
        float delta = cfg.translucentSortCameraDelta();
        if (delta <= 0.0F) {
            updatePosition(camX, camY, camZ);
            return false;
        }
        double lx = lastCamX;
        double ly = lastCamY;
        double lz = lastCamZ;
        if (Double.isNaN(lx) || Double.isNaN(ly) || Double.isNaN(lz)) {
            updatePosition(camX, camY, camZ);
            return false;
        }
        double dx = camX - lx;
        double dy = camY - ly;
        double dz = camZ - lz;
        if ((dx * dx + dy * dy + dz * dz) < ((double) delta * (double) delta)) {
            return true;
        }
        updatePosition(camX, camY, camZ);
        return false;
    }

    private static void updatePosition(double camX, double camY, double camZ) {
        lastCamX = camX;
        lastCamY = camY;
        lastCamZ = camZ;
    }
}
