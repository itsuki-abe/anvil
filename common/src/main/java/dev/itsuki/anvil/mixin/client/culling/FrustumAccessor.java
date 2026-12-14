package dev.itsuki.anvil.mixin.client.culling;

import net.minecraft.client.renderer.culling.Frustum;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Frustum.class)
public interface FrustumAccessor {
    @Accessor("matrix")
    Matrix4f anvil$getMatrix();

    @Accessor("viewVector")
    Vector4f anvil$getViewVector();
}
