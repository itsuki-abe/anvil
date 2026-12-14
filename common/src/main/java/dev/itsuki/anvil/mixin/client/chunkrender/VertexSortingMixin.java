package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.blaze3d.vertex.VertexSorting;
import dev.itsuki.anvil.client.chunkrender.AnvilKnownVertexSorting;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(VertexSorting.class)
public interface VertexSortingMixin {
    @Inject(
        method = "byDistance(Lorg/joml/Vector3fc;)Lcom/mojang/blaze3d/vertex/VertexSorting;",
        at = @At("RETURN"),
        cancellable = true
    )
    private static void anvil$wrapKnownDistanceSorting(
        Vector3fc origin,
        CallbackInfoReturnable<VertexSorting> cir
    ) {
        VertexSorting delegate = cir.getReturnValue();
        if (delegate != null && !(delegate instanceof AnvilKnownVertexSorting)) {
            cir.setReturnValue(AnvilKnownVertexSorting.wrapDistanceSquared(delegate, origin));
        }
    }
}
