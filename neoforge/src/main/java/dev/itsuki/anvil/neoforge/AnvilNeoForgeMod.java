package dev.itsuki.anvil.neoforge;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.neoforge.client.AnvilNeoForgeClientInit;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;

@Mod("anvil")
public final class AnvilNeoForgeMod {
    public AnvilNeoForgeMod(ModContainer modContainer) {
        AnvilBootstrap.initializeRuntime();
        if (FMLEnvironment.getDist() == Dist.CLIENT) {
            AnvilNeoForgeClientInit.registerConfigScreen(modContainer);
        }
    }
}
