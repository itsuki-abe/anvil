package dev.itsuki.anvil.client.gui;

import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import java.util.concurrent.ConcurrentHashMap;

public final class AnvilTranslucentSortState {
    private static final int MAX_TRACKED_SECTIONS = 4096;
    private static final ConcurrentHashMap<Long, double[]> LAST_SORT_BY_SECTION = new ConcurrentHashMap<>();

    private AnvilTranslucentSortState() {}

    public static void reset() {
        LAST_SORT_BY_SECTION.clear();
    }

    public static boolean shouldSkipSort(double camX, double camY, double camZ) {
        return shouldSkipSort(0L, camX, camY, camZ);
    }

    public static boolean shouldSkipSort(long sectionNode, double camX, double camY, double camZ) {
        AnvilConfig cfg = AnvilConfigHolder.get();
        if (!cfg.translucentFaceSorting()) {
            return true;
        }
        float delta = cfg.translucentSortCameraDelta();
        if (delta <= 0.0F) {
            record(sectionNode, camX, camY, camZ);
            return false;
        }
        double[] prev = LAST_SORT_BY_SECTION.get(sectionNode);
        if (prev == null) {
            record(sectionNode, camX, camY, camZ);
            return false;
        }
        double dx = camX - prev[0];
        double dy = camY - prev[1];
        double dz = camZ - prev[2];
        if ((dx * dx + dy * dy + dz * dz) < ((double) delta * (double) delta)) {
            return true;
        }
        prev[0] = camX;
        prev[1] = camY;
        prev[2] = camZ;
        return false;
    }

    private static void record(long sectionNode, double camX, double camY, double camZ) {
        if (LAST_SORT_BY_SECTION.size() >= MAX_TRACKED_SECTIONS) {
            LAST_SORT_BY_SECTION.clear();
        }
        LAST_SORT_BY_SECTION.put(sectionNode, new double[] {camX, camY, camZ});
    }
}
