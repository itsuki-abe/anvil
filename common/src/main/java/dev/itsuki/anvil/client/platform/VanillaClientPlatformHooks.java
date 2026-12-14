package dev.itsuki.anvil.client.platform;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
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
import net.minecraft.world.phys.AABB;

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
}
