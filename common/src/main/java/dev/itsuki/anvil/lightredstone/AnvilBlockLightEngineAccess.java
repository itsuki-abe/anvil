package dev.itsuki.anvil.lightredstone;

import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;

public interface AnvilBlockLightEngineAccess {
    AnvilBlockLightBridge anvilEnsureLightBridge();

    AnvilSkyLightBridge anvilEnsureSkyLightBridge();

    void anvilCloseLightBridge();

    LightChunk anvilGetChunkForLight(int chunkX, int chunkZ);

    void anvilClearLightChunkCache();

    LayerLightSectionStorage<?> anvilGetLightStorage();

    LongOpenHashSet anvilGetBlockNodesToCheck();

    LongArrayFIFOQueue anvilGetDecreaseQueue();

    LongArrayFIFOQueue anvilGetIncreaseQueue();
}
