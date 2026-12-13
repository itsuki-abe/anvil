package dev.itsuki.anvil.mixin.spatial;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.spatial.v2.SpatialV2Dispatcher;
import java.util.Collection;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Shapes.class)
public abstract class ShapesCollisionMixin {
    @Inject(
        method = "collide(Lnet/minecraft/core/Direction$Axis;Lnet/minecraft/world/phys/AABB;Ljava/lang/Iterable;D)D",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void anvil$collide(
        Direction.Axis axis,
        AABB entityBox,
        Iterable<VoxelShape> shapes,
        double maxDist,
        CallbackInfoReturnable<Double> cir
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.ENTITY_SPATIAL)) {
            return;
        }
        if (!(shapes instanceof Collection<?>)) {
            return;
        }
        SpatialV2Dispatcher.Scratch scratch = SpatialV2Dispatcher.acquireThreadScratch();
        if (SpatialV2Dispatcher.tryCollideAxis(scratch, axis, entityBox, shapes, maxDist)) {
            cir.setReturnValue(scratch.axisResult);
        }
    }
}
