package dev.itsuki.anvil.mixin.client.culling;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import dev.itsuki.anvil.client.culling.AnvilAnimatedSpriteIdAccess;
import dev.itsuki.anvil.client.culling.AnvilAnimatedSpriteTracker;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.feature.MovingBlockFeatureRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MovingBlockFeatureRenderer.class)
public abstract class MovingBlockFeatureRendererMixin {
    @Inject(method = "putBakedQuad", at = @At("HEAD"))
    private void anvil$touchMovingBlockQuadSprite(
        PoseStack poseStack,
        float x,
        float y,
        float z,
        BakedQuad quad,
        QuadInstance instance,
        ChunkSectionLayer layer,
        int outlineColor,
        CallbackInfo ci
    ) {
        if (quad != null && ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)) {
            BakedQuad.MaterialInfo mat = quad.materialInfo();
            if (mat != null) {
                TextureAtlasSprite sprite = mat.sprite();
                if (sprite != null) {
                    int id = ((AnvilAnimatedSpriteIdAccess) sprite).anvil$animatedBlockSpriteId();
                    if (id >= 0) {
                        AnvilAnimatedSpriteTracker.onRenderThreadSpriteTouched(id);
                    }
                }
            }
        }
    }
}
