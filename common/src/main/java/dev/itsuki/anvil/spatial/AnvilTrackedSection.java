package dev.itsuki.anvil.spatial;

public interface AnvilTrackedSection {
    void anvilBindStorage(AnvilWorldBridge bridge, long sectionKey);

    AnvilWorldBridge anvilGetBridge();

    long anvilGetSectionKey();
}
