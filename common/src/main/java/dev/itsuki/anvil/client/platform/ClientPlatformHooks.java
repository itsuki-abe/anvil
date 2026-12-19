package dev.itsuki.anvil.client.platform;

import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import java.util.List;
import java.util.ServiceLoader;
import java.util.function.Function;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;

public interface ClientPlatformHooks {
    AABB INFINITE_BOUNDS = new AABB(
        Double.NEGATIVE_INFINITY,
        Double.NEGATIVE_INFINITY,
        Double.NEGATIVE_INFINITY,
        Double.POSITIVE_INFINITY,
        Double.POSITIVE_INFINITY,
        Double.POSITIVE_INFINITY
    );

    <T extends BlockEntity> AABB getBlockEntityRenderBounds(BlockEntityRenderer<T, ?> renderer, T blockEntity);

    BlockEntityRenderState tryExtractGlobalBlockEntity(
        BlockEntityRenderDispatcher dispatcher,
        BlockEntity globalBe,
        float partialTick,
        boolean isGloballyRendered,
        Frustum frustum
    );

    boolean shouldRenderDetachedLocalPlayer(Entity entity, LocalPlayer localPlayer);

    boolean isStandardVanillaQuad(BakedQuad quad);

    boolean supportsAsyncFastQuit();

    int activeTerrainLighterMode();

    void collectBlockModelParts(
        BlockStateModel model,
        BlockAndTintGetter region,
        BlockPos pos,
        BlockState state,
        RandomSource random,
        List<BlockStateModelPart> outParts
    );

    int getBlockLightEmission(BlockState state, BlockAndTintGetter region, BlockPos pos);

    boolean resolveBlockUseAo(boolean globalAo, BlockStateModelPart firstPart, int selfLightEmission);

    boolean resolvePartUseAo(boolean blockUseAo, BlockStateModelPart part, int selfLightEmission);

    boolean isQuadAmbientOcclusionAllowed(BakedQuad quad);

    boolean shouldRenderBlockFace(
        BlockAndTintGetter region,
        BlockPos pos,
        BlockState state,
        BlockState neighborState,
        Direction direction
    );

    int resolveDynamicBlockTint(BlockState state, BlockAndTintGetter region, BlockPos pos, int tintIndex);

    void renderFluidBlock(
        FluidStateModelSet fluidModelSet,
        FluidRenderer fluidRenderer,
        FluidState fluidState,
        BlockAndTintGetter region,
        BlockPos pos,
        FluidRenderer.Output fluidOutput,
        BlockState blockState
    );

    void writeStandardBakedQuadVertices(long pointer, BakedQuad bakedQuad, int cornerStride);

    void compileSectionAsync(
        SectionRenderDispatcher.RenderSection section,
        RenderSectionRegion region,
        List<?> additionalRenderers
    );

    void compileSectionSync(
        SectionRenderDispatcher.RenderSection section,
        RenderSectionRegion region,
        List<?> additionalRenderers
    );

    void runAdditionalSectionRenderers(
        List<?> additionalRenderers,
        Function<ChunkSectionLayer, SectionBufferBuilder> layerGetter,
        RenderSectionRegion region,
        ModelBlockRenderer blockRenderer
    );

    static ClientPlatformHooks current() {
        return Holder.INSTANCE;
    }

    private static ClientPlatformHooks load() {
        ServiceLoader<ClientPlatformHooks> loader = ServiceLoader.load(
            ClientPlatformHooks.class,
            ClientPlatformHooks.class.getClassLoader()
        );
        for (ClientPlatformHooks hooks : loader) {
            return hooks;
        }
        return VanillaClientPlatformHooks.INSTANCE;
    }

    final class Holder {
        static final ClientPlatformHooks INSTANCE = load();

        private Holder() {}
    }
}
