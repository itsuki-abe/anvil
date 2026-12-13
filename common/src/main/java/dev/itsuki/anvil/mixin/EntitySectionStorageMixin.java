package dev.itsuki.anvil.mixin;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.spatial.AnvilTrackedSection;
import dev.itsuki.anvil.spatial.AnvilTrackedStorage;
import dev.itsuki.anvil.spatial.AnvilWorldBridge;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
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
import net.minecraft.world.level.entity.Visibility;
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
    private Thread anvil$ownerThread;

    @Unique
    private volatile AnvilWorldBridge anvil$bridge;

    @Unique
    private int anvil$syncedEpoch = -1;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void anvil$onInit(
        Class<T> entityClass,
        Long2ObjectFunction<Visibility> initialSectionVisibility,
        CallbackInfo ci
    ) {
        this.anvil$ownerThread = Thread.currentThread();
    }

    @Override
    public synchronized AnvilWorldBridge anvilEnsureBridge() {
        if (this.entityClass != Entity.class || Thread.currentThread() != this.anvil$ownerThread) {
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
            @SuppressWarnings("unchecked")
            Long2ObjectMap<EntitySection<Entity>> entitySections =
                (Long2ObjectMap<EntitySection<Entity>>) (Object) this.sections;
            AnvilWorldBridge created = new AnvilWorldBridge(bindings, enginePtr, this.anvil$ownerThread);
            created.resyncFromVanillaSections(entitySections);
            this.anvil$syncedEpoch = targetEpoch;
            this.anvil$bridge = created;
            return created;
        }
        if (this.anvil$syncedEpoch != targetEpoch || bridge.consumeOffThreadStructuralDirty()) {
            @SuppressWarnings("unchecked")
            Long2ObjectMap<EntitySection<Entity>> entitySections =
                (Long2ObjectMap<EntitySection<Entity>>) (Object) this.sections;
            bridge.resyncFromVanillaSections(entitySections);
            this.anvil$syncedEpoch = targetEpoch;
        }
        return bridge;
    }

    @Override
    public List<Entity> anvilQueryVanillaReference(EntityTypeTest<Entity, ?> typeTest, AABB box) {
        if (this.entityClass != Entity.class) {
            return List.of();
        }
        List<Entity> out = new ArrayList<>();
        if (typeTest == null) {
            this.forEachAccessibleNonEmptySection(box, section -> section.getEntities(box, e -> {
                if (e instanceof Entity entity) {
                    out.add(entity);
                }
                return Continuation.CONTINUE;
            }));
        } else {
            @SuppressWarnings("unchecked")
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
    public synchronized void anvilCloseBridge() {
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
        if (Thread.currentThread() != this.anvil$ownerThread) {
            AnvilWorldBridge existing = this.anvil$bridge;
            if (existing != null) {
                existing.markOffThreadStructuralDirty();
            }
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
    private void anvil$onGetEntitiesUntyped(
        AABB box,
        AbortableIterationConsumer<T> consumer,
        CallbackInfo ci
    ) {
        if (!ModuleRegistry.global().isEntitySpatialQueryNativeActive()
            || this.entityClass != Entity.class
            || Thread.currentThread() != this.anvil$ownerThread) {
            return;
        }
        AnvilWorldBridge bridge = anvilEnsureBridge();
        if (bridge == null) {
            return;
        }
        @SuppressWarnings("unchecked")
        AbortableIterationConsumer<Entity> entityConsumer = (AbortableIterationConsumer<Entity>) consumer;
        AnvilWorldBridge.QueryOutcome outcome = bridge.queryUntyped(box, entityConsumer);
        if (outcome == AnvilWorldBridge.QueryOutcome.COMPLETED) {
            ci.cancel();
        }
    }

    @Inject(
        method = "getEntities(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/util/AbortableIterationConsumer;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private <U extends T> void anvil$onGetEntitiesTyped(
        EntityTypeTest<T, U> typeTest,
        AABB box,
        AbortableIterationConsumer<U> consumer,
        CallbackInfo ci
    ) {
        if (!ModuleRegistry.global().isEntitySpatialQueryNativeActive()
            || this.entityClass != Entity.class
            || Thread.currentThread() != this.anvil$ownerThread) {
            return;
        }
        AnvilWorldBridge bridge = anvilEnsureBridge();
        if (bridge == null) {
            return;
        }
        if (anvil$queryTypedBridge(bridge, typeTest, box, consumer) == AnvilWorldBridge.QueryOutcome.COMPLETED) {
            ci.cancel();
        }
    }

    @Unique
    private static <V extends Entity> AnvilWorldBridge.QueryOutcome anvil$queryTypedBridge(
        AnvilWorldBridge bridge,
        EntityTypeTest<?, ?> rawTypeTest,
        AABB box,
        AbortableIterationConsumer<?> rawConsumer
    ) {
        @SuppressWarnings("unchecked")
        EntityTypeTest<Entity, V> castTest = (EntityTypeTest<Entity, V>) rawTypeTest;
        @SuppressWarnings("unchecked")
        AbortableIterationConsumer<V> castConsumer = (AbortableIterationConsumer<V>) rawConsumer;
        return bridge.queryTyped(castTest, box, castConsumer);
    }
}
