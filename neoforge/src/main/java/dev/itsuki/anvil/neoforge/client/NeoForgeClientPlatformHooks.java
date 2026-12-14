package dev.itsuki.anvil.neoforge.client;

import dev.itsuki.anvil.client.platform.VanillaClientPlatformHooks;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.client.model.quad.BakedColors;
import net.neoforged.neoforge.client.model.quad.BakedNormals;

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
}
