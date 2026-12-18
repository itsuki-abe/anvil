package dev.itsuki.anvil.mixin.lightredstone;

import dev.itsuki.anvil.lightredstone.AnvilLightSectionStorageAccess;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(LayerLightSectionStorage.class)
public abstract class LayerLightSectionStorageMixin<M extends DataLayerStorageMap<M>>
    implements AnvilLightSectionStorageAccess {

    @Shadow
    @Final
    protected M updatingSectionData;

    @Shadow
    @Final
    protected LongSet changedSections;

    @Shadow
    @Final
    protected LongSet sectionsAffectedByLightUpdates;

    @Shadow
    protected abstract boolean storingLightForSection(long sectionPos);

    @Shadow
    protected abstract boolean lightOnInSection(long sectionPos);

    @Shadow
    protected abstract boolean hasInconsistencies();

    @Shadow
    protected abstract void markNewInconsistencies(LightEngine<M, ?> engine);

    @Shadow
    protected abstract void swapSectionMap();

    @Override
    public DataLayerStorageMap<?> anvilUpdatingSectionData() {
        return this.updatingSectionData;
    }

    @Override
    public LongSet anvilChangedSections() {
        return this.changedSections;
    }

    @Override
    public LongSet anvilSectionsAffectedByLightUpdates() {
        return this.sectionsAffectedByLightUpdates;
    }

    @Override
    public boolean anvilStoringLightForSection(long sectionPos) {
        return this.storingLightForSection(sectionPos);
    }

    @Override
    public boolean anvilLightOnInSection(long sectionPos) {
        return this.lightOnInSection(sectionPos);
    }

    @Override
    public boolean anvilHasInconsistencies() {
        return this.hasInconsistencies();
    }

    @Override
    @SuppressWarnings("unchecked")
    public void anvilMarkNewInconsistencies(LightEngine<?, ?> engine) {
        this.markNewInconsistencies((LightEngine<M, ?>) engine);
    }

    @Override
    public void anvilSwapSectionMap() {
        this.swapSectionMap();
    }
}
