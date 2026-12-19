package dev.itsuki.anvil.neoforge.client;

import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import dev.itsuki.anvil.client.chunkrender.ChunkRenderLayouts;
import dev.itsuki.anvil.client.platform.VanillaClientPlatformHooks;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.List;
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
import net.minecraft.util.ARGB;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.config.NeoForgeClientConfig;
import net.neoforged.neoforge.client.event.AddSectionGeometryEvent;
import net.neoforged.neoforge.client.extensions.common.IClientBlockExtensions;
import net.neoforged.neoforge.client.model.quad.BakedColors;
import net.neoforged.neoforge.client.model.quad.BakedNormals;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;

public final class NeoForgeClientPlatformHooks extends VanillaClientPlatformHooks {
    public NeoForgeClientPlatformHooks() {}

    @Override
    public <T extends BlockEntity> AABB getBlockEntityRenderBounds(
        BlockEntityRenderer<T, ?> renderer,
        T blockEntity
    ) {
        if (renderer == null) {
            return super.getBlockEntityRenderBounds(null, blockEntity);
        }
        AABB bounds = renderer.getRenderBoundingBox(blockEntity);
        return bounds != null ? bounds : super.getBlockEntityRenderBounds(renderer, blockEntity);
    }

    @Override
    public BlockEntityRenderState tryExtractGlobalBlockEntity(
        BlockEntityRenderDispatcher dispatcher,
        BlockEntity globalBe,
        float partialTick,
        boolean isGloballyRendered,
        Frustum frustum
    ) {
        return dispatcher.tryExtractRenderState(globalBe, partialTick, null, isGloballyRendered, frustum);
    }

    @Override
    public boolean shouldRenderDetachedLocalPlayer(Entity entity, LocalPlayer localPlayer) {
        return entity == localPlayer && localPlayer != null && !localPlayer.isSpectator();
    }

    @Override
    public boolean isStandardVanillaQuad(BakedQuad quad) {
        BakedColors colors = quad.bakedColors();
        if (colors != BakedColors.DEFAULT
            && (colors.color(0) != -1
                || colors.color(1) != -1
                || colors.color(2) != -1
                || colors.color(3) != -1)) {
            return false;
        }
        BakedNormals normals = quad.bakedNormals();
        return normals == BakedNormals.UNSPECIFIED
            || (BakedNormals.isUnspecified(normals.normal(0))
                && BakedNormals.isUnspecified(normals.normal(1))
                && BakedNormals.isUnspecified(normals.normal(2))
                && BakedNormals.isUnspecified(normals.normal(3)));
    }

    @Override
    public boolean supportsAsyncFastQuit() {
        return false;
    }

    @Override
    public int activeTerrainLighterMode() {
        return NeoForgeClientConfig.INSTANCE.enhancedLighting.getAsBoolean()
            ? ChunkRenderLayouts.ANVIL_MESH_LIGHTER_NEOFORGE_ENHANCED
            : ChunkRenderLayouts.ANVIL_MESH_LIGHTER_VANILLA;
    }

    @Override
    public void collectBlockModelParts(
        BlockStateModel model,
        BlockAndTintGetter region,
        BlockPos pos,
        BlockState state,
        RandomSource random,
        List<BlockStateModelPart> outParts
    ) {
        model.collectParts(region, pos, state, random, outParts);
    }

    @Override
    public int getBlockLightEmission(BlockState state, BlockAndTintGetter region, BlockPos pos) {
        return state.getLightEmission(region, pos);
    }

    @Override
    public boolean resolveBlockUseAo(boolean globalAo, BlockStateModelPart firstPart, int selfLightEmission) {
        if (!globalAo) {
            return false;
        }
        if (NeoForgeClientConfig.INSTANCE.handleAmbientOcclusionPerPart.getAsBoolean()) {
            return true;
        }
        return switch (firstPart.ambientOcclusion()) {
            case TRUE -> true;
            case DEFAULT -> selfLightEmission == 0;
            case FALSE -> false;
        };
    }

