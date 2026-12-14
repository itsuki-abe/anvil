package dev.itsuki.anvil.mixin.client.batch;

import com.mojang.blaze3d.vertex.PoseStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(PoseStack.Pose.class)
public interface PoseAccessor {
    @Accessor("trustedNormals")
    boolean anvilGetTrustedNormals();
}
