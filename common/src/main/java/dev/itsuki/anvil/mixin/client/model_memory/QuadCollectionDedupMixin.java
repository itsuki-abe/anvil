package dev.itsuki.anvil.mixin.client.model_memory;

import dev.itsuki.anvil.client.modelmem.AnvilModelDedupPool;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.util.List;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(QuadCollection.class)
public abstract class QuadCollectionDedupMixin {
    @Shadow
    @Final
    @Mutable
    private List<BakedQuad> all;

    @Shadow
    @Final
    @Mutable
    private List<BakedQuad> unculled;

    @Shadow
    @Final
    @Mutable
    private List<BakedQuad> north;

    @Shadow
    @Final
    @Mutable
    private List<BakedQuad> south;

    @Shadow
    @Final
    @Mutable
    private List<BakedQuad> east;

    @Shadow
    @Final
    @Mutable
    private List<BakedQuad> west;

    @Shadow
    @Final
    @Mutable
    private List<BakedQuad> up;

    @Shadow
    @Final
    @Mutable
    private List<BakedQuad> down;

    @Inject(
        method = "<init>(Ljava/util/List;Ljava/util/List;Ljava/util/List;Ljava/util/List;Ljava/util/List;Ljava/util/List;Ljava/util/List;Ljava/util/List;)V",
        at = @At("RETURN")
    )
    private void anvil$dedupQuadLists(
        List<BakedQuad> all,
        List<BakedQuad> unculled,
        List<BakedQuad> north,
        List<BakedQuad> south,
        List<BakedQuad> east,
        List<BakedQuad> west,
        List<BakedQuad> up,
        List<BakedQuad> down,
        CallbackInfo ci
    ) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.OFFHEAP_CORE)) {
            return;
        }
        this.all = AnvilModelDedupPool.internQuadList(this.all);
        this.unculled = AnvilModelDedupPool.internQuadList(this.unculled);
        this.north = AnvilModelDedupPool.internQuadList(this.north);
        this.south = AnvilModelDedupPool.internQuadList(this.south);
        this.east = AnvilModelDedupPool.internQuadList(this.east);
        this.west = AnvilModelDedupPool.internQuadList(this.west);
        this.up = AnvilModelDedupPool.internQuadList(this.up);
        this.down = AnvilModelDedupPool.internQuadList(this.down);
    }
}
