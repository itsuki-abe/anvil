package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.itsuki.anvil.client.chunkrender.AnvilDynamicGpuDataAccess;
import dev.itsuki.anvil.client.chunkrender.AnvilDynamicStorageMappedAccess;
import dev.itsuki.anvil.client.chunkrender.AnvilDynamicStorageNonMappedAccess;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.DynamicGpuDataStorage;
import net.minecraft.client.renderer.DynamicGpuDataStorageMapped;
import net.minecraft.client.renderer.DynamicGpuDataStorageNonMapped;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(DynamicGpuData.class)
public abstract class DynamicGpuDataMixin implements AnvilDynamicGpuDataAccess {
    @Shadow
    private DynamicGpuDataStorage<DynamicGpuData.ChunkSectionInfo> chunkSections;

    @Shadow
    private DynamicGpuDataStorageMapped<DynamicGpuData.IndexedDraw> chunkSectionsCommandBuffer;

    @Override
    public GpuBufferSlice anvil$writeChunkSectionsDirect(ByteBuffer src, int count) {
        if (this.chunkSections != null && (this.chunkSections.usage() & 32) == 0) {
            this.chunkSections.close();
            this.chunkSections = null;
        }
        if (this.chunkSections == null) {
            this.chunkSections = new DynamicGpuDataStorageNonMapped<>(
                "Chunk Sections Instanced",
                DynamicGpuData.CHUNK_SECTION_UBO_SIZE,
                32,
                2
            );
        }
        return ((AnvilDynamicStorageNonMappedAccess) this.chunkSections).anvil$writeRawBlocks(src, count);
    }

    @Override
    public GpuBufferSlice[] anvil$writeChunkSectionCommandsDirect(
        int[][] groupDrawData,
        int[] groupDrawCounts,
        boolean[] groupReverse,
        int groupCount,
        int totalDraws
    ) {
        if (this.chunkSectionsCommandBuffer == null) {
            this.chunkSectionsCommandBuffer = new DynamicGpuDataStorageMapped<>(
                "Chunk Sections Command Buffer",
                20,
                512,
                2
            );
        }
        return ((AnvilDynamicStorageMappedAccess) (Object) this.chunkSectionsCommandBuffer).anvil$writeIndexedDrawGroups(
            groupDrawData,
            groupDrawCounts,
            groupReverse,
            groupCount,
            totalDraws
        );
    }

    @Override
    public GpuBufferSlice[] anvil$writeChunkSectionCommandsContiguous(
        ByteBuffer contiguousCommands,
        int[] groupDrawCounts,
        int groupCount,
        int totalDraws
    ) {
        if (this.chunkSectionsCommandBuffer == null) {
            this.chunkSectionsCommandBuffer = new DynamicGpuDataStorageMapped<>(
                "Chunk Sections Command Buffer",
                20,
                512,
                2
            );
        }
        return ((AnvilDynamicStorageMappedAccess) (Object) this.chunkSectionsCommandBuffer).anvil$writeContiguousDrawGroups(
            contiguousCommands,
            groupDrawCounts,
            groupCount,
            totalDraws
        );
    }
}
