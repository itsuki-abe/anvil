package dev.itsuki.anvil.mixin.client.culling;

import dev.itsuki.anvil.client.culling.AnvilAnimationStateOwnerAccess;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SpriteContents.AnimationState.class)
public abstract class SpriteContentsAnimationStateMixin implements AnvilAnimationStateOwnerAccess {
    @Shadow
    private boolean isDirty;

    @Unique
    private TextureAtlasSprite anvil$ownerSprite;

    @Override
    public TextureAtlasSprite anvil$ownerSprite() {
        return this.anvil$ownerSprite;
    }

    @Override
    public void anvil$setOwnerSprite(TextureAtlasSprite sprite) {
        this.anvil$ownerSprite = sprite;
    }

    @Override
    public void anvil$setDirtyForFlush(boolean dirty) {
        this.isDirty = dirty;
    }
}
