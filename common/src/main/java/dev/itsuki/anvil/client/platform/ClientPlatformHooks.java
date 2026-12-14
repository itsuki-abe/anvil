package dev.itsuki.anvil.client.platform;

import java.util.ServiceLoader;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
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
