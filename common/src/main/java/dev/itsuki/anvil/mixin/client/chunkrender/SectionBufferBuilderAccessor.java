package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.ArrayList;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SectionBufferBuilder.class)
public interface SectionBufferBuilderAccessor {
    @Accessor("buffer")
    ByteBufferBuilder anvil$buffer();

    @Accessor("vertices")
    void anvil$setVertices(int vertices);

    @Accessor("bakedQuads")
    ArrayList<BakedQuad> anvil$bakedQuads();

    @Accessor("bakedQuadCache")
    Object2IntMap<BakedQuad> anvil$bakedQuadCache();
}
