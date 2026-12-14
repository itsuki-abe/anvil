package dev.itsuki.anvil.mixin.client.culling;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.itsuki.anvil.client.culling.AnvilAnimatedSpriteIdAccess;
import dev.itsuki.anvil.client.culling.AnvilAnimatedSpriteTracker;
import dev.itsuki.anvil.client.culling.AnvilAnimationStateOwnerAccess;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(TextureAtlasSprite.class)
public abstract class TextureAtlasSpriteUvTouchMixin implements AnvilAnimatedSpriteIdAccess {
    @Shadow
    @Final
    private Identifier atlasLocation;

    @Unique
    private int anvil$animatedBlockSpriteId = -1;

    @Override
    public int anvil$animatedBlockSpriteId() {
        return this.anvil$animatedBlockSpriteId;
    }

    @Override
    public void anvil$setAnimatedBlockSpriteId(int id) {
        this.anvil$animatedBlockSpriteId = id;
    }

    @Inject(method = "createAnimationState", at = @At("RETURN"))
    private void anvil$linkAnimationStateOwner(
        GpuBufferSlice uboSlice,
        int spriteUboSize,
        CallbackInfoReturnable<SpriteContents.AnimationState> cir
    ) {
        SpriteContents.AnimationState state = cir.getReturnValue();
        if (state != null && TextureAtlas.LOCATION_BLOCKS.equals(this.atlasLocation)) {
            ((AnvilAnimationStateOwnerAccess) state).anvil$setOwnerSprite((TextureAtlasSprite) (Object) this);
        }
    }

    @Inject(method = "getU0", at = @At("HEAD"))
    private void anvil$touchU0(CallbackInfoReturnable<Float> cir) {
        int id = this.anvil$animatedBlockSpriteId;
        if (id >= 0) {
            AnvilAnimatedSpriteTracker.onRenderThreadSpriteTouched(id);
        }
    }

    @Inject(method = "getU1", at = @At("HEAD"))
    private void anvil$touchU1(CallbackInfoReturnable<Float> cir) {
        int id = this.anvil$animatedBlockSpriteId;
        if (id >= 0) {
            AnvilAnimatedSpriteTracker.onRenderThreadSpriteTouched(id);
        }
    }

    @Inject(method = "getV0", at = @At("HEAD"))
    private void anvil$touchV0(CallbackInfoReturnable<Float> cir) {
        int id = this.anvil$animatedBlockSpriteId;
        if (id >= 0) {
            AnvilAnimatedSpriteTracker.onRenderThreadSpriteTouched(id);
        }
    }

    @Inject(method = "getV1", at = @At("HEAD"))
    private void anvil$touchV1(CallbackInfoReturnable<Float> cir) {
        int id = this.anvil$animatedBlockSpriteId;
        if (id >= 0) {
            AnvilAnimatedSpriteTracker.onRenderThreadSpriteTouched(id);
        }
    }

    @Inject(method = "getU", at = @At("HEAD"))
    private void anvil$touchU(float offset, CallbackInfoReturnable<Float> cir) {
        int id = this.anvil$animatedBlockSpriteId;
        if (id >= 0) {
            AnvilAnimatedSpriteTracker.onRenderThreadSpriteTouched(id);
        }
    }

    @Inject(method = "getV", at = @At("HEAD"))
    private void anvil$touchV(float offset, CallbackInfoReturnable<Float> cir) {
        int id = this.anvil$animatedBlockSpriteId;
        if (id >= 0) {
            AnvilAnimatedSpriteTracker.onRenderThreadSpriteTouched(id);
        }
    }

    @Inject(method = "contents", at = @At("HEAD"))
    private void anvil$touchContents(CallbackInfoReturnable<SpriteContents> cir) {
        int id = this.anvil$animatedBlockSpriteId;
        if (id >= 0) {
            AnvilAnimatedSpriteTracker.onRenderThreadSpriteTouched(id);
        }
    }
}
