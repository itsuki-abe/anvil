package dev.itsuki.anvil.client.chunkrender;

import java.util.concurrent.atomic.AtomicInteger;

public final class AnvilRenderSectionEpochs {
    private static final AtomicInteger MESH_EPOCH = new AtomicInteger(1);
    private static final AtomicInteger VISIBLE_GRAPH_EPOCH = new AtomicInteger(1);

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
}
