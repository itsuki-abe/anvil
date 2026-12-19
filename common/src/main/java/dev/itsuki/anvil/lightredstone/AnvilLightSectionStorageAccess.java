package dev.itsuki.anvil.lightredstone;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LightEngine;

public interface AnvilLightSectionStorageAccess {
    DataLayerStorageMap<?> anvilUpdatingSectionData();

    LongSet anvilChangedSections();

    LongSet anvilSectionsAffectedByLightUpdates();

    boolean anvilStoringLightForSection(long sectionPos);

    boolean anvilLightOnInSection(long sectionPos);

    boolean anvilHasInconsistencies();

    void anvilMarkNewInconsistencies(LightEngine<?, ?> engine);

    void anvilSwapSectionMap();
}
