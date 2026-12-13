package dev.itsuki.anvil.fabric;

import dev.itsuki.anvil.AnvilBootstrap;
import net.fabricmc.api.ModInitializer;

public final class AnvilFabricMod implements ModInitializer {
    @Override
    public void onInitialize() {
        AnvilBootstrap.initializeRuntime();
    }
}
