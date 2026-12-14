package dev.itsuki.anvil.mixin.client.culling;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.itsuki.anvil.client.culling.AnvilAnimatedSpriteIdAccess;
import dev.itsuki.anvil.client.culling.AnvilAnimatedSpriteTracker;
import dev.itsuki.anvil.client.culling.AnvilAnimationStateOwnerAccess;
import java.util.List;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextureAtlas.class)
public abstract class TextureAtlasMixin {
    @Shadow
    @Final
    private Identifier location;

    @Shadow
    private List<TextureAtlasSprite> sprites;

    @Shadow
    private List<SpriteContents.AnimationState> animatedTexturesStates;

    @Shadow
    private int maxMipLevel;

    @Shadow
    private GpuTextureView[] mipViews;

    @Shadow
    private TextureResources texture;

    @Inject(method = "upload", at = @At("HEAD"))
    private void anvil$beginUpload(SpriteLoader.Preparations preparations, CallbackInfo ci) {
        if (TextureAtlas.LOCATION_BLOCKS.equals(this.location)) {
            AnvilAnimatedSpriteTracker.setSuppressRenderThreadTouch(true);
        }
    }

    @Inject(method = "upload", at = @At("RETURN"))
    private void anvil$finishUpload(SpriteLoader.Preparations preparations, CallbackInfo ci) {
        if (!TextureAtlas.LOCATION_BLOCKS.equals(this.location)) {
            return;
        }
        try {
            for (int i = 0, len = this.sprites.size(); i < len; i++) {
                ((AnvilAnimatedSpriteIdAccess) this.sprites.get(i)).anvil$setAnimatedBlockSpriteId(-1);
            }
            int animCount = this.animatedTexturesStates.size();
            if (animCount <= 0) {
                AnvilAnimatedSpriteTracker.clearBlocksAtlas((TextureAtlas) (Object) this);
                return;
            }
            float[] u0 = new float[animCount];
            float[] u1 = new float[animCount];
            float[] v0 = new float[animCount];
            float[] v1 = new float[animCount];
            for (int id = 0; id < animCount; id++) {
                SpriteContents.AnimationState state = this.animatedTexturesStates.get(id);
                TextureAtlasSprite owner = ((AnvilAnimationStateOwnerAccess) state).anvil$ownerSprite();
                if (owner == null) {
                    AnvilAnimatedSpriteTracker.clearBlocksAtlas((TextureAtlas) (Object) this);
                    return;
                }
                ((AnvilAnimatedSpriteIdAccess) owner).anvil$setAnimatedBlockSpriteId(id);
                u0[id] = owner.getU0();
                u1[id] = owner.getU1();
                v0[id] = owner.getV0();
                v1[id] = owner.getV1();
            }
            AnvilAnimatedSpriteTracker.AtlasUvTable uvTable = AnvilAnimatedSpriteTracker.AtlasUvTable.build(u0, u1, v0, v1);
            AnvilAnimatedSpriteTracker.bindBlocksAtlas(
                (TextureAtlas) (Object) this,
                uvTable,
                this.animatedTexturesStates,
                this.maxMipLevel,
                this.mipViews
            );
        } finally {
            AnvilAnimatedSpriteTracker.setSuppressRenderThreadTouch(false);
        }
    }

    @Inject(method = "clearTextureData", at = @At("HEAD"))
    private void anvil$onClearTextureData(CallbackInfo ci) {
        if (TextureAtlas.LOCATION_BLOCKS.equals(this.location)) {
            AnvilAnimatedSpriteTracker.clearBlocksAtlas((TextureAtlas) (Object) this);
        }
    }

    @Inject(method = "cycleAnimationFrames", at = @At("HEAD"), cancellable = true)
    private void anvil$cycleBlocksAnimationFrames(CallbackInfo ci) {
        if (this.texture != null
            && TextureAtlas.LOCATION_BLOCKS.equals(this.location)
            && AnvilAnimatedSpriteTracker.tryCycleBlocksAtlas((TextureAtlas) (Object) this)) {
            ci.cancel();
        }
    }
}
