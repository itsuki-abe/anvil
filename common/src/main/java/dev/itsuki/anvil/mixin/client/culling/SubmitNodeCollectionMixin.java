package dev.itsuki.anvil.mixin.client.culling;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.itsuki.anvil.client.culling.AnvilAnimatedSpriteIdAccess;
import dev.itsuki.anvil.client.culling.AnvilAnimatedSpriteTracker;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.util.List;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemDisplayContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SubmitNodeCollection.class)
public abstract class SubmitNodeCollectionMixin {
    @Unique
    private static final Direction[] ANVIL_DIRECTIONS = Direction.values();

    @Unique
    private static void anvil$touchQuadList(List<BakedQuad> quads) {
        for (int i = 0, len = quads.size(); i < len; i++) {
            BakedQuad.MaterialInfo mat = quads.get(i).materialInfo();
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

    @Unique
    private static void anvil$touchModelParts(List<BlockStateModelPart> parts) {
        for (int p = 0, pLen = parts.size(); p < pLen; p++) {
            BlockStateModelPart part = parts.get(p);
            if ((part.materialFlags() & BakedQuad.FLAG_ANIMATED) == 0) {
                continue;
            }
            for (Direction dir : ANVIL_DIRECTIONS) {
                anvil$touchQuadList(part.getQuads(dir));
            }
            anvil$touchQuadList(part.getQuads(null));
        }
    }

    @Inject(method = "submitItem", at = @At("HEAD"))
    private void anvil$onSubmitItem(
        PoseStack poseStack,
        ItemDisplayContext displayContext,
        int lightCoords,
        int overlayCoords,
        int outlineColor,
        int[] tintLayers,
        ItemQuads quads,
        ItemStackRenderState.FoilType foilType,
        CallbackInfo ci
    ) {
        if (quads != null
            && !quads.isEmpty()
            && ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)) {
            anvil$touchQuadList(quads.all());
        }
    }

    @Inject(method = "submitBlockModel", at = @At("HEAD"))
    private void anvil$onSubmitBlockModel(
        PoseStack poseStack,
        RenderType renderType,
        List<BlockStateModelPart> modelParts,
        int[] tintLayers,
        int lightCoords,
        int overlayCoords,
        int outlineColor,
        CallbackInfo ci
    ) {
        if (modelParts != null
            && !modelParts.isEmpty()
            && ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)) {
            anvil$touchModelParts(modelParts);
        }
    }
}
