package dev.itsuki.anvil.server.tick;

import net.minecraft.world.Container;

public interface AnvilHopperCacheAccess {
    boolean anvil$isCachedTargetFull(Container target, int facingOrdinal);

    void anvil$recordTargetFull(Container target, int facingOrdinal);

    void anvil$clearTargetFull();

    boolean anvil$isCachedSourceEmpty(Container source, int posHash);

    void anvil$recordSourceEmpty(Container source, int posHash);

    void anvil$clearSourceEmpty();
}
