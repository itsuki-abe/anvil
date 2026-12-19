package dev.itsuki.anvil.neoforge.client;

import dev.itsuki.anvil.client.gui.AnvilVideoSettingsScreen;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

public final class AnvilNeoForgeClientInit {
    private AnvilNeoForgeClientInit() {}

    public static void registerConfigScreen(ModContainer modContainer) {
        modContainer.registerExtensionPoint(
            IConfigScreenFactory.class,
            (container, parent) -> {
                Minecraft mc = Minecraft.getInstance();
                return new AnvilVideoSettingsScreen(parent, mc, mc != null ? mc.options : null);
            }
        );
    }
}
