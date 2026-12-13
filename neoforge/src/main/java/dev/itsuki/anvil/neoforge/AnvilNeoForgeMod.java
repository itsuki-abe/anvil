package dev.itsuki.anvil.neoforge;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.neoforge.gametest.AnvilNeoForgeGameTests;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod("anvil")
public final class AnvilNeoForgeMod {
    public AnvilNeoForgeMod(IEventBus modBus) {
        AnvilBootstrap.initializeRuntime();
        AnvilNeoForgeGameTests.register(modBus);
    }
}
