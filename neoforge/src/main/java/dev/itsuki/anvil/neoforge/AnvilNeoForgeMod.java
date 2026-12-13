package dev.itsuki.anvil.neoforge;

import dev.itsuki.anvil.AnvilBootstrap;
import net.neoforged.fml.common.Mod;

@Mod("anvil")
public final class AnvilNeoForgeMod {
    public AnvilNeoForgeMod() {
        AnvilBootstrap.initializeRuntime();
    }
}
