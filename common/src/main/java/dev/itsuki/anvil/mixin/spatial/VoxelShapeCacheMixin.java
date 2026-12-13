package dev.itsuki.anvil.mixin.spatial;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.spatial.v2.AnvilCachedVoxelShape;
import dev.itsuki.anvil.spatial.v2.SpatialV2Dispatcher;
import dev.itsuki.anvil.spatial.v2.SpatialV2Layouts;
import dev.itsuki.anvil.spatial.v2.VoxelShapeBoxCache;
import dev.itsuki.anvil.spatial.v2.VoxelShapeCacheEntry;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(VoxelShape.class)
public abstract class VoxelShapeCacheMixin implements AnvilCachedVoxelShape {
    @Shadow
    @Final
    protected DiscreteVoxelShape shape;

    @Unique
    private volatile VoxelShapeCacheEntry anvil$baseCacheEntry;

    @Unique
    private VoxelShape anvil$moveSource;

    @Unique
    private double anvil$moveX;

    @Unique
    private double anvil$moveY;

    @Unique
    private double anvil$moveZ;

    @Unique
    private byte anvil$moveState;

    @Override
    public VoxelShapeCacheEntry anvilGetOrBuildBaseCacheEntry() {
        VoxelShapeCacheEntry cur = this.anvil$baseCacheEntry;
        if (cur != null) {
            return cur;
        }
        VoxelShapeCacheEntry built = VoxelShapeBoxCache.buildEntry((VoxelShape) (Object) this, this.shape);
        this.anvil$baseCacheEntry = built;
        return built;
    }

    @Override
    public byte anvilGetMoveState() {
        return this.anvil$moveState;
    }

    @Override
    public void anvilInitMovedFrom(VoxelShape source, double dx, double dy, double dz) {
        this.anvil$moveSource = source;
        this.anvil$moveX = dx;
        this.anvil$moveY = dy;
        this.anvil$moveZ = dz;
        this.anvil$moveState = (byte) 1;
    }

    @Override
    public void anvilMarkNestedMove() {
        this.anvil$moveSource = null;
        this.anvil$moveState = (byte) 2;
    }

    @Override
    public boolean anvilStageInto(SpatialV2Dispatcher.Scratch scratch) {
        if (this.anvil$moveState == 1) {
            VoxelShape src = this.anvil$moveSource;
            if (!(src instanceof AnvilCachedVoxelShape cachedSrc)) {
                return false;
            }
            VoxelShapeCacheEntry base = cachedSrc.anvilGetOrBuildBaseCacheEntry();
            int kind = base.kind();
            if (kind == VoxelShapeCacheEntry.KIND_SINGLE_BOX) {
                double ox = this.anvil$moveX;
                double oy = this.anvil$moveY;
                double oz = this.anvil$moveZ;
                scratch.appendSingleBox(
                    base.minX() + ox,
                    base.minY() + oy,
                    base.minZ() + oz,
                    base.maxX() + ox,
                    base.maxY() + oy,
                    base.maxZ() + oz
                );
                return true;
            }
            if (kind == VoxelShapeCacheEntry.KIND_MULTI_SOA) {
                scratch.appendMultiSoa(
                    base,
                    this.anvil$moveX,
                    this.anvil$moveY,
                    this.anvil$moveZ,
                    SpatialV2Layouts.ANVIL_SHAPE_FLAG_HAS_OFFSET | base.seamFlags()
                );
                return true;
            }
            if (kind == VoxelShapeCacheEntry.KIND_EMPTY) {
                scratch.appendEmptyShape();
                return true;
            }
            return false;
        }

        VoxelShapeCacheEntry entry = this.anvil$baseCacheEntry;
        if (entry == null) {
            entry = anvilGetOrBuildBaseCacheEntry();
        }
        int kind = entry.kind();
        if (kind == VoxelShapeCacheEntry.KIND_SINGLE_BOX) {
            scratch.appendSingleBox(
                entry.minX(),
                entry.minY(),
                entry.minZ(),
                entry.maxX(),
                entry.maxY(),
                entry.maxZ()
            );
            return true;
        }
        if (kind == VoxelShapeCacheEntry.KIND_MULTI_SOA) {
            scratch.appendMultiSoa(entry, 0.0, 0.0, 0.0, entry.seamFlags());
            return true;
        }
        if (kind == VoxelShapeCacheEntry.KIND_EMPTY) {
            scratch.appendEmptyShape();
            return true;
        }
        return false;
    }

    @Inject(
        method = "move(DDD)Lnet/minecraft/world/phys/shapes/VoxelShape;",
        at = @At("RETURN")
    )
    private void anvil$onMove(double dx, double dy, double dz, CallbackInfoReturnable<VoxelShape> cir) {
        if (!ModuleRegistry.global().isModuleNativeActive(AnvilModuleId.ENTITY_SPATIAL)) {
            return;
        }
        VoxelShape moved = cir.getReturnValue();
        if (moved == null || moved == (Object) this || moved.isEmpty()) {
            return;
        }
        AnvilCachedVoxelShape dst = (AnvilCachedVoxelShape) moved;
        if (!Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)) {
            dst.anvilMarkNestedMove();
            return;
        }
        if (this.anvil$moveState == 0) {
            dst.anvilInitMovedFrom((VoxelShape) (Object) this, dx, dy, dz);
        } else {
            dst.anvilMarkNestedMove();
        }
    }
}
