package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererDeferChunkMixin {
    private static final double NEARBY_DIST_SQ = 768.0D;

    @Redirect(
        method = "compileSections",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;compileSync(Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;)V"
        )
    )
    private void anvil$deferSyncSectionCompile(
        SectionRenderDispatcher.RenderSection section,
        RenderSectionRegion region
    ) {
        AnvilConfig.DeferMode mode = AnvilConfigHolder.get().deferChunkUpdates();
        if (mode == AnvilConfig.DeferMode.ALWAYS) {
            section.compileAsync(region);
            return;
        }
        if (mode == AnvilConfig.DeferMode.NEARBY) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                BlockPos origin = section.getRenderOrigin();
                double cx = origin.getX() + 8.0D;
                double cy = origin.getY() + 8.0D;
                double cz = origin.getZ() + 8.0D;
                if (mc.player.distanceToSqr(cx, cy, cz) > NEARBY_DIST_SQ) {
                    section.compileAsync(region);
                    return;
                }
            }
        }
        section.compileSync(region);
    }
}
