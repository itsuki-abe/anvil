package dev.itsuki.anvil.mixin.spatial;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.spatial.v2.AnvilBlockCollisionSweeper;
import dev.itsuki.anvil.spatial.v2.AnvilCollisionAccess;
import dev.itsuki.anvil.spatial.v2.SpatialV2Dispatcher;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Entity.class)
public abstract class EntityCollisionMixin implements AnvilCollisionAccess {
    @Shadow
    private static Vec3 collideWithShapes(Vec3 movement, AABB entityBox, List<VoxelShape> shapes) {
        throw new AssertionError();
    }

    @Override
    public Vec3 anvilCollideWithShapes(Vec3 movement, AABB entityBox, List<VoxelShape> shapes) {
        return collideWithShapes(movement, entityBox, shapes);
    }

    @Inject(
        method = "collideBoundingBox(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/world/level/Level;Ljava/util/List;)Lnet/minecraft/world/phys/Vec3;",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void anvil$collideBoundingBoxEntity(
        Entity entity,
        Vec3 movement,
        AABB entityBox,
        Level level,
        List<VoxelShape> entityCollisions,
        CallbackInfoReturnable<Vec3> cir
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.ENTITY_SPATIAL)) {
            return;
        }
        if (movement == null || !(movement.lengthSqr() > 0.0)) {
            return;
        }
        Vec3 nativeResult = AnvilBlockCollisionSweeper.tryCollideBoundingBox(
            entity,
            movement,
            entityBox,
            level,
            entityCollisions
        );
        if (nativeResult != null) {
            cir.setReturnValue(nativeResult);
        }
    }

    @Inject(
        method = "collideBoundingBox(Lnet/minecraft/world/phys/shapes/CollisionContext;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/world/level/Level;Ljava/util/List;)Lnet/minecraft/world/phys/Vec3;",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void anvil$collideBoundingBoxContext(
        CollisionContext context,
        Vec3 movement,
        AABB entityBox,
        Level level,
        List<VoxelShape> entityCollisions,
        CallbackInfoReturnable<Vec3> cir
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.ENTITY_SPATIAL)) {
            return;
        }
        if (movement == null || !(movement.lengthSqr() > 0.0)) {
            return;
        }
        Vec3 nativeResult = AnvilBlockCollisionSweeper.tryCollideBoundingBox(
            context,
            movement,
            entityBox,
            level,
            entityCollisions
        );
        if (nativeResult != null) {
            cir.setReturnValue(nativeResult);
        }
    }

    @Inject(
        method = "collideWithShapes(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/List;)Lnet/minecraft/world/phys/Vec3;",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void anvil$collideWithShapes(
        Vec3 movement,
        AABB entityBox,
        List<VoxelShape> shapes,
        CallbackInfoReturnable<Vec3> cir
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.ENTITY_SPATIAL)) {
            return;
        }
        Vec3 nativeResult = SpatialV2Dispatcher.tryCollideMovement(movement, entityBox, shapes);
        if (nativeResult != null) {
            cir.setReturnValue(nativeResult);
        }
    }
}