    @Override
    public boolean resolvePartUseAo(boolean blockUseAo, BlockStateModelPart part, int selfLightEmission) {
        if (!blockUseAo) {
            return false;
        }
        if (!NeoForgeClientConfig.INSTANCE.handleAmbientOcclusionPerPart.getAsBoolean()) {
            return true;
        }
        return switch (part.ambientOcclusion()) {
            case TRUE -> true;
            case DEFAULT -> selfLightEmission == 0;
            case FALSE -> false;
        };
    }

    @Override
    public boolean isQuadAmbientOcclusionAllowed(BakedQuad quad) {
        BakedQuad.MaterialInfo mat = quad.materialInfo();
        return mat == null || mat.ambientOcclusion();
    }

    @Override
    public boolean shouldRenderBlockFace(
        BlockAndTintGetter region,
        BlockPos pos,
        BlockState state,
        BlockState neighborState,
        Direction direction
    ) {
        return Block.shouldRenderFace(region, pos, state, neighborState, direction);
    }

    @Override
    public int resolveDynamicBlockTint(BlockState state, BlockAndTintGetter region, BlockPos pos, int tintIndex) {
        IntArrayList values = new IntArrayList();
        IClientBlockExtensions.of(state).collectDynamicTintValues(state, region, pos, values);
        return tintIndex >= 0 && tintIndex < values.size() ? values.getInt(tintIndex) : -1;
    }

    @Override
    public void renderFluidBlock(
        FluidStateModelSet fluidModelSet,
        FluidRenderer fluidRenderer,
        FluidState fluidState,
        BlockAndTintGetter region,
        BlockPos pos,
        FluidRenderer.Output fluidOutput,
        BlockState blockState
    ) {
        var customRenderer = fluidModelSet.get(fluidState).customRenderer();
        if (customRenderer == null || !customRenderer.renderFluid(fluidRenderer, fluidState, region, pos, fluidOutput, blockState)) {
            fluidRenderer.tesselate(region, pos, fluidOutput, blockState, fluidState);
        }
    }

    @Override
    public void writeStandardBakedQuadVertices(long pointer, BakedQuad bakedQuad, int cornerStride) {
        long ptr = pointer;
        for (int i = 0; i < 4; i++) {
            Vector3fc pos = bakedQuad.position(i);
            MemoryUtil.memPutFloat(ptr, pos.x());
            MemoryUtil.memPutFloat(ptr + 4L, pos.y());
            MemoryUtil.memPutFloat(ptr + 8L, pos.z());
            MemoryUtil.memPutLong(ptr + 12L, bakedQuad.packedUV(i));
            MemoryUtil.memPutInt(ptr + 20L, ARGB.toABGR(bakedQuad.bakedColors().color(i)));
            MemoryUtil.memPutLong(ptr + 24L, 0L);
            ptr += cornerStride;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public void compileSectionAsync(
        SectionRenderDispatcher.RenderSection section,
        RenderSectionRegion region,
        List<?> additionalRenderers
    ) {
        section.compileAsync(
            region,
            (List<AddSectionGeometryEvent.AdditionalSectionRenderer>) additionalRenderers
        );
    }

    @Override
    @SuppressWarnings("unchecked")
    public void compileSectionSync(
        SectionRenderDispatcher.RenderSection section,
        RenderSectionRegion region,
        List<?> additionalRenderers
    ) {
        section.compileSync(
            region,
            (List<AddSectionGeometryEvent.AdditionalSectionRenderer>) additionalRenderers
        );
    }

    @Override
    @SuppressWarnings("unchecked")
    public void runAdditionalSectionRenderers(
        List<?> additionalRenderers,
        Function<ChunkSectionLayer, SectionBufferBuilder> layerGetter,
        RenderSectionRegion region,
        ModelBlockRenderer blockRenderer
    ) {
        if (additionalRenderers != null && !additionalRenderers.isEmpty()) {
            ClientHooks.addAdditionalGeometry(
                (List<AddSectionGeometryEvent.AdditionalSectionRenderer>) additionalRenderers,
                layerGetter,
                region,
                blockRenderer
            );
        }
    }
}
