package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.client.platform.ClientPlatformHooks;
import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererDeferChunkMixin {
    private static final double NEARBY_DIST_SQ = 768.0D;

    @Unique
    private static boolean anvil$shouldDefer(SectionRenderDispatcher.RenderSection section) {
        AnvilConfig.DeferMode mode = AnvilConfigHolder.get().deferChunkUpdates();
        if (mode == AnvilConfig.DeferMode.ALWAYS) {
            return true;
        }
        if (mode == AnvilConfig.DeferMode.NEARBY) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                BlockPos origin = section.getRenderOrigin();
                double cx = origin.getX() + 8.0D;
                double cy = origin.getY() + 8.0D;
                double cz = origin.getZ() + 8.0D;
                return mc.player.distanceToSqr(cx, cy, cz) > NEARBY_DIST_SQ;
            }
        }
        return false;
    }

    @Redirect(
        method = "compileSections",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;compileSync(Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;)V"
        ),
        require = 0
    )
    private void anvil$deferSyncSectionCompile(
        SectionRenderDispatcher.RenderSection section,
        RenderSectionRegion region
    ) {
        if (anvil$shouldDefer(section)) {
            section.compileAsync(region);
            return;
        }
        section.compileSync(region);
    }

    @Redirect(
        method = "compileSections",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;compileSync(Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Ljava/util/List;)V"
        ),
        remap = false,
        require = 0
    )
    private void anvil$deferSyncSectionCompileNeoForge(
        SectionRenderDispatcher.RenderSection section,
        RenderSectionRegion region,
        List<?> additionalRenderers
    ) {
        if (anvil$shouldDefer(section)) {
            ClientPlatformHooks.current().compileSectionAsync(section, region, additionalRenderers);
            return;
        }
        ClientPlatformHooks.current().compileSectionSync(section, region, additionalRenderers);
    }
}
