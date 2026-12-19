package dev.itsuki.anvil.mixin.server.tick;

import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.AnvilModuleId;
import com.mojang.datafixers.DataFixer;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.server.tick.AnvilPoiSearchHelper;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.chunk.storage.SectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PoiManager.class)
public abstract class PoiManagerMixin extends SectionStorage<PoiSection, PoiSection.Packed> {
    private PoiManagerMixin(
        RegionStorageInfo info,
        Path path,
        DataFixer dataFixer,
        boolean sync,
        HolderGetter.Provider registries,
        ServerLevel level
    ) {
        super(null, null, null, null, null, registries, null, level);
    }

    @Unique
    private Optional<BlockPos> anvil$findClosestDirect(
        Predicate<Holder<PoiType>> typePredicate,
        Predicate<BlockPos> posPredicate,
        BlockPos origin,
        int range,
        PoiManager.Occupancy occupancy
    ) {
        int chunkRadius = Math.floorDiv(range, 16) + 1;
        int centerChunkX = SectionPos.blockToSectionCoord(origin.getX());
        int centerChunkZ = SectionPos.blockToSectionCoord(origin.getZ());
        int minChunkX = centerChunkX - chunkRadius;
        int maxChunkX = centerChunkX + chunkRadius;
        int minChunkZ = centerChunkZ - chunkRadius;
        int maxChunkZ = centerChunkZ + chunkRadius;
        int minSectionY = this.levelHeightAccessor.getMinSectionY();
        int maxSectionY = this.levelHeightAccessor.getMaxSectionY();
        double rangeSq = (double) (range * range);
        int originX = origin.getX();
        int originZ = origin.getZ();
        Predicate<? super PoiRecord> occupancyTest = occupancy.getTest();

        BlockPos bestPos = null;
        double bestDistSq = Double.POSITIVE_INFINITY;

        for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
            for (int cx = minChunkX; cx <= maxChunkX; cx++) {
                for (int sy = minSectionY; sy <= maxSectionY; sy++) {
                    long key = SectionPos.asLong(cx, sy, cz);
                    Optional<PoiSection> optSection = this.getOrLoad(key);
                    if (optSection.isEmpty()) {
                        continue;
                    }
                    Map<Holder<PoiType>, Set<PoiRecord>> byType = ((PoiSectionAccessor) optSection.get()).anvil$getByType();
                    for (Map.Entry<Holder<PoiType>, Set<PoiRecord>> entry : byType.entrySet()) {
                        if (!typePredicate.test(entry.getKey())) {
                            continue;
                        }
                        for (PoiRecord record : entry.getValue()) {
                            if (!occupancyTest.test(record)) {
                                continue;
                            }
                            BlockPos pos = record.getPos();
                            if (!AnvilPoiSearchHelper.isWithinSquare(pos.getX(), pos.getZ(), originX, originZ, range)) {
                                continue;
                            }
                            double distSq = pos.distSqr(origin);
                            if (distSq > rangeSq) {
                                continue;
                            }
                            if (posPredicate != null && !posPredicate.test(pos)) {
                                continue;
                            }
                            if (bestPos == null || AnvilPoiSearchHelper.isStrictlyCloser(distSq, bestDistSq)) {
                                bestPos = pos;
                                bestDistSq = distSq;
                            }
                        }
                    }
                }
            }
        }
        return Optional.ofNullable(bestPos);
    }

    @Inject(
        method = "findClosest(Ljava/util/function/Predicate;Lnet/minecraft/core/BlockPos;ILnet/minecraft/world/entity/ai/village/poi/PoiManager$Occupancy;)Ljava/util/Optional;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$findClosestNoFilter(
        Predicate<Holder<PoiType>> typePredicate,
        BlockPos origin,
        int range,
        PoiManager.Occupancy occupancy,
        CallbackInfoReturnable<Optional<BlockPos>> cir
    ) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.ENTITY_SPATIAL) || !AnvilConfigHolder.get().optimizeMobAiAndPoi()) {
            return;
        }
        cir.setReturnValue(this.anvil$findClosestDirect(typePredicate, null, origin, range, occupancy));
    }

    @Inject(
        method = "findClosest(Ljava/util/function/Predicate;Ljava/util/function/Predicate;Lnet/minecraft/core/BlockPos;ILnet/minecraft/world/entity/ai/village/poi/PoiManager$Occupancy;)Ljava/util/Optional;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$findClosestFiltered(
        Predicate<Holder<PoiType>> typePredicate,
        Predicate<BlockPos> posPredicate,
        BlockPos origin,
        int range,
        PoiManager.Occupancy occupancy,
        CallbackInfoReturnable<Optional<BlockPos>> cir
    ) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.ENTITY_SPATIAL) || !AnvilConfigHolder.get().optimizeMobAiAndPoi()) {
            return;
        }
        cir.setReturnValue(this.anvil$findClosestDirect(typePredicate, posPredicate, origin, range, occupancy));
    }
}
