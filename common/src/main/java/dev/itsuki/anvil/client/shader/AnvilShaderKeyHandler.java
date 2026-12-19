package dev.itsuki.anvil.client.shader;

import com.mojang.blaze3d.platform.InputConstants;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.ModuleState;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.Identifier;

public final class AnvilShaderKeyHandler {
    private static KeyMapping.Category shaderCategory;
    private static KeyMapping openShaderpacksKey;
    private static KeyMapping toggleShadersKey;
    private static KeyMapping reloadShadersKey;

    private AnvilShaderKeyHandler() {}

    private static void ensureInitialized() {
        if (openShaderpacksKey != null) {
            return;
        }
        shaderCategory = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("anvil", "shaders"));
        openShaderpacksKey = new KeyMapping("key.anvil.shaderpacks", InputConstants.KEY_O, shaderCategory);
        toggleShadersKey = new KeyMapping("key.anvil.toggle_shaders", InputConstants.KEY_K, shaderCategory);
        reloadShadersKey = new KeyMapping("key.anvil.reload_shaders", InputConstants.KEY_R, shaderCategory);
    }

    public static KeyMapping[] appendKeyMappings(KeyMapping[] existing) {
        ensureInitialized();
        List<KeyMapping> merged = new ArrayList<>(existing.length + 3);
        merged.addAll(Arrays.asList(existing));
        addIfAbsent(merged, openShaderpacksKey);
        addIfAbsent(merged, toggleShadersKey);
        addIfAbsent(merged, reloadShadersKey);
        return merged.toArray(new KeyMapping[0]);
    }

    private static void addIfAbsent(List<KeyMapping> list, KeyMapping key) {
        for (KeyMapping existing : list) {
            if (existing == key || existing.getName().equals(key.getName())) {
                return;
            }
        }
        list.add(key);
    }

    public static void onClientTick(Minecraft mc) {
        if (mc == null || openShaderpacksKey == null) {
            return;
        }
        if (ModuleRegistry.global().state(AnvilModuleId.SHADER_PIPELINE) == ModuleState.YIELDED_CONFLICT) {
            return;
        }
        Screen current = mc.gui != null ? mc.gui.screen() : null;
        if (current != null) {
            return;
        }
        Path gameDir = mc.gameDirectory != null ? mc.gameDirectory.toPath() : null;
        while (openShaderpacksKey.consumeClick()) {
            mc.gui.setScreen(AnvilShaderPipelineController.createShaderPacksScreen(null));
        }
        while (toggleShadersKey.consumeClick()) {
            AnvilShaderPipelineController.toggleShadersEnabled(gameDir);
        }
        while (reloadShadersKey.consumeClick()) {
            AnvilShaderPipelineController.reloadActivePack(gameDir);
        }
    }
}
