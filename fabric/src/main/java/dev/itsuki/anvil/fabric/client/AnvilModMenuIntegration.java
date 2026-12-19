package dev.itsuki.anvil.fabric.client;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import dev.itsuki.anvil.client.gui.AnvilVideoSettingsScreen;
import net.minecraft.client.Minecraft;

public final class AnvilModMenuIntegration implements ModMenuApi {
    public AnvilModMenuIntegration() {}

    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return parent -> {
            Minecraft mc = Minecraft.getInstance();
            return new AnvilVideoSettingsScreen(parent, mc, mc != null ? mc.options : null);
        };
    }
}
