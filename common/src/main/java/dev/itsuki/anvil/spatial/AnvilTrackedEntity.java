package dev.itsuki.anvil.spatial;

public interface AnvilTrackedEntity {
    AnvilWorldBridge anvilGetBridge();

    int anvilGetSlotId();

    void anvilAttach(AnvilWorldBridge bridge, int slotId);

    void anvilDetach(AnvilWorldBridge expectedBridge);
}
