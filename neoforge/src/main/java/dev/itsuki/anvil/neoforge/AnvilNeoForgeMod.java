package dev.itsuki.anvil.neoforge;

import dev.itsuki.anvil.AnvilBootstrap;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod("anvil")
public final class AnvilNeoForgeMod {
    public AnvilNeoForgeMod(IEventBus modBus) {
        AnvilBootstrap.initializeRuntime();
    }
}
