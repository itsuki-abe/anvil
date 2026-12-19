package dev.itsuki.anvil.client.platform;

import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import dev.itsuki.anvil.client.chunkrender.ChunkRenderLayouts;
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
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BoundingBoxRenderable;
import net.minecraft.world.level.block.entity.BrushableBlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.ConduitBlockEntity;
import net.minecraft.world.level.block.entity.CopperGolemStatueBlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.EnchantingTableBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;

public class VanillaClientPlatformHooks implements ClientPlatformHooks {
    public static final VanillaClientPlatformHooks INSTANCE = new VanillaClientPlatformHooks();

    protected VanillaClientPlatformHooks() {}

    @Override
    public <T extends BlockEntity> AABB getBlockEntityRenderBounds(
        BlockEntityRenderer<T, ?> renderer,
        T blockEntity
    ) {
        if (blockEntity instanceof TheEndGatewayBlockEntity
            || blockEntity instanceof BeaconBlockEntity
            || blockEntity instanceof BoundingBoxRenderable) {
            return INFINITE_BOUNDS;
        }
        BlockPos pos = blockEntity.getBlockPos();
        double bx = pos.getX();
        double by = pos.getY();
        double bz = pos.getZ();
        if (blockEntity instanceof BannerBlockEntity) {
            return new AABB(bx, by - 1.0D, bz, bx + 1.0D, by + 2.0D, bz + 1.0D);
        }
        if (blockEntity instanceof PistonMovingBlockEntity
            || blockEntity instanceof SpawnerBlockEntity
            || blockEntity instanceof TrialSpawnerBlockEntity) {
            return new AABB(bx - 1.0D, by - 1.0D, bz - 1.0D, bx + 2.0D, by + 2.0D, bz + 2.0D);
        }
        if (blockEntity instanceof ChestBlockEntity || blockEntity instanceof EnderChestBlockEntity) {
            return new AABB(bx - 1.0D, by, bz - 1.0D, bx + 2.0D, by + 1.5D, bz + 2.0D);
        }
        if (blockEntity instanceof SkullBlockEntity) {
            return new AABB(bx - 0.75D, by - 0.5D, bz - 0.75D, bx + 1.75D, by + 1.5D, bz + 1.75D);
        }
        if (blockEntity instanceof ShulkerBoxBlockEntity
            || blockEntity instanceof BellBlockEntity
            || blockEntity instanceof CampfireBlockEntity
            || blockEntity instanceof BrushableBlockEntity
            || blockEntity instanceof DecoratedPotBlockEntity
            || blockEntity instanceof EnchantingTableBlockEntity
            || blockEntity instanceof LecternBlockEntity
            || blockEntity instanceof SignBlockEntity
            || blockEntity instanceof ConduitBlockEntity
            || blockEntity instanceof CopperGolemStatueBlockEntity) {
            return new AABB(bx - 0.5D, by - 0.5D, bz - 0.5D, bx + 1.5D, by + 1.5D, bz + 1.5D);
        }
        return new AABB(bx, by, bz, bx + 1.0D, by + 1.0D, bz + 1.0D);
    }

    @Override
    public BlockEntityRenderState tryExtractGlobalBlockEntity(
        BlockEntityRenderDispatcher dispatcher,
        BlockEntity globalBe,
        float partialTick,
        boolean isGloballyRendered,
        Frustum frustum
    ) {
        return dispatcher.tryExtractRenderState(globalBe, partialTick, null, isGloballyRendered);
    }

    @Override
    public boolean shouldRenderDetachedLocalPlayer(Entity entity, LocalPlayer localPlayer) {
        return false;
    }

    @Override
    public boolean isStandardVanillaQuad(BakedQuad quad) {
        return true;
    }

    @Override
    public boolean supportsAsyncFastQuit() {
        return true;
    }

    @Override
    public int activeTerrainLighterMode() {
        return ChunkRenderLayouts.ANVIL_MESH_LIGHTER_VANILLA;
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
        model.collectParts(random, outParts);
    }

    @Override
    public int getBlockLightEmission(BlockState state, BlockAndTintGetter region, BlockPos pos) {
        return state.getLightEmission();
    }

    @Override
    public boolean resolveBlockUseAo(boolean globalAo, BlockStateModelPart firstPart, int selfLightEmission) {
        return globalAo && selfLightEmission == 0 && firstPart.useAmbientOcclusion();
    }

    @Override
    public boolean resolvePartUseAo(boolean blockUseAo, BlockStateModelPart part, int selfLightEmission) {
        return blockUseAo;
    }

    @Override
    public boolean isQuadAmbientOcclusionAllowed(BakedQuad quad) {
        return true;
    }

    @Override
    public boolean shouldRenderBlockFace(
        BlockAndTintGetter region,
        BlockPos pos,
        BlockState state,
        BlockState neighborState,
        Direction direction
    ) {
        return Block.shouldRenderFace(state, neighborState, direction);
    }

    @Override
    public int resolveDynamicBlockTint(BlockState state, BlockAndTintGetter region, BlockPos pos, int tintIndex) {
        return -1;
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
        fluidRenderer.tesselate(region, pos, fluidOutput, blockState, fluidState);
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
            MemoryUtil.memPutInt(ptr + 20L, -1);
            MemoryUtil.memPutLong(ptr + 24L, 0L);
            ptr += cornerStride;
        }
    }

    @Override
    public void compileSectionAsync(
        SectionRenderDispatcher.RenderSection section,
        RenderSectionRegion region,
        List<?> additionalRenderers
    ) {
        section.compileAsync(region);
    }

    @Override
    public void compileSectionSync(
        SectionRenderDispatcher.RenderSection section,
        RenderSectionRegion region,
        List<?> additionalRenderers
    ) {
        section.compileSync(region);
    }

    @Override
    public void runAdditionalSectionRenderers(
        List<?> additionalRenderers,
        Function<ChunkSectionLayer, SectionBufferBuilder> layerGetter,
        RenderSectionRegion region,
        ModelBlockRenderer blockRenderer
    ) {}
}
