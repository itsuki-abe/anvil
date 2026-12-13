package dev.itsuki.anvil.mixin;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.spatial.AnvilTrackedSection;
import dev.itsuki.anvil.spatial.AnvilTrackedStorage;
import dev.itsuki.anvil.spatial.AnvilWorldBridge;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.util.Continuation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntitySectionStorage.class)
public abstract class EntitySectionStorageMixin<T extends EntityAccess> implements AnvilTrackedStorage {
    @Shadow
    @Final
    private Class<T> entityClass;

    @Shadow
    @Final
    private Long2ObjectMap<EntitySection<T>> sections;

    @Shadow
    public abstract void forEachAccessibleNonEmptySection(
        AABB box,
        AbortableIterationConsumer<EntitySection<T>> consumer
    );

    @Unique
    private AnvilWorldBridge anvil$bridge;

    @Unique
    private int anvil$syncedEpoch = -1;

    @Override
    public AnvilWorldBridge anvilGetBridge() {
        return this.anvil$bridge;
    }

    @Override
    @SuppressWarnings("unchecked")
    public AnvilWorldBridge anvilEnsureBridge() {
        if (this.entityClass != Entity.class) {
            return null;
        }
        AnvilBootstrap.initializeRuntime();
        if (!ModuleRegistry.global().isEntitySpatialNativeActive()) {
            return this.anvil$bridge;
        }
        AnvilWorldBridge bridge = this.anvil$bridge;
        int targetEpoch = ModuleRegistry.global().syncEpoch();
        if (bridge == null || bridge.isClosed()) {
            AnvilNative bindings = AnvilBootstrap.nativeBindings();
            MemorySegment enginePtr = AnvilBootstrap.enginePtr();
            if (bindings == null || MemorySegment.NULL.equals(enginePtr)) {
                return null;
            }
            bridge = new AnvilWorldBridge(bindings, enginePtr);
            this.anvil$bridge = bridge;
            bridge.resyncFromVanillaSections((Long2ObjectMap<EntitySection<Entity>>) (Object) this.sections);
            this.anvil$syncedEpoch = targetEpoch;
        } else if (this.anvil$syncedEpoch != targetEpoch) {
            bridge.resyncFromVanillaSections((Long2ObjectMap<EntitySection<Entity>>) (Object) this.sections);
            this.anvil$syncedEpoch = targetEpoch;
        }
        return bridge;
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Entity> anvilQueryVanillaReference(EntityTypeTest<Entity, ?> typeTest, AABB box) {
        List<Entity> out = new ArrayList<>();
        if (typeTest == null) {
            this.forEachAccessibleNonEmptySection(box, section -> section.getEntities(box, e -> {
                if (e instanceof Entity entity) {
                    out.add(entity);
                }
                return Continuation.CONTINUE;
            }));
        } else {
            EntityTypeTest<T, T> castTest = (EntityTypeTest<T, T>) (Object) typeTest;
            this.forEachAccessibleNonEmptySection(box, section -> section.getEntities(castTest, box, e -> {
                if (e instanceof Entity entity) {
                    out.add(entity);
                }
                return Continuation.CONTINUE;
            }));
        }
        return out;
    }

    @Override
    public void anvilCloseBridge() {
        AnvilWorldBridge bridge = this.anvil$bridge;
        if (bridge != null) {
            this.anvil$bridge = null;
            this.anvil$syncedEpoch = -1;
            bridge.close();
        }
    }

    @Inject(method = "createSection", at = @At("RETURN"))
    private void anvil$onCreateSection(long sectionKey, CallbackInfoReturnable<EntitySection<T>> cir) {
        if (!ModuleRegistry.global().isEntitySpatialNativeActive() || this.entityClass != Entity.class) {
            return;
        }
        AnvilWorldBridge bridge = anvilEnsureBridge();
        if (bridge != null) {
            EntitySection<T> section = cir.getReturnValue();
            ((AnvilTrackedSection) section).anvilBindStorage(bridge, sectionKey);
            bridge.onSectionCreatedOrStatusChanged(sectionKey, section.getStatus().isAccessible());
        }
    }

    @Inject(method = "remove", at = @At("RETURN"))
    private void anvil$onRemoveSection(long sectionKey, CallbackInfo ci) {
        if (!ModuleRegistry.global().isEntitySpatialNativeActive() || this.entityClass != Entity.class) {
            return;
        }
        AnvilWorldBridge bridge = this.anvil$bridge;
        if (bridge != null && !bridge.isClosed()) {
            bridge.onSectionRemoved(sectionKey);
        }
    }

    @Inject(
        method = "getEntities(Lnet/minecraft/world/phys/AABB;Lnet/minecraft/util/AbortableIterationConsumer;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    @SuppressWarnings("unchecked")
    private void anvil$onGetEntitiesUntyped(
        AABB box,
        AbortableIterationConsumer<T> consumer,
        CallbackInfo ci
    ) {
        if (!ModuleRegistry.global().isEntitySpatialNativeActive() || this.entityClass != Entity.class) {
            return;
        }
        AnvilWorldBridge bridge = anvilEnsureBridge();
        if (bridge == null) {
            return;
        }
        AnvilWorldBridge.QueryOutcome outcome = bridge.queryUntyped(
            box,
            (AbortableIterationConsumer<Entity>) consumer
        );
        if (outcome == AnvilWorldBridge.QueryOutcome.COMPLETED) {
            ci.cancel();
        }
    }

    @Inject(
        method = "getEntities(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/util/AbortableIterationConsumer;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    @SuppressWarnings("unchecked")
    private <U extends T> void anvil$onGetEntitiesTyped(
        EntityTypeTest<T, U> typeTest,
        AABB box,
        AbortableIterationConsumer<U> consumer,
        CallbackInfo ci
    ) {
        if (!ModuleRegistry.global().isEntitySpatialNativeActive() || this.entityClass != Entity.class) {
            return;
        }
        AnvilWorldBridge bridge = anvilEnsureBridge();
        if (bridge == null) {
            return;
        }
        AnvilWorldBridge.QueryOutcome outcome = bridge.queryTyped(
            (EntityTypeTest<Entity, Entity>) (Object) typeTest,
            box,
            (AbortableIterationConsumer<Entity>) (Object) consumer
        );
        if (outcome == AnvilWorldBridge.QueryOutcome.COMPLETED) {
            ci.cancel();
        }
    }
}
