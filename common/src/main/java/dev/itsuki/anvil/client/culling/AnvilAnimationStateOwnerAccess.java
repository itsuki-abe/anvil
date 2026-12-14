package dev.itsuki.anvil.client.culling;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;

public interface AnvilAnimationStateOwnerAccess {
    TextureAtlasSprite anvil$ownerSprite();

    void anvil$setOwnerSprite(TextureAtlasSprite sprite);

    void anvil$setDirtyForFlush(boolean dirty);
}
