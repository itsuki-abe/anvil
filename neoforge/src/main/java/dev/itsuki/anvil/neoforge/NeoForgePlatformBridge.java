package dev.itsuki.anvil.neoforge;

import dev.itsuki.anvil.platform.PlatformBridge;
import java.nio.file.Path;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.LoadingModList;

public final class NeoForgePlatformBridge implements PlatformBridge {
    @Override
    public String loaderName() {
        return "neoforge";
    }

    @Override
    public boolean isModLoaded(String modId) {
        ModList modList = ModList.get();
        if (modList != null) {
            return modList.isLoaded(modId);
        }
        FMLLoader loader = FMLLoader.getCurrentOrNull();
        LoadingModList loadingList = loader != null ? loader.getLoadingModList() : null;
        return loadingList != null && loadingList.getModFileById(modId) != null;
    }

    @Override
    public Path cacheDir() {
        return FMLPaths.GAMEDIR.get().resolve(".anvil").resolve("natives");
    }

    @Override
    public Path gameDir() {
        return FMLPaths.GAMEDIR.get();
    }

    @Override
    public boolean isClientEnvironment() {
        FMLLoader loader = FMLLoader.getCurrentOrNull();
        return loader != null && loader.getDist().isClient();
    }
}
