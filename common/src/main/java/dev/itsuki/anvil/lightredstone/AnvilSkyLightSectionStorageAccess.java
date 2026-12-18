package dev.itsuki.anvil.lightredstone;

public interface AnvilSkyLightSectionStorageAccess {
    boolean anvilHasLightDataAtOrBelow(int sectionY);

    int anvilGetTopSectionY(long zeroNode);

    int anvilGetBottomSectionY();
}
