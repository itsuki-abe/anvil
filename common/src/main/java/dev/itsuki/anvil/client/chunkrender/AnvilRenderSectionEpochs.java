package dev.itsuki.anvil.client.chunkrender;

import java.util.concurrent.atomic.AtomicInteger;

public final class AnvilRenderSectionEpochs {
    private static final AtomicInteger MESH_EPOCH = new AtomicInteger(1);
    private static final AtomicInteger VISIBLE_GRAPH_EPOCH = new AtomicInteger(1);
    private static volatile boolean visibleGraphHookActive;

    private AnvilRenderSectionEpochs() {
    }

    public static int meshEpoch() {
        return MESH_EPOCH.get();
    }

    public static void bumpMeshEpoch() {
        MESH_EPOCH.incrementAndGet();
    }

    public static int visibleGraphEpoch() {
        return VISIBLE_GRAPH_EPOCH.get();
    }

    public static void bumpVisibleGraphEpoch() {
        VISIBLE_GRAPH_EPOCH.incrementAndGet();
    }

    public static void markVisibleGraphHookActive() {
        if (!visibleGraphHookActive) {
            visibleGraphHookActive = true;
        }
    }

    public static boolean isVisibleGraphHookActive() {
        return visibleGraphHookActive;
    }
}
