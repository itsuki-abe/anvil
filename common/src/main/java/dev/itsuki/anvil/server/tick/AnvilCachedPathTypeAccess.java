package dev.itsuki.anvil.server.tick;

import net.minecraft.world.level.pathfinder.PathType;

public interface AnvilCachedPathTypeAccess {
    PathType anvil$getCachedPathType();

    void anvil$setCachedPathType(PathType pathType);
}
